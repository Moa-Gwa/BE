package com.moagwa.portal;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 연동된 계정의 성적 변화를 확인하고, 바뀐 경우 {@link GradeAlertNotifier}로 알리는 동기화 서비스.
 *
 * <p>한 계정의 실패가 다음 계정 확인을 막지 않도록 계정 단위로 결과를 분리. 로그인이 거부된 계정은
 * {@link PortalConnectionStore#AUTH_FAILED}로 바꿔 재시도를 중단하고(학교 계정 잠금 방지), 포털 장애는
 * 연동을 유지한 채 다음 주기에 재확인.
 */
@Slf4j
@Component
public class PortalGradeSync {

    /** 확인 한 건의 결과. FIRST는 비교할 이전 스냅샷이 없어 알리지 않은 경우 */
    public enum Outcome { UNCHANGED, CHANGED, FIRST, AUTH_FAILED, SKIPPED, FAILED }

    /** 실행 한 번의 요약(로그·테스트용) */
    public record Summary(int checked, int changed, int authFailed, int skipped, int failed) {

        boolean nothing() {
            return checked == 0;
        }
    }

    private final PortalConnectionStore store;
    private final SecretEncryptor encryptor;
    private final PortalAuthClient authClient;
    private final PortalGradeFetcher fetcher;
    private final GradeChangeDetector detector;
    private final PortalGradesCodec codec;
    private final GradeAlertNotifier notifier;
    private final Clock clock;
    private final int batchSize;
    /** 동시에 확인하는 계정 수. 학교 포털 부하와 차단 위험을 고려해 작게 유지 */
    private final int concurrency;
    private final AtomicBoolean warnedUnconfigured = new AtomicBoolean();

    PortalGradeSync(PortalConnectionStore store, SecretEncryptor encryptor, PortalAuthClient authClient,
                    PortalGradeFetcher fetcher, GradeChangeDetector detector, PortalGradesCodec codec,
                    GradeAlertNotifier notifier, Clock clock,
                    @Value("${moagwa.portal.batch-size:20}") int batchSize,
                    @Value("${moagwa.portal.concurrency:3}") int concurrency) {
        this.store = store;
        this.encryptor = encryptor;
        this.authClient = authClient;
        this.fetcher = fetcher;
        this.detector = detector;
        this.codec = codec;
        this.notifier = notifier;
        this.clock = clock;
        this.batchSize = batchSize;
        this.concurrency = Math.max(1, concurrency);
    }

    public Summary checkAll() {
        if (!encryptor.enabled() || !fetcher.configured()) {
            // 설정이 없으면 로그인조차 하지 않음. 무의미한 로그인 시도가 계정 잠금으로 이어질 수 있기 때문
            if (warnedUnconfigured.compareAndSet(false, true)) {
                log.info("포털 성적 자동 확인 꺼짐 (암호화 키 또는 성적 조회 주소 미설정)");
            }
            return new Summary(0, 0, 0, 0, 0);
        }
        int changed = 0;
        int authFailed = 0;
        int skipped = 0;
        int failed = 0;
        List<PortalConnectionStore.PortalConnection> targets = store.active(batchSize);
        if (targets.isEmpty()) {
            return new Summary(0, 0, 0, 0, 0);
        }
        // 오래 확인한 순서대로 concurrency명씩 동시에 확인(포털 응답 대기가 대부분이라 스레드 몇 개로 충분)
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(concurrency, targets.size()));
        try {
            List<Future<Outcome>> results = targets.stream().map(connection -> pool.submit(() -> check(connection)))
                    .toList();
            for (Future<Outcome> result : results) {
                Outcome outcome;
                try {
                    outcome = result.get();
                } catch (ExecutionException e) {
                    // DB 오류 등 예상하지 못한 실패. 다른 계정 확인은 계속
                    log.warn("포털 성적 확인 중 오류", e.getCause());
                    outcome = Outcome.FAILED;
                }
                switch (outcome) {
                    case CHANGED -> changed++;
                    case AUTH_FAILED -> authFailed++;
                    case SKIPPED -> skipped++;
                    case FAILED -> failed++;
                    case UNCHANGED, FIRST -> { }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("포털 성적 확인 중단(서버 종료 등)");
        } finally {
            pool.shutdownNow();
        }
        log.info("포털 성적 확인: {}명 중 변경 {}명, 인증실패 {}명, 건너뜀 {}명, 오류 {}명",
                targets.size(), changed, authFailed, skipped, failed);
        return new Summary(targets.size(), changed, authFailed, skipped, failed);
    }

    Outcome check(PortalConnectionStore.PortalConnection connection) {
        long userId = connection.userId();
        Instant now = clock.instant();
        String portalId;
        String portalPassword;
        try {
            portalId = encryptor.decrypt(connection.encryptedPortalId());
            portalPassword = encryptor.decrypt(connection.encryptedPortalPw());
        } catch (PortalCryptoException e) {
            // 키 변경·값 손상. 로그인 자체가 불가능하므로 재연동 안내
            store.markDecryptFailed(userId, now);
            notifier.reconnect(userId);
            return Outcome.AUTH_FAILED;
        }

        PortalSession session;
        try {
            session = authClient.login(portalId, portalPassword);
        } catch (PortalAuthException e) {
            log.info("포털 로그인 거부 - 자동 확인 중단(user {}, 사유 {})", userId, e.reason());
            store.markAuthFailed(userId, now);
            notifier.reconnect(userId);
            return Outcome.AUTH_FAILED;
        } catch (PortalUnreachableException e) {
            log.warn("포털 로그인 실패(다음 주기 재시도, user {}): {}", userId, e.getMessage());
            // 확인 시각을 남겨 batch 맨 뒤로 보냄(계속 실패하는 계정이 앞자리를 차지해 다른 학생 확인이 밀리는 것 방지)
            store.touchChecked(userId, now);
            return Outcome.FAILED;
        }
        return compare(connection, session);
    }

    /** 로그인한 세션으로 성적을 읽어 저장된 기준점과 비교하고, 바뀌었으면 알림. 기준점이 없으면 기준점만 저장 */
    Outcome compare(PortalConnectionStore.PortalConnection connection, PortalSession session) {
        long userId = connection.userId();
        Instant now = clock.instant();
        PortalGrades grades;
        try {
            grades = fetcher.fetch(session);
        } catch (PortalGradesUnavailableException e) {
            log.info("성적 데이터를 읽지 못해 건너뜀(user {}): {}", userId, e.getMessage());
            store.touchChecked(userId, now);
            return Outcome.SKIPPED;
        } catch (PortalAuthException e) {
            // 로그인은 성공했는데 화면이 다시 로그인으로 돌아온 경우 - 세션이 붙지 않는 상태
            log.info("성적 화면 접근에 재로그인 요구(user {}): {}", userId, e.reason());
            store.markAuthFailed(userId, now);
            notifier.reconnect(userId);
            return Outcome.AUTH_FAILED;
        } catch (PortalUnreachableException e) {
            log.warn("성적 화면 요청 실패(다음 주기 재시도, user {}): {}", userId, e.getMessage());
            store.touchChecked(userId, now);
            return Outcome.FAILED;
        }

        GradeChangeDetector.Change change = detector.detect(codec.openFingerprint(connection.lastFingerprint()),
                codec.decode(connection.lastGradesJson()), grades);
        if (change.kind() == GradeChangeDetector.Change.Kind.UNCHANGED) {
            if (codec.sealed(connection.lastFingerprint()) && codec.sealed(connection.lastGradesJson())) {
                store.touchChecked(userId, now);
            } else {
                // 암호화 도입 전에 평문으로 저장된 값은 그대로 암호화해 다시 저장
                store.updateGrades(userId, codec.sealFingerprint(change.fingerprint()), codec.encode(grades.items()), now);
            }
            return Outcome.UNCHANGED;
        }
        store.updateGrades(userId, codec.sealFingerprint(change.fingerprint()), codec.encode(grades.items()), now);
        if (change.kind() == GradeChangeDetector.Change.Kind.FIRST) {
            return Outcome.FIRST;
        }
        notify(userId, change);
        return Outcome.CHANGED;
    }

    /** 알림 종류 선택은 감지 결과에만 의존하도록 분리(발송 수단은 {@link GradeAlertNotifier}) */
    private void notify(long userId, GradeChangeDetector.Change change) {
        if (change.newlyPublished() > 0) {
            notifier.published(userId, change.newlyPublished());
        } else if (change.added() > 0) {
            notifier.added(userId, change.added());
        } else {
            notifier.changed(userId);
        }
    }
}

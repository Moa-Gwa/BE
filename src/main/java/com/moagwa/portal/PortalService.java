package com.moagwa.portal;

import com.moagwa.common.exception.ApiException;
import com.moagwa.portal.PortalDto.ConnectRequest;
import com.moagwa.portal.PortalDto.GradeItem;
import com.moagwa.portal.PortalDto.Grades;
import com.moagwa.portal.PortalDto.Status;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 포털 계정 연동·해제·상태·성적 조회를 담당하는 응용 서비스.
 *
 * <p>책임은 흐름 조합과 응답 구성에 한정. 로그인 검증({@link PortalAuthClient}), 성적 조회
 * ({@link PortalGradeFetcher}), 암호화({@link SecretEncryptor}), 저장({@link PortalConnectionStore}),
 * 직렬화({@link PortalGradesCodec}), 성적 비교와 알림({@link PortalGradeSync})은 각 구현체가 담당
 * (SRP·DIP).
 *
 * <p>연동 시 실제 로그인으로 자격 증명을 확인한 뒤 저장하고, 확인 실패 시에는 아무 것도 저장하지 않음.
 * 틀린 비밀번호를 저장해 두면 주기 확인이 반복 실패해 학교 계정이 잠길 수 있기 때문.
 */
@Slf4j
@Service
public class PortalService {

    /** 트리니티 로그인 실패 허용 횟수와 기간. 학교 포털이 잠그기 전에 우리 쪽에서 먼저 멈춤 */
    private static final int LOGIN_FAILURE_LIMIT = 3;
    private static final Duration LOGIN_FAILURE_WINDOW = Duration.ofMinutes(30);

    /** 신규 트리니티 연동 일시 중단 안내. 가톨릭대 uCUPS 통합ID 이용약관 제20조 제2항 확인 전까지 */
    static final String NEW_CONNECTION_PAUSED_MESSAGE =
            "학교 측 확인 전까지 신규 트리니티 연동을 일시 중단했어요. 이미 연동한 계정은 내 정보에서 언제든 연동을 해제할 수 있어요.";
    static final String NEW_CONNECTION_PAUSED_DISCONNECTED_MESSAGE =
            "학교 측 공식 확인 전까지 신규 트리니티 연동을 일시 중단했어요.";

    private final PortalConnectionStore store;
    private final SecretEncryptor encryptor;
    private final PortalAuthClient authClient;
    private final PortalGradeFetcher fetcher;
    private final PortalGradesCodec codec;
    private final PortalGradeSync sync;
    private final Clock clock;
    /** 신규 연동 허용 여부. 기본은 중단(false)이며 학교 측 확인으로 재개할 때만 켬 */
    private final boolean newConnectionEnabled;
    // shortcut: 실패 기록은 서버 메모리(BE 1대 기준). 재시작하면 초기화되고 BE를 여러 대로 늘리면 DB나 Redis로 옮겨야 함
    private final Map<String, Deque<Instant>> loginFailures = new HashMap<>();

    PortalService(PortalConnectionStore store, SecretEncryptor encryptor, PortalAuthClient authClient,
                  PortalGradeFetcher fetcher, PortalGradesCodec codec, PortalGradeSync sync,
                  Clock clock, @Value("${moagwa.portal.new-connection-enabled:false}") boolean newConnectionEnabled) {
        this.store = store;
        this.encryptor = encryptor;
        this.authClient = authClient;
        this.fetcher = fetcher;
        this.codec = codec;
        this.sync = sync;
        this.clock = clock;
        this.newConnectionEnabled = newConnectionEnabled;
    }

    /** 기능 사용 가능 여부(암호화 키 설정 여부) */
    public boolean enabled() {
        return encryptor.enabled();
    }

    /** 로그인 확인 후 암호화 저장. 성적 화면을 읽을 수 있으면 첫 스냅샷도 저장(알림 없음) */
    public Status connect(long userId, ConnectRequest request) {
        requireEnabled();
        // 통합ID 이용약관(제20조 제2항) 확인 전까지 신규 연동·재연동을 받지 않음
        requireNewConnectionAllowed();
        // 트리니티 로그인과 같은 실패 제한 적용(다른 학생 아이디로 반복 시도해 학교 계정을 잠그는 것 방지).
        // 재연동 실패 시 기존 연동의 자동 확인도 중단해 반복 로그인을 막음
        VerifiedAccount account = authenticate(request.portalId(), request.portalPassword(),
                () -> store.find(userId).ifPresent(connection -> store.markAuthFailed(userId, clock.instant())));
        save(userId, account, request.portalPassword());
        return status(userId);
    }

    /** 트리니티 로그인으로 확인한 포털 계정. idHash는 계정을 찾는 검색용 해시 */
    public record VerifiedAccount(String portalId, String idHash, PortalSession session) {
    }

    /** 트리니티 로그인. 포털 로그인이 성공하면 재학생으로 보고 계정을 돌려줌. 실패가 쌓이면 학교 계정 잠금 전에 막음 */
    public VerifiedAccount authenticate(String rawPortalId, String password) {
        return authenticate(rawPortalId, password, () -> { });
    }

    /**
     * 트리니티 로그인 전 신규 연동 차단 확인. 신규 연동이 중단된 동안에는 이미 연동한 포털 계정만 로그인 허용
     * (기존 연동자는 계정에 로그인해 연동을 해제할 수 있어야 함)
     */
    public void requireConnectedAccount(String rawPortalId) {
        requireEnabled();
        if (newConnectionEnabled) {
            return;
        }
        if (store.findUserIdByPortalIdHash(lookupHash(rawPortalId.trim())).isEmpty()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, NEW_CONNECTION_PAUSED_MESSAGE);
        }
    }

    private VerifiedAccount authenticate(String rawPortalId, String password, Runnable onRejected) {
        requireEnabled();
        String portalId = rawPortalId.trim();
        String idHash = lookupHash(portalId);
        Instant now = clock.instant();
        synchronized (loginFailures) {
            loginFailures.values().removeIf(times -> {
                times.removeIf(time -> time.isBefore(now.minus(LOGIN_FAILURE_WINDOW)));
                return times.isEmpty();
            });
            if (loginFailures.getOrDefault(idHash, new ArrayDeque<>()).size() >= LOGIN_FAILURE_LIMIT) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                        "로그인에 여러 번 실패했어요. 학교 계정이 잠기지 않도록 30분 뒤에 다시 시도해 주세요.");
            }
            // 동시 요청이 제한을 넘지 못하도록 포털에 묻기 전에 실패로 먼저 기록하고, 성공하면 지움
            loginFailures.computeIfAbsent(idHash, key -> new ArrayDeque<>()).addLast(now);
        }
        PortalSession session;
        try {
            session = portalLogin(portalId, password, onRejected);
        } catch (PortalUnreachableException e) {
            // 포털 장애는 비밀번호 실패가 아니므로 먼저 기록한 한 건을 되돌림
            synchronized (loginFailures) {
                loginFailures.computeIfPresent(idHash, (key, times) -> times.remove(now) && times.isEmpty() ? null : times);
            }
            log.warn("포털 로그인 요청 실패: {}", e.getMessage());
            throw new ApiException(HttpStatus.BAD_GATEWAY, "지금은 포털에 연결하지 못했어요. 잠시 후 다시 시도해 주세요.");
        }
        synchronized (loginFailures) {
            loginFailures.remove(idHash);
        }
        return new VerifiedAccount(portalId, idHash, session);
    }

    /** 이 포털 계정을 이미 연동한 모아과 계정 */
    public Optional<Long> connectedUserId(String idHash) {
        return store.findUserIdByPortalIdHash(idHash);
    }

    /**
     * 확인한 계정을 암호화 저장하고 로그인한 세션으로 바로 성적 확인. 처음이면 기준점만 남기고,
     * 다시 연동한 경우 기준점과 비교해 그 사이 바뀐 성적을 바로 알림. 성적을 못 읽어도 연동 자체는 성공
     */
    public void save(long userId, VerifiedAccount account, String password) {
        // 저장 단계에서도 신규 연동 차단. 이미 연동한 계정의 갱신만 허용(로그인 경로 방어)
        if (!newConnectionEnabled && store.find(userId).isEmpty()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, NEW_CONNECTION_PAUSED_MESSAGE);
        }
        store.save(userId, account.idHash(), encryptor.encrypt(account.portalId()), encryptor.encrypt(password),
                clock.instant());
        if (fetcher.configured()) {
            store.find(userId).ifPresent(connection -> sync.compare(connection, account.session()));
        }
    }

    private String lookupHash(String portalId) {
        return encryptor.lookupHash(portalId.toLowerCase(Locale.ROOT));
    }

    private PortalSession portalLogin(String portalId, String password, Runnable onRejected) {
        try {
            return authClient.login(portalId, password);
        } catch (PortalAuthException e) {
            onRejected.run();
            throw new ApiException(HttpStatus.UNAUTHORIZED, e.getMessage());
        }
    }

    /** 연동 해제. 암호화한 자격 증명과 저장한 성적을 즉시 삭제 */
    public void disconnect(long userId) {
        store.delete(userId);
    }

    public Status status(long userId) {
        if (!enabled()) {
            return new Status("DISABLED", null, null, null, 0, false, !newConnectionEnabled,
                    "포털 연동 기능이 아직 켜지지 않았어요.");
        }
        return store.find(userId).map(this::toStatus).orElseGet(() -> new Status("DISCONNECTED",
                null, null, null, 0, fetcher.configured(), !newConnectionEnabled,
                newConnectionEnabled ? "포털 계정을 연동하면 성적이 입력될 때 알림을 보내 드려요."
                        : NEW_CONNECTION_PAUSED_DISCONNECTED_MESSAGE));
    }

    public Grades grades(long userId) {
        requireEnabled();
        PortalConnectionStore.PortalConnection connection = store.find(userId)
                .orElseThrow(() -> ApiException.notFound("포털 계정을 먼저 연동해 주세요."));
        List<GradeItem> items = codec.decode(connection.lastGradesJson()).stream()
                .map(grade -> new GradeItem(grade.term(), grade.courseCode(), grade.courseName(), grade.section(),
                        grade.category(), grade.credits(), grade.grade(), grade.score(), grade.evaluation(),
                        grade.professor(), grade.published()))
                .toList();
        return new Grades(items, connection.lastCheckedAt());
    }

    private Status toStatus(PortalConnectionStore.PortalConnection connection) {
        if (connection.erased()) {
            return new Status(PortalConnectionStore.AUTH_FAILED, null, connection.lastCheckedAt(),
                    connection.createdAt(), 0, fetcher.configured(), !newConnectionEnabled,
                    "로그인 실패 뒤 보관 기간이 지나 저장한 포털 계정과 성적을 지웠어요. 다시 연동해 주세요.");
        }
        int gradeCount = codec.decode(connection.lastGradesJson()).size();
        String maskedId;
        try {
            maskedId = mask(encryptor.decrypt(connection.encryptedPortalId()));
        } catch (PortalCryptoException e) {
            log.warn("포털 계정을 복호화하지 못했습니다(user {}). 재연동 필요", connection.userId());
            return new Status(PortalConnectionStore.AUTH_FAILED, null, connection.lastCheckedAt(),
                    connection.createdAt(), 0, fetcher.configured(), !newConnectionEnabled,
                    "저장된 포털 계정을 읽지 못했어요. 다시 연동해 주세요.");
        }
        if (PortalConnectionStore.AUTH_FAILED.equals(connection.status())) {
            return new Status(PortalConnectionStore.AUTH_FAILED, maskedId, connection.lastCheckedAt(),
                    connection.createdAt(), gradeCount, fetcher.configured(), !newConnectionEnabled,
                    "포털 로그인에 실패해 자동 확인을 멈췄어요. 비밀번호를 확인한 뒤 다시 연동해 주세요.");
        }
        return new Status(PortalConnectionStore.ACTIVE, maskedId, connection.lastCheckedAt(),
                connection.createdAt(), gradeCount, fetcher.configured(), !newConnectionEnabled,
                fetcher.configured() ? "성적이 바뀌면 알려 드려요."
                        : "연동은 확인했지만 성적 화면 주소가 아직 설정되지 않아 알림은 보내지 않아요.");
    }

    /** 포털 아이디 가운데 가림(예: 20211234 → 2021**34) */
    static String mask(String portalId) {
        if (portalId == null || portalId.length() <= 4) {
            return "****";
        }
        if (portalId.length() <= 6) {
            return portalId.substring(0, 2) + "**";
        }
        return portalId.substring(0, 4) + "**" + portalId.substring(portalId.length() - 2);
    }

    private void requireEnabled() {
        if (!enabled()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "포털 연동 기능이 아직 켜지지 않았어요.");
        }
    }

    private void requireNewConnectionAllowed() {
        if (!newConnectionEnabled) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, NEW_CONNECTION_PAUSED_MESSAGE);
        }
    }
}

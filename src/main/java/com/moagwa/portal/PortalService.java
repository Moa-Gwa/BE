package com.moagwa.portal;

import com.moagwa.common.exception.ApiException;
import com.moagwa.portal.PortalDto.ConnectRequest;
import com.moagwa.portal.PortalDto.GradeItem;
import com.moagwa.portal.PortalDto.Grades;
import com.moagwa.portal.PortalDto.Status;
import java.time.Clock;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 포털 계정 연동·해제·상태·성적 조회를 담당하는 응용 서비스.
 *
 * <p>책임은 흐름 조합과 응답 구성에 한정. 로그인 검증({@link PortalAuthClient}), 성적 조회
 * ({@link PortalGradeFetcher}), 암호화({@link SecretEncryptor}), 저장({@link PortalConnectionStore}),
 * 직렬화({@link PortalGradesCodec}), 지문 계산({@link GradeChangeDetector})는 각 인터페이스 구현체가 담당
 * (SRP·DIP).
 *
 * <p>연동 시 실제 로그인으로 자격 증명을 확인한 뒤 저장하고, 확인 실패 시에는 아무 것도 저장하지 않음.
 * 틀린 비밀번호를 저장해 두면 주기 확인이 반복 실패해 학교 계정이 잠길 수 있기 때문.
 */
@Slf4j
@Service
public class PortalService {

    private final PortalConnectionStore store;
    private final SecretEncryptor encryptor;
    private final PortalAuthClient authClient;
    private final PortalGradeFetcher fetcher;
    private final PortalGradesCodec codec;
    private final GradeChangeDetector detector;
    private final Clock clock;

    PortalService(PortalConnectionStore store, SecretEncryptor encryptor, PortalAuthClient authClient,
                  PortalGradeFetcher fetcher, PortalGradesCodec codec, GradeChangeDetector detector, Clock clock) {
        this.store = store;
        this.encryptor = encryptor;
        this.authClient = authClient;
        this.fetcher = fetcher;
        this.codec = codec;
        this.detector = detector;
        this.clock = clock;
    }

    /** 기능 사용 가능 여부(암호화 키 설정 여부) */
    public boolean enabled() {
        return encryptor.enabled();
    }

    /** 로그인 확인 후 암호화 저장. 성적 화면을 읽을 수 있으면 첫 스냅샷도 저장(알림 없음) */
    public Status connect(long userId, ConnectRequest request) {
        requireEnabled();
        String portalId = request.portalId().trim();
        PortalSession session;
        try {
            session = authClient.login(portalId, request.portalPassword());
        } catch (PortalAuthException e) {
            // 재연동 실패 시 기존 연동의 자동 확인도 중단해 반복 로그인을 막음
            store.find(userId).ifPresent(connection -> store.markAuthFailed(userId, clock.instant()));
            throw new ApiException(HttpStatus.UNAUTHORIZED, e.getMessage());
        } catch (PortalUnreachableException e) {
            log.warn("포털 로그인 요청 실패: {}", e.getMessage());
            throw new ApiException(HttpStatus.BAD_GATEWAY, "지금은 포털에 연결하지 못했어요. 잠시 후 다시 시도해 주세요.");
        }
        store.save(userId, encryptor.encrypt(portalId), encryptor.encrypt(request.portalPassword()),
                clock.instant());
        firstSnapshot(userId, session);
        return status(userId);
    }

    /** 연동 해제. 암호화한 자격 증명과 저장한 성적을 즉시 삭제 */
    public void disconnect(long userId) {
        store.delete(userId);
    }

    public Status status(long userId) {
        if (!enabled()) {
            return new Status("DISABLED", null, null, null, 0, false, "포털 연동 기능이 아직 켜지지 않았어요.");
        }
        return store.find(userId).map(this::toStatus).orElseGet(() -> new Status("DISCONNECTED",
                null, null, null, 0, fetcher.configured(),
                "포털 계정을 연동하면 성적이 입력될 때 알림을 보내 드려요."));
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
        int gradeCount = codec.decode(connection.lastGradesJson()).size();
        String maskedId;
        try {
            maskedId = mask(encryptor.decrypt(connection.encryptedPortalId()));
        } catch (PortalCryptoException e) {
            log.warn("포털 계정을 복호화하지 못했습니다(user {}). 재연동 필요", connection.userId());
            return new Status(PortalConnectionStore.AUTH_FAILED, null, connection.lastCheckedAt(),
                    connection.createdAt(), 0, fetcher.configured(),
                    "저장된 포털 계정을 읽지 못했어요. 다시 연동해 주세요.");
        }
        if (PortalConnectionStore.AUTH_FAILED.equals(connection.status())) {
            return new Status(PortalConnectionStore.AUTH_FAILED, maskedId, connection.lastCheckedAt(),
                    connection.createdAt(), gradeCount, fetcher.configured(),
                    "포털 로그인에 실패해 자동 확인을 멈췄어요. 비밀번호를 확인한 뒤 다시 연동해 주세요.");
        }
        return new Status(PortalConnectionStore.ACTIVE, maskedId, connection.lastCheckedAt(),
                connection.createdAt(), gradeCount, fetcher.configured(),
                fetcher.configured() ? "성적이 바뀌면 알려 드려요."
                        : "연동은 확인했지만 성적 화면 주소가 아직 설정되지 않아 알림은 보내지 않아요.");
    }

    /**
     * 연동 직후 성적 스냅샷 저장. 다음 확인에서 '바뀐 것'만 알리기 위한 기준점이고,
     * 성적을 못 읽어도 연동 자체는 성공이므로 실패는 기록만 남김.
     */
    private void firstSnapshot(long userId, PortalSession session) {
        if (!fetcher.configured()) {
            return;
        }
        try {
            PortalGrades grades = fetcher.fetch(session);
            store.updateGrades(userId, detector.fingerprint(grades), codec.encode(grades.items()),
                    clock.instant());
        } catch (RuntimeException e) {
            log.info("연동 직후 성적을 읽지 못했습니다(user {}): {}", userId, e.getMessage());
        }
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
}

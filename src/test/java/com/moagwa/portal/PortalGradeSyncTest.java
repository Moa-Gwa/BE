package com.moagwa.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 성적 동기화 검증: 변화 없음·첫 스냅샷·공개 전환·신규 과목·변경 알림, 인증 실패 시 중단, 장애 시 유지 */
class PortalGradeSyncTest {

    private static final byte[] KEY = "moagwa-test-key-0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final Instant NOW = Instant.parse("2026-12-14T03:00:00Z");

    private final PortalConnectionStore store = mock(PortalConnectionStore.class);
    private final PortalAuthClient authClient = mock(PortalAuthClient.class);
    private final PortalGradeFetcher fetcher = mock(PortalGradeFetcher.class);
    private final GradeAlertNotifier notifier = mock(GradeAlertNotifier.class);
    private final ObjectMapper json = new ObjectMapper();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private PortalGradesCodec codec;
    private Sha256GradeChangeDetector detector;
    private AesGcmSecretEncryptor encryptor;
    private PortalGradeSync sync;
    private PortalSession session;

    @BeforeEach
    void setUp() {
        detector = new Sha256GradeChangeDetector(json);
        encryptor = new AesGcmSecretEncryptor(Base64.getEncoder().encodeToString(KEY));
        codec = new PortalGradesCodec(json, encryptor);
        sync = new PortalGradeSync(store, encryptor, authClient, fetcher, detector, codec, notifier, clock, 20, 3);
        session = new PortalSession(new PortalCookieJar());
        when(fetcher.configured()).thenReturn(true);
    }

    private static PortalGrades.Grade grade(String name, String grade, String score) {
        return new PortalGrades.Grade("2026-2학기", "GRC2" + name.hashCode(), name, "01", "전공필수", "3", grade,
                score, "평가완료", "김교수", "", "");
    }

    private PortalConnectionStore.PortalConnection connection(String fingerprint, PortalGrades previous) {
        return new PortalConnectionStore.PortalConnection(7L, encryptor.encrypt("20211234"),
                encryptor.encrypt("pw-1234"), PortalConnectionStore.ACTIVE, codec.sealFingerprint(fingerprint),
                previous == null ? null : codec.encode(previous.items()), null, NOW);
    }

    /** 저장한 지문(암호화)이 이 성적의 지문인지 */
    private String sealedFingerprintOf(PortalGrades grades) {
        String expected = detector.fingerprint(grades);
        return argThat(stored -> stored != null && stored.startsWith("v1:")
                && expected.equals(codec.openFingerprint(stored)));
    }

    private void stubFetched(PortalGrades grades) {
        when(authClient.login("20211234", "pw-1234")).thenReturn(session);
        when(fetcher.fetch(session)).thenReturn(grades);
    }

    @Test
    void 정해진_수만큼_동시에_확인한다() {
        // 세 계정의 로그인이 동시에 진행 중일 때만 모두 통과(차례로 확인하면 기다리다 시간 초과)
        java.util.concurrent.CountDownLatch together = new java.util.concurrent.CountDownLatch(3);
        java.util.concurrent.atomic.AtomicInteger overlapped = new java.util.concurrent.atomic.AtomicInteger();
        when(authClient.login(anyString(), anyString())).thenAnswer(invocation -> {
            together.countDown();
            if (together.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                overlapped.incrementAndGet();
            }
            throw new PortalUnreachableException("연결 실패");
        });
        when(store.active(20)).thenReturn(java.util.List.of(connection("a", null), connection("b", null),
                connection("c", null)));

        PortalGradeSync.Summary summary = sync.checkAll();

        assertThat(summary.checked()).isEqualTo(3);
        assertThat(summary.failed()).isEqualTo(3);
        assertThat(overlapped.get()).isEqualTo(3);
    }

    @Test
    void 설정이_없으면_로그인을_시도하지_않는다() {
        when(fetcher.configured()).thenReturn(false);
        PortalGradeSync disabled = new PortalGradeSync(store, new AesGcmSecretEncryptor(""), authClient, fetcher,
                detector, codec, notifier, clock, 20, 3);

        assertThat(disabled.checkAll().checked()).isZero();
        verify(authClient, never()).login(anyString(), anyString());
        verify(store, never()).active(anyInt());
    }

    @Test
    void 성적이_그대로면_확인시각만_갱신한다() {
        PortalGrades grades = new PortalGrades(List.of(grade("자료구조", "비공개", "비공개")));
        stubFetched(grades);

        PortalGradeSync.Outcome outcome = sync.check(connection(detector.fingerprint(grades), grades));

        assertThat(outcome).isEqualTo(PortalGradeSync.Outcome.UNCHANGED);
        verify(store).touchChecked(7L, NOW);
        verify(notifier, never()).changed(anyLong());
        verify(notifier, never()).published(anyLong(), anyLong());
        verify(notifier, never()).added(anyLong(), anyLong());
    }

    @Test
    void 평문으로_저장돼_있던_성적은_그대로면_암호화해_다시_저장한다() {
        PortalGrades grades = new PortalGrades(List.of(grade("자료구조", "비공개", "비공개")));
        stubFetched(grades);
        // 암호화 도입 전 형식: 평문 지문과 평문 JSON
        String plainJson = "[{\"term\":\"2026-2학기\",\"courseCode\":\"" + grades.items().get(0).courseCode()
                + "\",\"courseName\":\"자료구조\",\"section\":\"01\",\"category\":\"전공필수\",\"credits\":\"3\","
                + "\"grade\":\"비공개\",\"score\":\"비공개\",\"evaluation\":\"평가완료\",\"professor\":\"김교수\","
                + "\"retakeYear\":\"\",\"retakeCourseCode\":\"\"}]";
        PortalConnectionStore.PortalConnection legacy = new PortalConnectionStore.PortalConnection(7L,
                encryptor.encrypt("20211234"), encryptor.encrypt("pw-1234"), PortalConnectionStore.ACTIVE,
                detector.fingerprint(grades), plainJson, null, NOW);

        PortalGradeSync.Outcome outcome = sync.check(legacy);

        assertThat(outcome).isEqualTo(PortalGradeSync.Outcome.UNCHANGED);
        verify(store).updateGrades(eq(7L), sealedFingerprintOf(grades),
                argThat(json -> json.startsWith("v1:") && !json.contains("자료구조")), eq(NOW));
        verify(notifier, never()).changed(anyLong());
    }

    @Test
    void 처음_확인한_성적은_저장만_하고_알리지_않는다() {
        PortalGrades grades = new PortalGrades(List.of(grade("자료구조", "비공개", "비공개")));
        stubFetched(grades);

        PortalGradeSync.Outcome outcome = sync.check(connection(null, null));

        assertThat(outcome).isEqualTo(PortalGradeSync.Outcome.FIRST);
        verify(store).updateGrades(eq(7L), sealedFingerprintOf(grades), anyString(), eq(NOW));
        verify(notifier, never()).changed(anyLong());
    }

    @Test
    void 비공개에서_공개로_바뀌면_공개_알림을_보낸다() {
        PortalGrades before = new PortalGrades(List.of(grade("자료구조", "비공개", "비공개")));
        PortalGrades after = new PortalGrades(List.of(grade("자료구조", "A+", "95")));
        stubFetched(after);

        PortalGradeSync.Outcome outcome = sync.check(connection(detector.fingerprint(before), before));

        assertThat(outcome).isEqualTo(PortalGradeSync.Outcome.CHANGED);
        verify(notifier).published(7L, 1);
        verify(store).updateGrades(eq(7L), sealedFingerprintOf(after), anyString(), eq(NOW));
    }

    @Test
    void 새_과목은_추가_알림을_보낸다() {
        PortalGrades before = new PortalGrades(List.of(grade("자료구조", "A+", "95")));
        PortalGrades after = new PortalGrades(List.of(grade("자료구조", "A+", "95"), grade("운영체제", "B+", "85")));
        stubFetched(after);

        sync.check(connection(detector.fingerprint(before), before));

        verify(notifier).added(7L, 1);
    }

    @Test
    void 성적이_바뀌면_변경_알림을_보낸다() {
        PortalGrades before = new PortalGrades(List.of(grade("자료구조", "A+", "95")));
        PortalGrades after = new PortalGrades(List.of(grade("자료구조", "A0", "92")));
        stubFetched(after);

        sync.check(connection(detector.fingerprint(before), before));

        verify(notifier).changed(7L);
    }

    @Test
    void 담당교수만_바뀌면_알리지_않는다() {
        PortalGrades.Grade base = grade("자료구조", "A+", "95");
        PortalGrades before = new PortalGrades(List.of(base));
        PortalGrades after = new PortalGrades(List.of(new PortalGrades.Grade(base.term(), base.courseCode(),
                base.courseName(), base.section(), base.category(), base.credits(), base.grade(), base.score(),
                base.evaluation(), "최교수", "", "")));
        stubFetched(after);

        PortalGradeSync.Outcome outcome = sync.check(connection(detector.fingerprint(before), before));

        assertThat(outcome).isEqualTo(PortalGradeSync.Outcome.UNCHANGED);
        verify(notifier, never()).changed(anyLong());
    }

    @Test
    void 로그인이_거부되면_자동확인_중단과_재연동_안내를_한다() {
        when(authClient.login(anyString(), anyString()))
                .thenThrow(new PortalAuthException(PortalAuthException.Reason.INVALID_CREDENTIALS, "불일치"));

        PortalGradeSync.Outcome outcome = sync.check(connection("old", null));

        assertThat(outcome).isEqualTo(PortalGradeSync.Outcome.AUTH_FAILED);
        // 비밀번호를 지우고 상태를 바꿔 재연동 전까지 반복 로그인 차단
        verify(store).markAuthFailed(7L, NOW);
        verify(store, never()).updateGrades(anyLong(), anyString(), anyString(), any());
        verify(notifier).reconnect(7L);
    }

    @Test
    void 실패_횟수를_넘긴_계정도_자동확인을_중단한다() {
        when(authClient.login(anyString(), anyString()))
                .thenThrow(new PortalAuthException(PortalAuthException.Reason.LOCKED, "잠김"));

        assertThat(sync.check(connection("old", null))).isEqualTo(PortalGradeSync.Outcome.AUTH_FAILED);
        verify(store).markAuthFailed(7L, NOW);
        verify(notifier).reconnect(7L);
    }

    @Test
    void 포털이_장애면_연동을_유지하고_알리지_않는다() {
        when(authClient.login(anyString(), anyString())).thenThrow(new PortalUnreachableException("연결 실패"));

        PortalGradeSync.Outcome outcome = sync.check(connection("old", null));

        assertThat(outcome).isEqualTo(PortalGradeSync.Outcome.FAILED);
        verify(store, never()).markAuthFailed(anyLong(), any());
        verify(notifier, never()).changed(anyLong());
        // 계속 실패하는 계정이 다음 batch 앞자리를 차지하지 않게 확인 시각을 남김
        verify(store).touchChecked(7L, NOW);
    }

    @Test
    void 성적을_읽지_못하면_건너뛰고_알리지_않는다() {
        when(authClient.login(anyString(), anyString())).thenReturn(session);
        when(fetcher.fetch(session)).thenThrow(new PortalGradesUnavailableException("주소 미설정"));

        PortalGradeSync.Outcome outcome = sync.check(connection("old", null));

        assertThat(outcome).isEqualTo(PortalGradeSync.Outcome.SKIPPED);
        verify(store).touchChecked(7L, NOW);
        verify(notifier, never()).changed(anyLong());
    }

    @Test
    void 복호화할_수_없는_계정은_로그인_없이_재연동을_안내한다() {
        PortalConnectionStore.PortalConnection broken = new PortalConnectionStore.PortalConnection(7L, "v1:broken",
                "v1:broken", PortalConnectionStore.ACTIVE, null, null, null, NOW);

        PortalGradeSync.Outcome outcome = sync.check(broken);

        assertThat(outcome).isEqualTo(PortalGradeSync.Outcome.AUTH_FAILED);
        // 키 설정 실수로 전체 연동의 비밀번호가 지워지지 않도록 암호문 유지
        verify(store).markDecryptFailed(7L, NOW);
        verify(store, never()).markAuthFailed(anyLong(), any());
        verify(authClient, never()).login(anyString(), anyString());
        verify(notifier).reconnect(7L);
    }
}

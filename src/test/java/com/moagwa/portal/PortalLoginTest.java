package com.moagwa.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.ObjectMapper;
import com.moagwa.auth.JwtService;
import com.moagwa.user.User;
import com.moagwa.user.UserRepository;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** 트리니티 로그인. 포털 로그인은 가짜로 바꿔 실제 학교 계정 없이 검증 */
@SpringBootTest(properties = {
        "moagwa.portal.encryption-key=bW9hZ3dhLWxvY2FsLWRldi1vbmx5LXBvcnRhbC1rZXk=",
        "moagwa.portal.grades-url=https://uportal.catholic.ac.kr/portal/grade",
        // 이 테스트는 연동 중단 이전 동작(트리니티 로그인 본체)을 검증. 중단 모드는 PortalNewConnectionPausedTest
        "moagwa.portal.new-connection-enabled=true",
        "moagwa.portal.check-interval=PT24H",
        "moagwa.portal.initial-delay=PT24H"})
@AutoConfigureMockMvc
class PortalLoginTest {

    private static final String GRADES_HTML = """
            <table><tr><th>교과목번호</th><th>과목명</th><th>이수구분</th><th>학점</th><th>성적</th><th>점수</th>
                      <th>평가여부</th><th>담당교수</th></tr>
            <tr><td>GRC2101</td><td>자료구조</td><td>전공필수</td><td>3</td><td>비공개</td><td>비공개</td>
                <td>미평가</td><td>김교수</td></tr></table>
            """;

    @MockitoBean CatholicPortalClient portal;
    @MockitoBean GradeAlertNotifier notifier;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JwtService jwt;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;

    private String portalId;

    @BeforeEach
    void setUp() {
        portalId = "t" + UUID.randomUUID().toString().substring(0, 8);
        when(portal.login(anyString(), anyString())).thenReturn(new PortalSession(new PortalCookieJar()));
        when(portal.get(anyString(), any(PortalSession.class)))
                .thenAnswer(invocation -> new PortalHttpClient.Page(200, invocation.getArgument(0), GRADES_HTML));
    }

    private String body(String id, String password) throws Exception {
        return json.writeValueAsString(Map.of("portalId", id, "portalPassword", password));
    }

    @Test
    void 처음_로그인하면_계정을_만들고_바로_재학생_인증과_성적_알림_연동까지_한다() throws Exception {
        long before = users.count();

        mvc.perform(post("/api/auth/portal").contentType(MediaType.APPLICATION_JSON).content(body(portalId, "pw-1234")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verified").value(true))
                .andExpect(cookie().exists("moagwa_session"));

        assertThat(users.count()).isEqualTo(before + 1);
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT c.encrypted_portal_id, c.encrypted_portal_pw, c.portal_id_hash, u.verified_at, u.auth_provider
                  FROM portal_connections c JOIN users u ON u.id = c.user_id
                 ORDER BY c.updated_at DESC LIMIT 1""");
        assertThat(row.get("auth_provider")).isEqualTo("PORTAL");
        assertThat(row.get("verified_at")).isNotNull();
        assertThat((String) row.get("portal_id_hash")).hasSize(64).doesNotContain(portalId);
        assertThat((String) row.get("encrypted_portal_pw")).startsWith("v1:").doesNotContain("pw-1234");
    }

    @Test
    void 다시_로그인하면_같은_계정이다() throws Exception {
        mvc.perform(post("/api/auth/portal").contentType(MediaType.APPLICATION_JSON).content(body(portalId, "pw-1234")));
        long after = users.count();

        // 대소문자와 앞뒤 공백이 달라도 같은 포털 아이디
        mvc.perform(post("/api/auth/portal").contentType(MediaType.APPLICATION_JSON)
                        .content(body(" " + portalId.toUpperCase() + " ", "pw-1234")))
                .andExpect(status().isOk());

        assertThat(users.count()).isEqualTo(after);
    }

    @Test
    void 다시_로그인하면_그_사이_공개된_성적을_바로_알린다() throws Exception {
        mvc.perform(post("/api/auth/portal").contentType(MediaType.APPLICATION_JSON).content(body(portalId, "pw-1234")))
                .andExpect(status().isOk());
        verify(notifier, times(0)).published(anyLong(), anyLong());

        // 정기 확인 전에 성적이 공개되고 학생이 다시 로그인
        when(portal.get(anyString(), any(PortalSession.class))).thenAnswer(invocation -> new PortalHttpClient.Page(200,
                invocation.getArgument(0), GRADES_HTML.replace("<td>비공개</td><td>비공개</td>", "<td>A+</td><td>95</td>")));
        mvc.perform(post("/api/auth/portal").contentType(MediaType.APPLICATION_JSON).content(body(portalId, "pw-1234")))
                .andExpect(status().isOk());

        verify(notifier).published(anyLong(), eq(1L));
    }

    @Test
    void 같은_포털_아이디를_연동한_카카오_계정이_있으면_그_계정으로_로그인한다() throws Exception {
        User kakao = users.save(new User("KAKAO", "k-" + portalId, "카카오학생"));
        mvc.perform(post("/api/portal/connect").header("Authorization", "Bearer " + jwt.issueStudent(kakao.getId()))
                        .contentType(MediaType.APPLICATION_JSON).content(body(portalId, "pw-1234")))
                .andExpect(status().isOk());
        long before = users.count();

        mvc.perform(post("/api/auth/portal").contentType(MediaType.APPLICATION_JSON).content(body(portalId, "pw-1234")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value("카카오학생"))
                .andExpect(jsonPath("$.verified").value(true));

        assertThat(users.count()).isEqualTo(before);
        assertThat(users.findById(kakao.getId()).orElseThrow().isVerified()).isTrue();
    }

    @Test
    void 비밀번호가_틀리면_계정을_만들지_않고_세_번_틀리면_포털에_더_묻지_않는다() throws Exception {
        when(portal.login(anyString(), anyString())).thenThrow(
                new PortalAuthException(PortalAuthException.Reason.INVALID_CREDENTIALS, "비밀번호 불일치"));
        long before = users.count();

        for (int i = 0; i < 3; i++) {
            mvc.perform(post("/api/auth/portal").contentType(MediaType.APPLICATION_JSON).content(body(portalId, "wrong")))
                    .andExpect(status().isUnauthorized());
        }
        // 학교 포털이 계정을 잠그기 전에 우리 쪽에서 멈춤
        mvc.perform(post("/api/auth/portal").contentType(MediaType.APPLICATION_JSON).content(body(portalId, "wrong")))
                .andExpect(status().isTooManyRequests());

        verify(portal, times(3)).login(anyString(), anyString());
        assertThat(users.count()).isEqualTo(before);
    }

    @Test
    void 동시에_여러_번_틀려도_포털에는_세_번까지만_묻는다() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        when(portal.login(anyString(), anyString())).thenAnswer(invocation -> {
            release.await(10, TimeUnit.SECONDS);
            throw new PortalAuthException(PortalAuthException.Reason.INVALID_CREDENTIALS, "비밀번호 불일치");
        });
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            CompletionService<Integer> done = new ExecutorCompletionService<>(pool);
            for (int i = 0; i < 8; i++) {
                done.submit(() -> mvc.perform(post("/api/auth/portal").contentType(MediaType.APPLICATION_JSON)
                        .content(body(portalId, "wrong"))).andReturn().getResponse().getStatus());
            }
            // 포털 응답 전에 다섯 건이 먼저 거절됨
            for (int i = 0; i < 5; i++) {
                Future<Integer> rejected = done.poll(10, TimeUnit.SECONDS);
                assertThat(rejected).isNotNull();
                assertThat(rejected.get()).isEqualTo(429);
            }
        } finally {
            release.countDown();
            pool.shutdown();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }
        verify(portal, times(3)).login(anyString(), anyString());
    }

    @Test
    void 포털_장애는_로그인_실패_횟수에_넣지_않는다() throws Exception {
        when(portal.login(anyString(), anyString())).thenThrow(new PortalUnreachableException("점검"));

        for (int i = 0; i < 4; i++) {
            mvc.perform(post("/api/auth/portal").contentType(MediaType.APPLICATION_JSON).content(body(portalId, "pw-1234")))
                    .andExpect(status().isBadGateway());
        }
    }
}

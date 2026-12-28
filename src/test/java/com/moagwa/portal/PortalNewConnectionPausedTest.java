package com.moagwa.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.ObjectMapper;
import com.moagwa.auth.JwtService;
import com.moagwa.user.User;
import com.moagwa.user.UserRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 신규 트리니티 연동 일시 중단 모드(기본값). 가톨릭대 uCUPS 통합ID 이용약관 제20조 제2항 확인 전까지
 * 새 연동·재연동·미연동 계정의 트리니티 로그인을 막고, 기존 연동의 조회·로그인·해제는 유지한다.
 */
@SpringBootTest(properties = {
        "moagwa.portal.encryption-key=bW9hZ3dhLWxvY2FsLWRldi1vbmx5LXBvcnRhbC1rZXk=",
        "moagwa.portal.grades-url=https://uportal.catholic.ac.kr/portal/grade",
        "moagwa.portal.check-interval=PT24H",
        "moagwa.portal.initial-delay=PT24H"})
@AutoConfigureMockMvc
class PortalNewConnectionPausedTest {

    private static final String GRADES_HTML = """
            <table><tr><th>교과목번호</th><th>과목명</th><th>이수구분</th><th>학점</th><th>성적</th><th>점수</th>
                      <th>평가여부</th><th>담당교수</th></tr>
            <tr><td>GRC2101</td><td>자료구조</td><td>전공필수</td><td>3</td><td>A+</td><td>95</td>
                <td>평가완료</td><td>김교수</td></tr></table>
            """;

    @MockitoBean CatholicPortalClient portal;
    @MockitoBean GradeAlertNotifier notifier;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JwtService jwt;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired PortalConnectionStore store;
    @Autowired SecretEncryptor encryptor;
    @Autowired PortalGradeScheduler scheduler;

    private User student;
    private String tag;

    @BeforeEach
    void setUp() {
        tag = UUID.randomUUID().toString().substring(0, 8);
        student = users.save(new User("DEV", "p-" + tag, "학생" + tag));
        when(portal.login(anyString(), anyString())).thenReturn(new PortalSession(new PortalCookieJar()));
        when(portal.get(anyString(), any(PortalSession.class)))
                .thenAnswer(invocation -> new PortalHttpClient.Page(200, invocation.getArgument(0), GRADES_HTML));
    }

    private String token(User user) {
        return "Bearer " + jwt.issueStudent(user.getId());
    }

    private String body(String id, String password) throws Exception {
        return json.writeValueAsString(Map.of("portalId", id, "portalPassword", password));
    }

    private long connectionCount(User user) {
        return jdbc.queryForObject("SELECT count(*) FROM portal_connections WHERE user_id = ?", Long.class,
                user.getId());
    }

    /** 실제 학기 이전에 연동해 둔 기존 연동을 DB에 직접 넣는다(연동 API는 중단 상태) */
    private void seedConnection(User user, String portalId, String password) {
        store.save(user.getId(), encryptor.lookupHash(portalId.toLowerCase(Locale.ROOT)),
                encryptor.encrypt(portalId), encryptor.encrypt(password), Instant.now());
    }

    @Test
    void 신규_연동_요청은_503과_일시_중단_안내로_막고_포털에_로그인하지_않는다() throws Exception {
        mvc.perform(get("/api/portal/status").header("Authorization", token(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISCONNECTED"))
                .andExpect(jsonPath("$.newConnectionPaused").value(true))
                .andExpect(jsonPath("$.message").value(PortalService.NEW_CONNECTION_PAUSED_DISCONNECTED_MESSAGE));

        mvc.perform(post("/api/portal/connect").header("Authorization", token(student))
                        .contentType(MediaType.APPLICATION_JSON).content(body("20211234", "pw-1234")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(PortalService.NEW_CONNECTION_PAUSED_MESSAGE));

        verify(portal, never()).login(anyString(), anyString());
        assertThat(connectionCount(student)).isZero();
    }

    @Test
    void 이미_연동한_계정의_재연동_요청도_막는다() throws Exception {
        seedConnection(student, "20211234", "pw-1234");

        mvc.perform(post("/api/portal/connect").header("Authorization", token(student))
                        .contentType(MediaType.APPLICATION_JSON).content(body("20211234", "new-pw")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(PortalService.NEW_CONNECTION_PAUSED_MESSAGE));

        verify(portal, never()).login(anyString(), anyString());
        assertThat(connectionCount(student)).isEqualTo(1);
        mvc.perform(get("/api/portal/status").header("Authorization", token(student)))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.newConnectionPaused").value(true));
    }

    @Test
    void 연동하지_않은_포털_아이디의_트리니티_로그인은_막고_계정을_만들지_않는다() throws Exception {
        String portalId = "n" + tag;
        long before = users.count();

        mvc.perform(post("/api/auth/portal").contentType(MediaType.APPLICATION_JSON)
                        .content(body(portalId, "pw-1234")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(PortalService.NEW_CONNECTION_PAUSED_MESSAGE));

        verify(portal, never()).login(anyString(), anyString());
        assertThat(users.count()).isEqualTo(before);
    }

    @Test
    void 기존_연동은_트리니티_로그인과_조회_해제가_그대로_동작한다() throws Exception {
        String portalId = "e" + tag;
        seedConnection(student, portalId, "pw-1234");

        // 이미 연동한 계정은 트리니티 로그인이 계속 된다
        mvc.perform(post("/api/auth/portal").contentType(MediaType.APPLICATION_JSON).content(body(portalId, "pw-1234")))
                .andExpect(status().isOk())
                .andExpect(cookie().exists("moagwa_session"))
                .andExpect(jsonPath("$.verified").value(true));

        // 연동 상태·성적 조회 유지
        mvc.perform(get("/api/portal/status").header("Authorization", token(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.portalId").value(portalId.substring(0, 4) + "**" + portalId.substring(portalId.length() - 2)))
                .andExpect(jsonPath("$.newConnectionPaused").value(true));
        mvc.perform(get("/api/portal/grades").header("Authorization", token(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1));

        // 연동 해제는 중단 중에도 반드시 동작하고 저장값을 지운다
        mvc.perform(delete("/api/portal/disconnect").header("Authorization", token(student)))
                .andExpect(status().isNoContent());
        assertThat(connectionCount(student)).isZero();
        mvc.perform(get("/api/portal/status").header("Authorization", token(student)))
                .andExpect(jsonPath("$.status").value("DISCONNECTED"))
                .andExpect(jsonPath("$.newConnectionPaused").value(true));
    }

    private Map<String, Object> connectionRow(User user) {
        return jdbc.queryForMap("SELECT * FROM portal_connections WHERE user_id = ?", user.getId());
    }

    @Test
    void 로그인이_거부되고_30일이_지나면_계정_정보와_성적을_지우고_다시_로그인하면_복구된다() throws Exception {
        String portalId = "x" + tag;
        seedConnection(student, portalId, "old-pw");
        store.updateGrades(student.getId(), encryptor.encrypt("fingerprint"), encryptor.encrypt("[]"), Instant.now());
        store.markAuthFailed(student.getId(), Instant.now().minus(Duration.ofDays(31)));

        scheduler.tick();

        assertThat(connectionRow(student)).containsEntry("encrypted_portal_id", "")
                .containsEntry("encrypted_portal_pw", "").containsEntry("last_grade_hash", null)
                .containsEntry("last_grades_json", null).containsEntry("status", "AUTH_FAILED");
        mvc.perform(get("/api/portal/status").header("Authorization", token(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTH_FAILED"))
                .andExpect(jsonPath("$.portalId").doesNotExist());
        mvc.perform(get("/api/portal/grades").header("Authorization", token(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));

        // 신규 연동 중단 중에도 자기 계정으로 로그인해 복구 가능
        mvc.perform(post("/api/auth/portal").contentType(MediaType.APPLICATION_JSON).content(body(portalId, "new-pw")))
                .andExpect(status().isOk());
        assertThat(connectionRow(student)).containsEntry("status", "ACTIVE");
        assertThat(encryptor.decrypt((String) connectionRow(student).get("encrypted_portal_pw"))).isEqualTo("new-pw");
    }

    @Test
    void 로그인이_거부되면_비밀번호만_즉시_지우고_다시_로그인하면_새_비밀번호로_복구된다() throws Exception {
        String portalId = "i" + tag;
        seedConnection(student, portalId, "old-pw");
        String grades = encryptor.encrypt("[]");
        store.updateGrades(student.getId(), encryptor.encrypt("fingerprint"), grades, Instant.now());

        store.markAuthFailed(student.getId(), Instant.now());

        assertThat(connectionRow(student)).containsEntry("encrypted_portal_pw", "")
                .containsEntry("last_grades_json", grades).containsEntry("status", "AUTH_FAILED");
        // 보관 기간이 남은 연동은 아이디가 남아 있어 삭제 안내가 아닌 재연동 안내
        mvc.perform(get("/api/portal/status").header("Authorization", token(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTH_FAILED"))
                .andExpect(jsonPath("$.portalId").value(PortalService.mask(portalId)));

        mvc.perform(post("/api/auth/portal").contentType(MediaType.APPLICATION_JSON).content(body(portalId, "new-pw")))
                .andExpect(status().isOk());
        assertThat(connectionRow(student)).containsEntry("status", "ACTIVE");
        assertThat(encryptor.decrypt((String) connectionRow(student).get("encrypted_portal_pw"))).isEqualTo("new-pw");
    }

    @Test
    void 복호화에_실패한_연동은_비밀번호_암호문을_남긴다() {
        seedConnection(student, "k" + tag, "pw-1234");

        store.markDecryptFailed(student.getId(), Instant.now());

        assertThat(connectionRow(student)).containsEntry("status", "AUTH_FAILED");
        assertThat(encryptor.decrypt((String) connectionRow(student).get("encrypted_portal_pw"))).isEqualTo("pw-1234");
    }

    @Test
    void 보관_기간이_남았거나_정상인_연동은_지우지_않는다() {
        User active = users.save(new User("DEV", "a-" + tag, "정상" + tag));
        seedConnection(student, "r" + tag, "pw-1234");
        store.markAuthFailed(student.getId(), Instant.now().minus(Duration.ofDays(29)));
        seedConnection(active, "a" + tag, "pw-1234");
        jdbc.update("UPDATE portal_connections SET updated_at = now() - interval '60 days' WHERE user_id = ?",
                active.getId());

        store.eraseAuthFailed(Instant.now().minus(Duration.ofDays(30)));

        assertThat(encryptor.decrypt((String) connectionRow(student).get("encrypted_portal_id"))).isEqualTo("r" + tag);
        assertThat(encryptor.decrypt((String) connectionRow(active).get("encrypted_portal_pw"))).isEqualTo("pw-1234");
    }

    @Test
    void 해제한_뒤에는_같은_포털_아이디로_다시_로그인할_수_없다() throws Exception {
        String portalId = "d" + tag;
        seedConnection(student, portalId, "pw-1234");
        store.delete(student.getId());

        mvc.perform(post("/api/auth/portal").contentType(MediaType.APPLICATION_JSON).content(body(portalId, "pw-1234")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(PortalService.NEW_CONNECTION_PAUSED_MESSAGE));
        verify(portal, never()).login(anyString(), anyString());
    }
}

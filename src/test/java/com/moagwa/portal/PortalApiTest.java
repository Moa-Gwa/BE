package com.moagwa.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import tools.jackson.databind.ObjectMapper;
import com.moagwa.auth.JwtService;
import com.moagwa.user.User;
import com.moagwa.user.UserRepository;
import java.util.List;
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

/** 포털 연동 API. 포털 로그인은 가짜로 바꿔 실제 학교 계정 없이 검증한다(실제 로그인은 CatholicPortalClientTest) */
@SpringBootTest(properties = {
        "moagwa.portal.encryption-key=bW9hZ3dhLWxvY2FsLWRldi1vbmx5LXBvcnRhbC1rZXk=",
        "moagwa.portal.grades-url=https://uportal.catholic.ac.kr/portal/grade",
        // 이 테스트는 연동 중단 이전 동작(연동·조회·해제 본체)을 검증. 중단 모드는 PortalNewConnectionPausedTest
        "moagwa.portal.new-connection-enabled=true",
        // 테스트 중에 스케줄러가 끼어들지 않게 확인 주기를 멀리 둔다
        "moagwa.portal.check-interval=PT24H",
        "moagwa.portal.initial-delay=PT24H"})
@AutoConfigureMockMvc
class PortalApiTest {

    private static final String GRADES_HTML = """
            <table><tr><th>교과목번호</th><th>과목명</th><th>이수구분</th><th>학점</th><th>성적</th><th>점수</th>
                      <th>평가여부</th><th>담당교수</th></tr>
            <tr><td>GRC2101</td><td>자료구조</td><td>전공필수</td><td>3</td><td>A+</td><td>95</td>
                <td>평가완료</td><td>김교수</td></tr>
            <tr><td>GRC2102</td><td>운영체제</td><td>전공필수</td><td>3</td><td>비공개</td><td>비공개</td>
                <td>미평가</td><td>이교수</td></tr></table>
            """;

    @MockitoBean CatholicPortalClient portal;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JwtService jwt;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;

    private User student;
    private User other;
    private String tag;

    @BeforeEach
    void setUp() {
        tag = UUID.randomUUID().toString().substring(0, 8);
        student = users.save(new User("DEV", "p-" + tag, "학생" + tag));
        other = users.save(new User("DEV", "o-" + tag, "다른학생" + tag));
        when(portal.login(anyString(), anyString())).thenReturn(new PortalSession(new PortalCookieJar()));
        when(portal.get(anyString(), any(PortalSession.class)))
                .thenAnswer(invocation -> new PortalHttpClient.Page(200, invocation.getArgument(0), GRADES_HTML));
    }

    private String token(User user) {
        return "Bearer " + jwt.issueStudent(user.getId());
    }

    private Map<String, Object> connectionRow(User user) {
        return jdbc.queryForMap("SELECT * FROM portal_connections WHERE user_id = ?", user.getId());
    }

    private long connectionCount(User user) {
        return jdbc.queryForObject("SELECT count(*) FROM portal_connections WHERE user_id = ?", Long.class,
                user.getId());
    }

    private String connectBody(String id, String password) throws Exception {
        return json.writeValueAsString(Map.of("portalId", id, "portalPassword", password));
    }

    @Test
    void 연동하면_아이디와_비밀번호를_암호화해_저장하고_첫_성적을_남긴다() throws Exception {
        mvc.perform(post("/api/portal/connect").header("Authorization", token(student))
                        .contentType(MediaType.APPLICATION_JSON).content(connectBody("20211234", "pw-1234")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.portalId").value("2021**34"))
                .andExpect(jsonPath("$.gradeCount").value(2));

        Map<String, Object> row = connectionRow(student);
        // DB 평문 미저장 확인
        assertThat((String) row.get("encrypted_portal_id")).startsWith("v1:").doesNotContain("20211234");
        assertThat((String) row.get("encrypted_portal_pw")).startsWith("v1:").doesNotContain("pw-1234");
        assertThat(row.get("status")).isEqualTo("ACTIVE");
        // 성적과 지문은 암호화 저장(DB 조회만으로 성적을 볼 수 없음)
        assertThat((String) row.get("last_grade_hash")).startsWith("v1:");
        assertThat((String) row.get("last_grades_json")).startsWith("v1:").doesNotContain("자료구조");
        // 응답에도 비밀번호가 돌아가지 않는다
        assertThat(json.writeValueAsString(row)).doesNotContain("pw-1234");
    }

    @Test
    void 마지막으로_확인한_성적을_조회한다() throws Exception {
        mvc.perform(post("/api/portal/connect").header("Authorization", token(student))
                .contentType(MediaType.APPLICATION_JSON).content(connectBody("20211234", "pw-1234")));

        mvc.perform(get("/api/portal/grades").header("Authorization", token(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].courseName").value("자료구조"))
                .andExpect(jsonPath("$.items[0].grade").value("A+"))
                .andExpect(jsonPath("$.items[0].published").value(true))
                .andExpect(jsonPath("$.items[1].published").value(false))
                .andExpect(jsonPath("$.items[1].evaluation").value("미평가"))
                .andExpect(jsonPath("$.checkedAt").exists());
    }

    @Test
    void 로그인이_거부되면_저장하지_않고_다시_확인하라고_알린다() throws Exception {
        when(portal.login(anyString(), anyString())).thenThrow(
                new PortalAuthException(PortalAuthException.Reason.INVALID_CREDENTIALS, "비밀번호 불일치"));

        mvc.perform(post("/api/portal/connect").header("Authorization", token(student))
                        .contentType(MediaType.APPLICATION_JSON).content(connectBody("20211234", "wrong")))
                .andExpect(status().isUnauthorized());

        // 틀린 비밀번호를 저장해 두면 주기 확인이 계속 실패해 학교 계정이 잠긴다
        assertThat(connectionCount(student)).isZero();
    }

    @Test
    void 다시_연동하다_실패하면_기존_연동의_자동확인을_멈춘다() throws Exception {
        mvc.perform(post("/api/portal/connect").header("Authorization", token(student))
                .contentType(MediaType.APPLICATION_JSON).content(connectBody("20211234", "pw-1234")));
        when(portal.login(anyString(), anyString())).thenThrow(
                new PortalAuthException(PortalAuthException.Reason.INVALID_CREDENTIALS, "비밀번호 불일치"));

        mvc.perform(post("/api/portal/connect").header("Authorization", token(student))
                        .contentType(MediaType.APPLICATION_JSON).content(connectBody("20211234", "changed")))
                .andExpect(status().isUnauthorized());

        assertThat(connectionRow(student)).containsEntry("status", "AUTH_FAILED")
                .containsEntry("encrypted_portal_pw", "");
        mvc.perform(get("/api/portal/status").header("Authorization", token(student)))
                .andExpect(jsonPath("$.status").value("AUTH_FAILED"));
    }

    @Test
    void 연동에서도_로그인_실패가_쌓이면_학교_계정이_잠기기_전에_막는다() throws Exception {
        when(portal.login(anyString(), anyString())).thenThrow(
                new PortalAuthException(PortalAuthException.Reason.INVALID_CREDENTIALS, "비밀번호 불일치"));
        String victim = "v" + tag;

        for (int i = 0; i < 3; i++) {
            mvc.perform(post("/api/portal/connect").header("Authorization", token(student))
                            .contentType(MediaType.APPLICATION_JSON).content(connectBody(victim, "wrong" + i)))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/portal/connect").header("Authorization", token(student))
                        .contentType(MediaType.APPLICATION_JSON).content(connectBody(victim, "wrong3")))
                .andExpect(status().isTooManyRequests());

        verify(portal, times(3)).login(anyString(), anyString());
    }

    @Test
    void 포털이_응답하지_않으면_저장하지_않고_잠시_후_다시_시도하게_한다() throws Exception {
        when(portal.login(anyString(), anyString())).thenThrow(new PortalUnreachableException("연결 실패"));

        mvc.perform(post("/api/portal/connect").header("Authorization", token(student))
                        .contentType(MediaType.APPLICATION_JSON).content(connectBody("20211234", "pw-1234")))
                .andExpect(status().isBadGateway());

        assertThat(connectionCount(student)).isZero();
    }

    @Test
    void 연동을_해제하면_암호화한_계정과_성적을_즉시_지운다() throws Exception {
        mvc.perform(post("/api/portal/connect").header("Authorization", token(student))
                .contentType(MediaType.APPLICATION_JSON).content(connectBody("20211234", "pw-1234")));

        mvc.perform(delete("/api/portal/disconnect").header("Authorization", token(student)))
                .andExpect(status().isNoContent());

        assertThat(connectionCount(student)).isZero();
        // 저장한 성적도 함께 사라지므로 조회할 것이 없다
        mvc.perform(get("/api/portal/grades").header("Authorization", token(student)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/portal/status").header("Authorization", token(student)))
                .andExpect(jsonPath("$.status").value("DISCONNECTED"))
                .andExpect(jsonPath("$.portalId").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    void 토큰이_없으면_401이다() throws Exception {
        mvc.perform(get("/api/portal/status")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/portal/connect").contentType(MediaType.APPLICATION_JSON)
                .content(connectBody("20211234", "pw-1234"))).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/portal/disconnect")).andExpect(status().isUnauthorized());
    }

    @Test
    void 관리자는_포털_연동을_할_수_없다() throws Exception {
        String admin = "Bearer " + jwt.issueAdmin(1L, 1L);

        mvc.perform(get("/api/portal/status").header("Authorization", admin))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/portal/disconnect").header("Authorization", admin))
                .andExpect(status().isForbidden());
    }

    @Test
    void 비밀번호가_너무_짧으면_400이다() throws Exception {
        mvc.perform(post("/api/portal/connect").header("Authorization", token(student))
                        .contentType(MediaType.APPLICATION_JSON).content(connectBody("20211234", "12")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.portalPassword").exists());

        verify(portal, org.mockito.Mockito.never()).login(anyString(), anyString());
        assertThat(connectionCount(student)).isZero();
    }

    @Test
    void 성적을_확인하지_않은_계정은_성적_조회가_404다() throws Exception {
        mvc.perform(get("/api/portal/grades").header("Authorization", token(other)))
                .andExpect(status().isNotFound());
    }

    @Test
    void 다른_학생의_연동은_보이지_않는다() throws Exception {
        mvc.perform(post("/api/portal/connect").header("Authorization", token(student))
                .contentType(MediaType.APPLICATION_JSON).content(connectBody("20211234", "pw-1234")));

        mvc.perform(get("/api/portal/status").header("Authorization", token(other)))
                .andExpect(jsonPath("$.status").value("DISCONNECTED"));
        mvc.perform(delete("/api/portal/disconnect").header("Authorization", token(other)))
                .andExpect(status().isNoContent());
        // 다른 학생이 해제해도 내 연동은 남는다
        assertThat(connectionCount(student)).isEqualTo(1);
    }

    @Test
    void 포털_아이디가_비어_있으면_저장하지_않는다() throws Exception {
        mvc.perform(post("/api/portal/connect").header("Authorization", token(student))
                        .contentType(MediaType.APPLICATION_JSON).content(connectBody("", "pw-1234")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.portalId").exists());

        verify(portal, org.mockito.Mockito.never()).login(anyString(), anyString());
        assertThat(connectionCount(student)).isZero();
    }

    @Test
    void 로그인하지_않은_요청은_거부된다() throws Exception {
        mvc.perform(get("/api/portal/status")).andExpect(status().is4xxClientError());
        mvc.perform(post("/api/portal/connect").contentType(MediaType.APPLICATION_JSON)
                .content(connectBody("20211234", "pw-1234"))).andExpect(status().is4xxClientError());
    }

    @Test
    void 주기_확인은_바뀐_성적을_저장한다() throws Exception {
        mvc.perform(post("/api/portal/connect").header("Authorization", token(student))
                .contentType(MediaType.APPLICATION_JSON).content(connectBody("20211234", "pw-1234")));
        when(portal.get(anyString(), any(PortalSession.class))).thenAnswer(invocation ->
                new PortalHttpClient.Page(200, invocation.getArgument(0),
                        GRADES_HTML.replace("<td>비공개</td><td>비공개</td>", "<td>B+</td><td>85</td>")));

        PortalGradeSync sync = new PortalGradeSync(
                applicationContext.getBean(PortalConnectionStore.class),
                applicationContext.getBean(SecretEncryptor.class), portal,
                applicationContext.getBean(PortalGradeFetcher.class),
                applicationContext.getBean(GradeChangeDetector.class),
                applicationContext.getBean(PortalGradesCodec.class),
                applicationContext.getBean(GradeAlertNotifier.class),
                applicationContext.getBean(java.time.Clock.class), 100, 3);
        PortalConnectionStore.PortalConnection connection = applicationContext
                .getBean(PortalConnectionStore.class).find(student.getId()).orElseThrow();

        assertThat(sync.check(connection)).isEqualTo(PortalGradeSync.Outcome.CHANGED);
        mvc.perform(get("/api/portal/grades").header("Authorization", token(student)))
                .andExpect(jsonPath("$.items[1].grade").value("B+"))
                .andExpect(jsonPath("$.items[1].published").value(true));
    }

    @Autowired org.springframework.context.ApplicationContext applicationContext;

    /** 저장된 지문과 달라지면 모든 연동 학생에게 성적 변경으로 잘못 판정됨. JSON 라이브러리를 바꿀 때 회귀 확인용 */
    @Test
    void 운영_설정의_성적_지문은_이미_저장된_형식과_같다(@Autowired Sha256GradeChangeDetector detector) {
        PortalGrades grades = new PortalGrades(List.of(new PortalGrades.Grade("2026-2학기", "GRC2101", "자료구조",
                null, "전공필수", "3", "A+", "95", "평가완료", "김교수", "", "")));

        assertThat(detector.fingerprint(grades))
                .isEqualTo("e2b361dc5ec6c3a01e23485bc5586af0be06fd04e75f860d54a052d22919bec1");
    }
}

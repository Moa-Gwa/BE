package com.moagwa.portal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moagwa.common.exception.ApiException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * 포털 API의 경로·검증·응답 모양 검증. DB 없이 컨트롤러만 기동
 * (권한·저장은 PortalApiTest, 판정 규칙은 Sha256GradeChangeDetectorTest·PortalGradeSyncTest).
 */
@WebMvcTest(PortalController.class)
class PortalApiContractTest {

    @MockitoBean PortalService service;

    @Autowired MockMvc mvc;

    /** 토큰에서 읽은 학생(7번)으로 요청을 보낸다. 컨트롤러는 아이디를 항상 토큰에서 가져온다 */
    private RequestPostProcessor student() {
        Jwt jwt = Jwt.withTokenValue("test-token").header("alg", "HS256").subject("7")
                .claim("role", "STUDENT").claim("consented", true).build();
        return authentication(new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_STUDENT"))));
    }

    @Test
    void 연동_상태를_돌려준다() throws Exception {
        when(service.status(7L)).thenReturn(new PortalDto.Status("ACTIVE", "2021**34",
                Instant.parse("2026-12-14T03:00:00Z"), Instant.parse("2026-12-01T00:00:00Z"), 2, true,
                true, "성적이 바뀌면 알려 드려요."));

        mvc.perform(get("/api/portal/status").with(student())).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.portalId").value("2021**34"))
                .andExpect(jsonPath("$.gradeCount").value(2))
                .andExpect(jsonPath("$.gradesEnabled").value(true))
                .andExpect(jsonPath("$.newConnectionPaused").value(true));
    }

    @Test
    void 연동_요청은_아이디와_비밀번호를_확인한다() throws Exception {
        mvc.perform(post("/api/portal/connect").with(student()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"portalId\":\"\",\"portalPassword\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.portalId").exists())
                .andExpect(jsonPath("$.errors.portalPassword").exists());
    }

    @Test
    void 연동_성공_응답에는_비밀번호가_없다() throws Exception {
        when(service.connect(eq(7L), any())).thenReturn(new PortalDto.Status("ACTIVE", "2021**34",
                null, Instant.parse("2026-12-14T03:00:00Z"), 0, false, false, null));

        mvc.perform(post("/api/portal/connect").with(student()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"portalId\":\"20211234\",\"portalPassword\":\"pw-1234\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.portalPassword").doesNotExist());
    }

    @Test
    void 해제하면_내용_없이_204를_돌려준다() throws Exception {
        mvc.perform(delete("/api/portal/disconnect").with(student()).with(csrf()))
                .andExpect(status().isNoContent());

        verify(service).disconnect(7L);
    }

    @Test
    void 성적_목록과_확인시각을_돌려준다() throws Exception {
        when(service.grades(7L)).thenReturn(new PortalDto.Grades(
                List.of(new PortalDto.GradeItem("2026-2학기", "GRC2101", "자료구조", "01", "전공필수", "3",
                        "A+", "95", "평가완료", "김교수", true)),
                Instant.parse("2026-12-14T03:00:00Z")));

        mvc.perform(get("/api/portal/grades").with(student())).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].courseName").value("자료구조"))
                .andExpect(jsonPath("$.items[0].grade").value("A+"))
                .andExpect(jsonPath("$.checkedAt").exists());
    }

    @Test
    void 연동하지_않았으면_성적_조회가_404다() throws Exception {
        when(service.grades(7L)).thenThrow(ApiException.notFound("포털 계정을 먼저 연동해 주세요."));

        mvc.perform(get("/api/portal/grades").with(student())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("포털 계정을 먼저 연동해 주세요."));
    }

    @Test
    void 기능이_꺼진_서버는_연동_요청에_503으로_답한다() throws Exception {
        when(service.connect(eq(7L), any()))
                .thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "포털 연동 기능이 아직 켜지지 않았어요."));

        mvc.perform(post("/api/portal/connect").with(student()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"portalId\":\"20211234\",\"portalPassword\":\"pw-1234\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("포털 연동 기능이 아직 켜지지 않았어요."));
    }

    @Test
    void 신규_연동이_중단된_서버는_연동_요청에_503과_안내로_답한다() throws Exception {
        when(service.connect(eq(7L), any())).thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                PortalService.NEW_CONNECTION_PAUSED_MESSAGE));

        mvc.perform(post("/api/portal/connect").with(student()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"portalId\":\"20211234\",\"portalPassword\":\"pw-1234\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(PortalService.NEW_CONNECTION_PAUSED_MESSAGE));
    }

    @Test
    void 로그인하지_않은_요청은_거부된다() throws Exception {
        mvc.perform(get("/api/portal/status")).andExpect(status().is4xxClientError());
    }
}

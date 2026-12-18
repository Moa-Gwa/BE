package com.moagwa.portal;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moagwa.auth.JwtService;
import com.moagwa.user.User;
import com.moagwa.user.UserRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** 암호화 키가 설정되지 않은 서버(기본값). 기능을 절반만 켜 두지 않고 안내만 하고 꺼 둔다 */
@SpringBootTest
@AutoConfigureMockMvc
class PortalDisabledTest {

    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @Autowired UserRepository users;

    private String token() {
        User user = users.save(new User("DEV", "d-" + UUID.randomUUID().toString().substring(0, 8), "학생"));
        return "Bearer " + jwt.issueStudent(user.getId());
    }

    @Test
    void 키가_없으면_연동_상태가_DISABLED이고_연동을_받지_않는다() throws Exception {
        mvc.perform(get("/api/portal/status").header("Authorization", token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"))
                .andExpect(jsonPath("$.message").isNotEmpty());

        mvc.perform(post("/api/portal/connect").header("Authorization", token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"portalId\":\"20211234\",\"portalPassword\":\"pw-1234\"}"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void 키가_없어도_해제_요청은_받는다() throws Exception {
        // 설정이 없다고 해제까지 막으면, 키를 바꾼 서버에서 남은 값을 지울 수 없다
        mvc.perform(delete("/api/portal/disconnect").header("Authorization", token()))
                .andExpect(status().isNoContent());
    }

    @Test
    void 키가_없으면_성적_조회도_503이다() throws Exception {
        mvc.perform(get("/api/portal/grades").header("Authorization", token()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").exists());
    }
}

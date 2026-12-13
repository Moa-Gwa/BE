package com.moagwa.portal;

import com.moagwa.auth.CurrentUser;
import com.moagwa.portal.PortalDto.ConnectRequest;
import com.moagwa.portal.PortalDto.Grades;
import com.moagwa.portal.PortalDto.Status;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 가톨릭대 포털 계정 연동과 성적 알림. 사용자 id는 항상 토큰에서 가져온다 */
@Tag(name = "포털 연동", description = "학생 로그인 필요")
@RestController
@RequestMapping("/api/portal")
@RequiredArgsConstructor
class PortalController {

    private final PortalService service;

    /** 아이디·비밀번호를 포털 로그인으로 확인한 뒤 암호화해 저장한다(응답에 비밀번호는 담지 않음) */
    @PostMapping("/connect")
    Status connect(@Valid @RequestBody ConnectRequest request, Authentication auth) {
        return service.connect(me(auth), request);
    }

    /** 연동 해제. 암호화해 저장한 아이디·비밀번호와 성적을 즉시 지운다 */
    @DeleteMapping("/disconnect")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void disconnect(Authentication auth) {
        service.disconnect(me(auth));
    }

    @GetMapping("/status")
    Status status(Authentication auth) {
        return service.status(me(auth));
    }

    /** 마지막으로 확인해 둔 성적. 주기 확인 때마다 갱신된다 */
    @GetMapping("/grades")
    Grades grades(Authentication auth) {
        return service.grades(me(auth));
    }

    private static long me(Authentication auth) {
        return CurrentUser.from(auth).id();
    }
}

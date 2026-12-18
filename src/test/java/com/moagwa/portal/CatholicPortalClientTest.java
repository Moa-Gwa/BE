package com.moagwa.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 포털 로그인 요청 흐름을 로컬 HTTP 서버로 재현해 검증한다. 실제 학교 서버에 로그인을 시도하지 않는다.
 * 응답 모양은 통합인증 로그인 화면(login_form.jsp)의 폼과 실패 시 되돌아오는 화면을 그대로 줄인 것이다.
 */
class CatholicPortalClientTest {

    /** 로그인 화면: 같은 이름의 form이 둘 있고 hidden 값과 비밀번호 칸이 있다(실제 화면과 같은 모양) */
    private static final String LOGIN_FORM = """
            <!DOCTYPE html>
            <html lang="ko"><head><title>가톨릭 대학교 통합인증</title></head>
            <body>
            <form name="IdentityProviderForm" action="/sso/processAuthnResponse.do" method="post" autocomplete="off">
            <form name="IdentityProviderForm" id='IdentityProviderForm' action="/sso/processAuthnResponse.do"
                  method="post" autocomplete="off">
              <input type="text" id="userId" name="userId" placeholder="사용자 ID를 입력해주세요">
              <input type="password" id="password" name="password" onKeydown="enterkey()">
              <input type="hidden" name="samlRequest" value="">
              <input type="hidden" name="relayState" value="https://uportal.catholic.ac.kr">
              <input type="hidden" name="token" value="tok-1">
              <input type="hidden" name="returnPage" value="https://uportal.catholic.ac.kr/portal/login/login.ajax">
              <input type="hidden" id="mobileAgentType" name="mobileAgentType" value="">
              <input type="hidden" id="userAgent" name="userAgent" value="">
              <input type="hidden" id="userAgentIp" name="userAgentIp" value="">
            </form>
            </body></html>
            """;

    private HttpServer server;
    private String baseUrl;
    private final Map<String, String> receivedForm = new LinkedHashMap<>();
    private final Map<String, String> cookieHeaders = new LinkedHashMap<>();
    private final Map<String, String> samlForm = new LinkedHashMap<>();
    private volatile String mode = "success";
    private volatile String loginPage = LOGIN_FORM;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sso/jsp/sso/ip/login_form.jsp", exchange -> {
            cookieHeaders.put("loginForm", cookieHeader(exchange));
            respond(exchange, 200, loginPage,
                    Map.of("Set-Cookie", "SESSION_SSO=abc123; Domain=127.0.0.1; Path=/sso; HttpOnly"));
        });
        server.createContext("/sso/processAuthnResponse.do", exchange -> {
            cookieHeaders.put("loginPost", cookieHeader(exchange));
            parseForm(exchange.getRequestBody().readAllBytes(), receivedForm);
            switch (mode) {
                case "failure" -> respond(exchange, 200, LOGIN_FORM, Map.of());
                // SSO 방식: 맞는 비밀번호면 SAMLResponse 자동 제출 폼을 주고, 그 폼을 제출해야 포털 세션이 생김
                case "saml" -> respond(exchange, 200, """
                        <html><body onload="document.forms[0].submit()">
                        <form method="post" action="/portal/login/login">
                          <input type="hidden" name="SAMLResponse" value="resp-1">
                          <input type="hidden" name="RelayState" value="https://uportal.catholic.ac.kr">
                        </form></body></html>""", Map.of());
                // 실제 포털: 틀린 비밀번호에 로그인 화면이 아닌 오류 화면(404)을 주고 세션은 만들지 않음
                case "errorPage" -> respond(exchange, 404, "<html><head><title> TRINITY </title></head></html>", Map.of());
                case "locked" -> respond(exchange, 302, "",
                        Map.of("Location", "/sso/jsp/sso/ip/login_form.jsp?loginFailCntOver=5"));
                default -> respond(exchange, 302, "",
                        Map.of("Location", "/portal/main.jsp",
                                "Set-Cookie", "JSESSIONID=main-session; Path=/; HttpOnly"));
            }
        });
        server.createContext("/portal/main.jsp", exchange -> {
            cookieHeaders.put("main", cookieHeader(exchange));
            respond(exchange, 200, "<html><body><h1>트리니티</h1><p>학사정보</p></body></html>", Map.of());
        });
        server.createContext("/portal/login/login", exchange -> {
            // 실제 포털: Referer 없는 SAML 제출에 500
            if (exchange.getRequestHeaders().getFirst("Referer") == null) {
                respond(exchange, 500, "<html><title>500 Internal Server Error</title></html>", Map.of());
                return;
            }
            parseForm(exchange.getRequestBody().readAllBytes(), samlForm);
            respond(exchange, 302, "", Map.of("Location", "/portal/main.jsp",
                    "Set-Cookie", "JSESSIONID=main-session; Path=/; HttpOnly"));
        });
        // 트리니티 화면은 로그인 여부와 관계없이 CSRF 토큰을 meta로 줌
        server.createContext("/stw/scsr/ssco/sscoSemesterGradesInq.do", exchange -> respond(exchange, 200,
                "<html><head><meta id=\"_csrf\" name=\"_csrf\" content=\"csrf-1\"></head><body>성적</body></html>",
                Map.of()));
        // 로그인한 세션(JSESSIONID)이 CSRF 토큰을 붙여 POST할 때만 사용자 정보를 주고, 아니면 403
        server.createContext("/stw/main/menu/findComUser.json", exchange -> {
            if ("POST".equals(exchange.getRequestMethod())
                    && "csrf-1".equals(exchange.getRequestHeaders().getFirst("X-CSRF-TOKEN"))
                    && cookieHeader(exchange).contains("JSESSIONID=main-session")) {
                respond(exchange, 200, "{\"userId\":\"20211234\",\"userNm\":\"홍길동\"}", Map.of());
            } else {
                respond(exchange, 403, "<html><title>403 Forbidden</title></html>", Map.of());
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private CatholicPortalClient client() {
        PortalHttpClient http = new PortalHttpClient(Duration.ofSeconds(2), Duration.ofSeconds(2));
        return new CatholicPortalClient(http, baseUrl + "/sso/jsp/sso/ip/login_form.jsp",
                baseUrl + "/sso/processAuthnResponse.do", baseUrl + "/stw/main/menu/findComUser.json",
                baseUrl + "/stw/scsr/ssco/sscoSemesterGradesInq.do");
    }

    @Test
    void SSO_자동_제출_폼을_대신_제출해_로그인을_마친다() {
        mode = "saml";

        PortalSession session = client().login("20211234", "pw-1234");

        assertThat(session.cookies().isEmpty()).isFalse();
        // 화면의 SAML 값을 그대로 다음 주소로 보내야 포털 세션이 생긴다
        assertThat(samlForm).containsEntry("SAMLResponse", "resp-1")
                .containsEntry("RelayState", "https://uportal.catholic.ac.kr");
    }

    @Test
    void 화면의_CSRF_토큰을_읽는다() {
        assertThat(CatholicPortalClient.csrfToken("<meta name=\"_csrf\" content=\"t-1\">")).isEqualTo("t-1");
        assertThat(CatholicPortalClient.csrfToken("<html><body>로그인</body></html>")).isNull();
    }

    @Test
    void 진단_정보에는_값을_남기지_않는다() {
        String shape = CatholicPortalClient.shape(new PortalHttpClient.Page(200,
                "https://uportal.catholic.ac.kr/stw/x.json?token=secret",
                "{\"userId\":\"20211234\",\"userNm\":\"홍길동\"}"));

        assertThat(shape).contains("userId", "userNm", "/stw/x.json").doesNotContain("20211234", "홍길동", "secret");
    }

    @Test
    void 로그인하면_세션쿠키를_들고_화면을_읽는다() {
        PortalSession session = client().login("20211234", "pw-1234");

        assertThat(session.cookies().isEmpty()).isFalse();
        // 화면이 준 hidden 값을 그대로 되돌려 보내야 서버가 로그인 요청으로 받아 준다
        assertThat(receivedForm).containsEntry("userId", "20211234")
                .containsEntry("password", "pw-1234")
                .containsEntry("token", "tok-1")
                .containsEntry("relayState", "https://uportal.catholic.ac.kr");
        // SESSION_SSO는 Path=/sso라 다른 경로에는 붙지 않고, 로그인 뒤 받은 JSESSIONID는 붙는다
        assertThat(cookieHeaders.get("loginPost")).contains("SESSION_SSO=abc123");
        assertThat(cookieHeaders.get("main")).contains("JSESSIONID=main-session").doesNotContain("SESSION_SSO");
    }

    @Test
    void 비밀번호가_틀리면_인증실패로_구분한다() {
        mode = "failure";

        assertThatThrownBy(() -> client().login("20211234", "wrong"))
                .isInstanceOfSatisfying(PortalAuthException.class,
                        e -> assertThat(e.reason()).isEqualTo(PortalAuthException.Reason.INVALID_CREDENTIALS));
    }

    @Test
    void 틀린_비밀번호에_오류_화면이_와도_로그인으로_보지_않는다() {
        mode = "errorPage";

        assertThatThrownBy(() -> client().login("20211234", "wrong"))
                .isInstanceOfSatisfying(PortalAuthException.class,
                        e -> assertThat(e.reason()).isEqualTo(PortalAuthException.Reason.INVALID_CREDENTIALS));
    }

    @Test
    void 다른_사람의_사용자_정보가_오면_로그인으로_보지_않는다() {
        assertThatThrownBy(() -> client().login("20219999", "pw-1234"))
                .isInstanceOf(PortalAuthException.class);
    }

    @Test
    void 실패_횟수를_넘기면_잠김으로_구분해_더_시도하지_않게_한다() {
        mode = "locked";

        assertThatThrownBy(() -> client().login("20211234", "wrong"))
                .isInstanceOfSatisfying(PortalAuthException.class,
                        e -> assertThat(e.reason()).isEqualTo(PortalAuthException.Reason.LOCKED));
    }

    @Test
    void 로그인_화면이_아니면_아이디와_비밀번호를_보내지_않는다() {
        loginPage = "<html><body>시스템 점검 중입니다.</body></html>";

        assertThatThrownBy(() -> client().login("20211234", "pw-1234"))
                .isInstanceOf(PortalUnreachableException.class);
        // 점검 페이지에 비밀번호를 보내면 의미 없이 실패 횟수만 쌓인다
        assertThat(receivedForm).doesNotContainKey("password");
    }

    @Test
    void 로그인_뒤_성적화면이_로그인화면으로_돌아오면_세션만료로_본다() {
        PortalSession session = client().login("20211234", "pw-1234");

        // 세션이 붙지 않으면 성적 화면 요청이 로그인 화면으로 돌아온다
        assertThatThrownBy(() -> client().get(baseUrl + "/sso/jsp/sso/ip/login_form.jsp", session))
                .isInstanceOfSatisfying(PortalAuthException.class,
                        e -> assertThat(e.reason()).isEqualTo(PortalAuthException.Reason.UNEXPECTED_PAGE));
    }

    private static String cookieHeader(HttpExchange exchange) {
        String value = exchange.getRequestHeaders().getFirst("Cookie");
        return value == null ? "" : value;
    }

    private static void respond(HttpExchange exchange, int status, String body, Map<String, String> headers)
            throws IOException {
        headers.forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    private static void parseForm(byte[] body, Map<String, String> target) {
        String text = new String(body, StandardCharsets.UTF_8);
        for (String pair : text.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            target.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
    }

    @Test
    void 같은_호스트의_http_주소는_https로_바꿔_요청한다() {
        // 실제 포털: 로그인 중 http://uportal.catholic.ac.kr/portal/loginSuccess.do로 넘긴 뒤 다시 https로 돌려보냄
        assertThat(PortalHttpClient.upgradeToHttps(
                java.net.URI.create("http://uportal.catholic.ac.kr/portal/loginSuccess.do?a=1")))
                .hasToString("https://uportal.catholic.ac.kr/portal/loginSuccess.do?a=1");
    }

    @Test
    void Secure_쿠키는_http_요청에_붙이지_않는다() {
        PortalCookieJar jar = new PortalCookieJar();
        jar.store(java.net.URI.create("https://uportal.catholic.ac.kr/sso/login"),
                List.of("SESSION_SSO=s1; Domain=.catholic.ac.kr; Path=/; Secure"));

        assertThat(jar.header(java.net.URI.create("https://uportal.catholic.ac.kr/portal"))).contains("SESSION_SSO=s1");
        assertThat(jar.header(java.net.URI.create("http://uportal.catholic.ac.kr/portal"))).isNull();
    }

    @Test
    void 화면의_숨은_입력값을_폼에서_뽑는다() {
        Map<String, String> fields = CatholicPortalClient.hiddenFormFields(LOGIN_FORM);

        assertThat(fields).containsEntry("token", "tok-1").doesNotContainKeys("userId", "password");
        assertThat(fields).containsKey("returnPage");
        // 목록에 없는 값은 브라우저처럼 기본값을 채운다
        assertThat(CatholicPortalClient.hiddenFormFields(LOGIN_FORM)).containsEntry("relayState",
                "https://uportal.catholic.ac.kr");
    }

    @Test
    void 로그인_화면_여부를_판별한다() {
        assertThat(CatholicPortalClient.isLoginForm(LOGIN_FORM)).isTrue();
        assertThat(CatholicPortalClient.isLoginForm("<html><body>트리니티</body></html>")).isFalse();
        assertThat(List.of(CatholicPortalClient.isLoginForm(""))).containsExactly(false);
    }
}

package com.moagwa.portal;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.StringJoiner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 포털에 보내는 HTTP 요청. 브라우저처럼 쿠키를 들고 리다이렉트를 따라가야 SSO 로그인이 끝나고 성적 화면까지
 * 들어갈 수 있어서, java.net.http.HttpClient를 얇게 감싸 쿠키 저장소와 수동 리다이렉트를 붙였다.
 *
 * <p>요청 본문·비밀번호는 로그에 남기지 않는다.
 */
@Component
public class PortalHttpClient {

    /** 최종 응답. url은 리다이렉트를 모두 따라간 뒤의 주소(실패 판별에 씀) */
    public record Page(int status, String url, String body) {

        public boolean ok() {
            return status >= 200 && status < 400;
        }
    }

    private static final int MAX_REDIRECTS = 6;
    private static final String USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0 Safari/537.36";

    private final HttpClient http;
    private final Duration requestTimeout;

    PortalHttpClient(@Value("${moagwa.portal.connect-timeout:PT5S}") Duration connectTimeout,
                    @Value("${moagwa.portal.request-timeout:PT30S}") Duration requestTimeout) {
        this.http = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                // 쿠키를 주소마다 직접 모아야 해서 자동 리다이렉트를 끄고 아래에서 한 단계씩 따라간다
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.requestTimeout = requestTimeout;
    }

    public static String userAgent() {
        return USER_AGENT;
    }

    public Page get(String url, PortalCookieJar jar) {
        return follow(URI.create(url), "GET", null, jar, Map.of());
    }

    /** application/x-www-form-urlencoded POST. 로그인 폼 전송에 씀 */
    public Page postForm(String url, Map<String, String> fields, PortalCookieJar jar) {
        return follow(URI.create(url), "POST", formEncode(fields), jar, Map.of());
    }

    /** 화면 스크립트($.ajax)와 같은 JSON 요청. 트리니티(Spring Security)는 X-CSRF-TOKEN 없는 POST에 403 */
    public Page postAjax(String url, Map<String, String> fields, String csrfToken, PortalCookieJar jar) {
        return follow(URI.create(url), "POST", formEncode(fields), jar, Map.of(
                "Accept", "application/json, text/javascript, */*; q=0.01",
                "X-Requested-With", "XMLHttpRequest",
                "X-CSRF-TOKEN", csrfToken));
    }

    private static String formEncode(Map<String, String> fields) {
        StringJoiner body = new StringJoiner("&");
        fields.forEach((name, value) -> body.add(encode(name) + "=" + encode(value == null ? "" : value)));
        return body.toString();
    }

    private Page follow(URI start, String method, String formBody, PortalCookieJar jar, Map<String, String> headers) {
        URI uri = start;
        String currentMethod = method;
        String currentBody = formBody;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                    .timeout(requestTimeout)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept-Language", "ko-KR,ko;q=0.9")
                    .header("Accept", headers.getOrDefault("Accept",
                            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"));
            headers.forEach((name, value) -> {
                if (!"Accept".equals(name)) {
                    builder.header(name, value);
                }
            });
            if (jar.lastUrl() != null) {
                builder.header("Referer", jar.lastUrl());
            }
            String cookieHeader = jar.header(uri);
            if (cookieHeader != null) {
                builder.header("Cookie", cookieHeader);
            }
            if ("POST".equals(currentMethod)) {
                builder.header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                        .POST(HttpRequest.BodyPublishers.ofString(currentBody, StandardCharsets.UTF_8));
            } else {
                builder.GET();
            }

            HttpResponse<String> response;
            try {
                response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new PortalUnreachableException("포털 요청이 중단되었습니다.", e);
            } catch (IOException e) {
                throw new PortalUnreachableException("포털에 연결하지 못했습니다.", e);
            }
            jar.store(uri, response.headers().allValues("set-cookie"));

            int status = response.statusCode();
            String location = response.headers().firstValue("location").orElse(null);
            if (status >= 300 && status < 400 && location != null && !location.isBlank()) {
                // 302/303은 브라우저가 GET으로 바꿔 요청한다. 307/308은 원래 메서드를 유지
                if (status == 301 || status == 302 || status == 303) {
                    currentMethod = "GET";
                    currentBody = null;
                }
                URI next;
                try {
                    next = uri.resolve(location.trim());
                } catch (IllegalArgumentException e) {
                    throw new PortalUnreachableException("포털이 알 수 없는 주소로 넘겼습니다.", e);
                }
                if (!"https".equalsIgnoreCase(next.getScheme()) && !"http".equalsIgnoreCase(next.getScheme())) {
                    throw new PortalUnreachableException("포털이 http(s)가 아닌 주소로 넘겼습니다.");
                }
                // https에서 http로 내려가면 세션 쿠키와 307/308의 로그인 본문이 평문으로 나가므로 평문 요청 금지.
                // 포털은 로그인 중 같은 주소의 http로 넘긴 뒤 다시 https로 돌려보내므로, 같은 호스트면 바로 https로 요청
                if ("https".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(next.getScheme())) {
                    if (next.getHost() == null || !next.getHost().equalsIgnoreCase(uri.getHost())) {
                        throw new PortalUnreachableException("포털이 암호화되지 않은 다른 주소(http)로 넘겼습니다.");
                    }
                    next = upgradeToHttps(next);
                }
                uri = next;
                continue;
            }
            if (headers.isEmpty()) {
                // JSON 응답은 화면이 아니므로 Referer로 쓰지 않음
                jar.visited(uri.toString());
            }
            return new Page(status, uri.toString(), response.body() == null ? "" : response.body());
        }
        throw new PortalUnreachableException("포털 리다이렉트가 너무 많습니다.");
    }

    /** 같은 호스트의 http 주소를 https 기본 포트로 바꿈 */
    static URI upgradeToHttps(URI uri) {
        String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
        String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        return URI.create("https://" + uri.getHost() + path + query);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}

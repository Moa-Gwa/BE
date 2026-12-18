package com.moagwa.portal;

import java.net.URI;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 포털 로그인 한 번 동안 쓰는 메모리 쿠키 저장소. 로그인 응답이 주는 세션 쿠키를 브라우저처럼 다음 요청에 붙여야
 * 성적 화면까지 들어갈 수 있는데, java.net.http의 HttpClient에는 쿠키 관리가 없다. 따라서 Set-Cookie의
 * Domain·Path·만료를 그대로 따르는 최소한의 저장소를 둔다(예: SESSION_SSO는 Domain=.catholic.ac.kr, Path=/sso).
 *
 * <p>쿠키는 로그인을 시도할 때마다 새로 만들고, 요청이 끝나면 버린다. 서버 어디에도 저장하지 않는다.
 */
public final class PortalCookieJar {

    public record Cookie(String name, String value, String domain, boolean hostOnly, String path, boolean secure,
                         Instant expiresAt) {

        boolean expired(Instant now) {
            return expiresAt != null && !expiresAt.isAfter(now);
        }

        boolean matches(URI uri) {
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            boolean domainOk = hostOnly ? host.equals(domain) : host.equals(domain) || host.endsWith("." + domain);
            // Secure 쿠키는 https 요청에만 붙임
            if (!domainOk || secure && !"https".equalsIgnoreCase(uri.getScheme())) {
                return false;
            }
            String requestPath = uri.getPath() == null || uri.getPath().isEmpty() ? "/" : uri.getPath();
            return requestPath.startsWith(path)
                    && (path.endsWith("/") || requestPath.length() == path.length()
                    || requestPath.charAt(path.length()) == '/');
        }
    }

    private final Map<String, Cookie> cookies = new LinkedHashMap<>();
    /** 직전에 읽은 화면 주소. 포털이 Referer 없는 SSO 요청에 500을 주므로 브라우저처럼 다음 요청에 붙임 */
    private String lastUrl;

    String lastUrl() {
        return lastUrl;
    }

    void visited(String url) {
        lastUrl = url;
    }

    /** 응답의 Set-Cookie 헤더들을 저장한다. 만료(Max-Age=0 등)는 지운다 */
    public void store(URI requestUri, Collection<String> setCookieHeaders) {
        for (String header : setCookieHeaders) {
            Cookie cookie = parse(requestUri, header);
            if (cookie == null) {
                continue;
            }
            String key = cookie.name() + "|" + cookie.domain() + "|" + cookie.path();
            if (cookie.expired(Instant.now())) {
                cookies.remove(key);
            } else {
                cookies.put(key, cookie);
            }
        }
    }

    /** 요청에 붙일 Cookie 헤더 값. 붙일 쿠키가 없으면 null */
    public String header(URI uri) {
        List<String> pairs = new ArrayList<>();
        for (Cookie cookie : cookies.values()) {
            if (!cookie.expired(Instant.now()) && cookie.matches(uri)) {
                pairs.add(cookie.name() + "=" + cookie.value());
            }
        }
        return pairs.isEmpty() ? null : String.join("; ", pairs);
    }

    public List<Cookie> cookies() {
        return List.copyOf(cookies.values());
    }

    public boolean isEmpty() {
        return cookies.isEmpty();
    }

    private static Cookie parse(URI requestUri, String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        String[] parts = header.split(";");
        int eq = parts[0].indexOf('=');
        if (eq <= 0) {
            return null;
        }
        String name = parts[0].substring(0, eq).trim();
        String value = parts[0].substring(eq + 1).trim();
        if (name.isEmpty()) {
            return null;
        }
        String domain = null;
        String path = null;
        boolean secure = false;
        Instant expiresAt = null;
        for (int i = 1; i < parts.length; i++) {
            String attribute = parts[i].trim();
            int separator = attribute.indexOf('=');
            String attributeName = (separator < 0 ? attribute : attribute.substring(0, separator))
                    .trim().toLowerCase(Locale.ROOT);
            String attributeValue = separator < 0 ? "" : attribute.substring(separator + 1).trim();
            switch (attributeName) {
                case "domain" -> {
                    if (!attributeValue.isEmpty()) {
                        domain = attributeValue.startsWith(".")
                                ? attributeValue.substring(1).toLowerCase(Locale.ROOT)
                                : attributeValue.toLowerCase(Locale.ROOT);
                    }
                }
                case "path" -> {
                    if (attributeValue.startsWith("/")) {
                        path = attributeValue;
                    }
                }
                case "secure" -> secure = true;
                case "max-age" -> {
                    try {
                        long seconds = Long.parseLong(attributeValue);
                        expiresAt = Instant.now().plusSeconds(seconds);
                    } catch (NumberFormatException ignored) {
                        // 값이 이상하면 만료 정보 없이 저장
                    }
                }
                case "expires" -> {
                    Instant parsed = parseExpires(attributeValue);
                    if (parsed != null) {
                        expiresAt = parsed;
                    }
                }
                default -> {
                    // HttpOnly, SameSite 등은 서버로 보내는 값에 영향이 없어 무시
                }
            }
        }
        String host = requestUri.getHost() == null ? "" : requestUri.getHost().toLowerCase(Locale.ROOT);
        boolean hostOnly = domain == null;
        return new Cookie(name, value, hostOnly ? host : domain, hostOnly, path != null ? path : defaultPath(requestUri),
                secure, expiresAt);
    }

    /** RFC 6265: 요청 경로에서 마지막 '/' 앞까지. 없으면 "/" */
    private static String defaultPath(URI uri) {
        String path = uri.getPath() == null || uri.getPath().isEmpty() ? "/" : uri.getPath();
        int lastSlash = path.lastIndexOf('/');
        return lastSlash <= 0 ? "/" : path.substring(0, lastSlash);
    }

    private static Instant parseExpires(String value) {
        try {
            ZonedDateTime time = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME);
            return time.toInstant();
        } catch (DateTimeParseException ignored) {
            // 브라우저 호환 형식으로 한 번 더 시도(예: "Wed, 09 Jun 2021 10:18:14 GMT"는 위에서 처리됨)
            try {
                return ZonedDateTime.parse(value,
                        DateTimeFormatter.ofPattern("EEE, dd-MMM-yyyy HH:mm:ss z", Locale.US))
                        .withZoneSameInstant(ZoneOffset.UTC).toInstant();
            } catch (DateTimeParseException alsoIgnored) {
                return null;
            }
        }
    }
}

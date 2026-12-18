package com.moagwa.portal;

/**
 * 포털 로그인으로 얻은 세션. 쿠키는 메모리에만 있고 요청이 끝나면 버린다.
 * 성적 파서의 성적 화면 요청에 사용되는 세션.
 */
public record PortalSession(PortalCookieJar cookies) {
}

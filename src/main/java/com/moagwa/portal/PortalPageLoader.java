package com.moagwa.portal;

import java.util.Map;

/** 로그인한 세션으로 포털의 한 화면을 읽는다. 성적 파서가 이 인터페이스만 알면 되게 분리했다(테스트에서 가짜로 바꿔 끼움) */
public interface PortalPageLoader {

    PortalHttpClient.Page get(String url, PortalSession session);

    /** 화면 스크립트와 같은 JSON POST. csrfToken은 화면의 {@code <meta name="_csrf">} 값 */
    PortalHttpClient.Page postJson(String url, Map<String, String> fields, String csrfToken, PortalSession session);
}

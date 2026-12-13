package com.moagwa.portal;

/** 로그인한 세션으로 포털의 한 화면을 읽는다. 성적 파서가 이 인터페이스만 알면 되게 분리했다(테스트에서 가짜로 바꿔 끼움) */
public interface PortalPageLoader {

    PortalHttpClient.Page get(String url, PortalSession session);
}

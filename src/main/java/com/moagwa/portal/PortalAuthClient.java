package com.moagwa.portal;

/**
 * 포털 계정 로그인 검증. 서비스는 이 인터페이스에만 의존하고, 어떤 대학·SSO를 쓰는지는 구현체가 결정.
 * 다른 대학 포털을 추가할 때는 이 인터페이스의 구현체만 추가하고 서비스 코드는 그대로 둔다(OCP).
 */
public interface PortalAuthClient {

    /**
     * 아이디·비밀번호 로그인 검증과 세션 반환.
     *
     * @throws PortalAuthException        자격 증명 불일치 또는 실패 횟수 초과로 잠김
     * @throws PortalUnreachableException 포털 무응답·화면 구조 변경
     */
    PortalSession login(String portalId, String portalPassword);
}

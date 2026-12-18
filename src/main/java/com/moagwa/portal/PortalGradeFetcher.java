package com.moagwa.portal;

/**
 * 로그인한 세션에서 성적을 읽는 어댑터. 서비스는 이 인터페이스에만 의존하고, 학교별 화면 주소·응답 형식은
 * 구현체가 담당. 다른 대학·다른 조회 화면을 붙일 때 구현체 추가만으로 확장 가능(OCP).
 */
public interface PortalGradeFetcher {

    /** 대상 화면·응답이 설정되어 실제로 읽을 수 있는 상태인지. false면 로그인조차 하지 않음(계정 잠금 방지) */
    boolean configured();

    /** @throws PortalGradesUnavailableException 대상 화면·응답을 읽지 못함 */
    PortalGrades fetch(PortalSession session);
}

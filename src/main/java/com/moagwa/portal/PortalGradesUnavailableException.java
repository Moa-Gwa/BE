package com.moagwa.portal;

/** 성적 화면 주소나 표 구조가 아직 설정되지 않아 성적을 읽지 못함. 로그인은 성공했으므로 연동은 유지한다 */
public class PortalGradesUnavailableException extends RuntimeException {

    PortalGradesUnavailableException(String message) {
        super(message);
    }
}

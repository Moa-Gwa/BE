package com.moagwa.portal;

/** 포털 서버에 닿지 못함(장애·타임아웃·응답 형식 변경). 저장된 연동은 그대로 두고 다음 주기에 다시 시도한다 */
public class PortalUnreachableException extends RuntimeException {

    PortalUnreachableException(String message, Throwable cause) {
        super(message, cause);
    }

    PortalUnreachableException(String message) {
        super(message);
    }
}

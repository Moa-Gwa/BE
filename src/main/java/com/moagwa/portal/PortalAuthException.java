package com.moagwa.portal;

/** 포털 로그인이 거부됨. 아이디·비밀번호가 틀렸거나 실패 횟수 초과로 잠긴 경우 */
public class PortalAuthException extends RuntimeException {

    /** LOCKED: 실패 횟수 초과로 잠김. 이때는 더 시도하지 않고 학생이 직접 포털에서 잠금을 풀어야 함 */
    public enum Reason { INVALID_CREDENTIALS, LOCKED, UNEXPECTED_PAGE }

    private final Reason reason;

    PortalAuthException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}

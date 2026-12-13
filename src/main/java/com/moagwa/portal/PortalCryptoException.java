package com.moagwa.portal;

/** 저장된 포털 계정을 복호화하지 못함. 암호화 키가 바뀌었거나 값이 손상된 경우로, 다시 연동해야 한다 */
public class PortalCryptoException extends RuntimeException {

    PortalCryptoException() {
        super("저장된 포털 계정을 읽을 수 없습니다.");
    }
}

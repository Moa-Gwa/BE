package com.moagwa.portal;

/**
 * 비밀번호 같은 비밀 값의 암호화·복호화. 저장 방식(AES-GCM, 키 관리)과 사용하는 쪽을 분리하는 인터페이스.
 *
 * <p>키가 없으면 {@link #enabled()}가 false가 되고, 이때 포털 연동 기능 전체가 꺼지는 규칙은 구현체가 아니라
 * 기능 활성 여부 판단은 사용하는 쪽(서비스)의 책임.
 */
public interface SecretEncryptor {

    /** 키가 설정되어 실제로 암호화할 수 있는 상태인지 */
    boolean enabled();

    /** 평문을 저장 가능한 문자열로 암호화. 키가 없으면 예외 */
    String encrypt(String plainText);

    /** 저장된 암호문을 평문으로 복호화. 키 변경·변조 시 {@link PortalCryptoException} */
    String decrypt(String encoded);

    /** 검색용 해시. 같은 평문은 항상 같은 값(암호문은 매번 달라 검색에 못 씀). 키가 없으면 예외 */
    String lookupHash(String plainText);
}

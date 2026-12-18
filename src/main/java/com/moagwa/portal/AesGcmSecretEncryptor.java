package com.moagwa.portal;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * AES-256-GCM 기반 {@link SecretEncryptor} 구현체. 학교 계정 비밀번호는 다른 곳에 재사용될 수 있어 DB가 통째로
 * 유출되어도 평문이 드러나지 않아야 하는 요구를 담당.
 *
 * <p>저장 형식은 {@code v1:} + Base64(IV‖암호문‖태그)이고, 값마다 IV를 새로 만든다. 키는
 * {@code moagwa.portal.encryption-key}(Base64 32바이트 또는 hex 64자)에서 받고, 설정하지 않으면 기능을 꺼 둔다.
 * 키 없이 임시 키를 쓰면 서버 재시작 때 저장값을 읽을 수 없게 되기 때문.
 */
@Component
public class AesGcmSecretEncryptor implements SecretEncryptor {

    /** 저장 형식 버전. 키나 암호 방식을 바꿀 때 올려 예전 값과 구분 */
    private static final String PREFIX = "v1:";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKey key;
    /** 검색용 해시 키. 암호화 키를 그대로 쓰지 않고 용도 문자열로 파생 */
    private final SecretKey lookupKey;
    private final SecureRandom random = new SecureRandom();

    AesGcmSecretEncryptor(@Value("${moagwa.portal.encryption-key:}") String configuredKey) {
        this.key = configuredKey == null || configuredKey.isBlank() ? null : parseKey(configuredKey.trim());
        this.lookupKey = key == null ? null : new SecretKeySpec(hmac(key, "portal-id-lookup"), "HmacSHA256");
    }

    @Override
    public boolean enabled() {
        return key != null;
    }

    @Override
    public String encrypt(String plainText) {
        requireEnabled();
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            byte[] packed = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, packed, 0, iv.length);
            System.arraycopy(encrypted, 0, packed, iv.length, encrypted.length);
            return PREFIX + Base64.getEncoder().encodeToString(packed);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("포털 계정을 암호화하지 못했습니다.", e);
        }
    }

    @Override
    public String lookupHash(String plainText) {
        requireEnabled();
        return HexFormat.of().formatHex(hmac(lookupKey, plainText));
    }

    private static byte[] hmac(SecretKey secret, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getEncoded(), "HmacSHA256"));
            return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("검색용 해시를 만들지 못했습니다.", e);
        }
    }

    @Override
    public String decrypt(String encoded) {
        requireEnabled();
        if (encoded == null || !encoded.startsWith(PREFIX)) {
            throw new PortalCryptoException();
        }
        try {
            byte[] packed = Base64.getDecoder().decode(encoded.substring(PREFIX.length()));
            if (packed.length <= IV_BYTES) {
                throw new PortalCryptoException();
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, packed, 0, IV_BYTES));
            byte[] plain = cipher.doFinal(packed, IV_BYTES, packed.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new PortalCryptoException();
        }
    }

    private void requireEnabled() {
        if (key == null) {
            throw new IllegalStateException("moagwa.portal.encryption-key가 설정되지 않았습니다.");
        }
    }

    /** Base64(32바이트)나 hex(64자) 키 파싱. 길이 오류는 기동 시점에 실패시켜 잘못된 키로 저장되는 상황을 방지 */
    private static SecretKey parseKey(String value) {
        byte[] bytes;
        if (value.length() == KEY_BYTES * 2 && value.matches("[0-9a-fA-F]+")) {
            bytes = HexFormat.of().parseHex(value);
        } else {
            try {
                bytes = Base64.getDecoder().decode(value);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException(
                        "moagwa.portal.encryption-key는 Base64 32바이트 또는 hex 64자여야 합니다.", e);
            }
        }
        if (bytes.length != KEY_BYTES) {
            throw new IllegalStateException("moagwa.portal.encryption-key는 32바이트여야 합니다. 현재 "
                    + bytes.length + "바이트");
        }
        return new SecretKeySpec(bytes, "AES");
    }
}

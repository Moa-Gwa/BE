package com.moagwa.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

/** AES-GCM 암호화 구현체 검증: 왕복, IV 재사용 방지, 변조·키 불일치 거부, 키 형식 검사 */
class AesGcmSecretEncryptorTest {

    /** 32바이트 테스트 키 */
    private static final byte[] KEY = "moagwa-test-key-0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final byte[] OTHER_KEY = "another-test-key-0123456789abcde".getBytes(StandardCharsets.UTF_8);

    private static AesGcmSecretEncryptor withKey(byte[] key) {
        return new AesGcmSecretEncryptor(Base64.getEncoder().encodeToString(key));
    }

    @Test
    void 암호화한_값을_다시_복호화한다() {
        AesGcmSecretEncryptor encryptor = withKey(KEY);
        String encrypted = encryptor.encrypt("20211234");

        assertThat(encrypted).startsWith("v1:").doesNotContain("20211234");
        assertThat(encryptor.decrypt(encrypted)).isEqualTo("20211234");
    }

    @Test
    void 검색용_해시는_같은_값이면_같고_키가_다르면_다르다() {
        AesGcmSecretEncryptor encryptor = withKey(KEY);

        assertThat(encryptor.lookupHash("20211234")).isEqualTo(encryptor.lookupHash("20211234")).hasSize(64);
        assertThat(encryptor.lookupHash("20211234")).isNotEqualTo(encryptor.lookupHash("20211235"));
        assertThat(withKey(OTHER_KEY).lookupHash("20211234")).isNotEqualTo(encryptor.lookupHash("20211234"));
    }

    @Test
    void 같은_값도_매번_다른_암호문이_나온다() {
        AesGcmSecretEncryptor encryptor = withKey(KEY);

        // IV 재사용 시 같은 비밀번호가 같은 암호문이 되어 유출 시 비교로 노출될 수 있음
        assertThat(encryptor.encrypt("pw-1234")).isNotEqualTo(encryptor.encrypt("pw-1234"));
    }

    @Test
    void 암호문_변조_시_복호화를_거부한다() {
        AesGcmSecretEncryptor encryptor = withKey(KEY);
        String encrypted = encryptor.encrypt("pw-1234");
        char last = encrypted.charAt(encrypted.length() - 1);
        String tampered = encrypted.substring(0, encrypted.length() - 1) + (last == 'A' ? 'B' : 'A');

        assertThatThrownBy(() -> encryptor.decrypt(tampered)).isInstanceOf(PortalCryptoException.class);
    }

    @Test
    void 키가_다르면_복호화를_거부한다() {
        String encrypted = withKey(KEY).encrypt("pw-1234");

        assertThatThrownBy(() -> withKey(OTHER_KEY).decrypt(encrypted)).isInstanceOf(PortalCryptoException.class);
    }

    @Test
    void hex_64자_키도_지원한다() {
        AesGcmSecretEncryptor encryptor = new AesGcmSecretEncryptor(HexFormat.of().formatHex(KEY));

        assertThat(encryptor.decrypt(encryptor.encrypt("20211234"))).isEqualTo("20211234");
    }

    @Test
    void 키가_없으면_기능_비활성_상태이고_암호화를_시도하지_않는다() {
        AesGcmSecretEncryptor encryptor = new AesGcmSecretEncryptor("");

        assertThat(encryptor.enabled()).isFalse();
        assertThatThrownBy(() -> encryptor.encrypt("20211234")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 길이가_맞지_않는_키는_기동_시점에_실패한다() {
        String shortKey = Base64.getEncoder().encodeToString("too-short".getBytes(StandardCharsets.UTF_8));

        // 잘못된 키로 저장하면 이후 어떤 값도 복호화할 수 없으므로 설정 단계에서 차단
        assertThatThrownBy(() -> new AesGcmSecretEncryptor(shortKey))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32바이트");
    }
}

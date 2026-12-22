package com.moagwa.portal;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 성적 목록 저장 형식 변환 검증: 암호화 왕복, 평문(이전 형식) 읽기, 빈·손상 값 처리, 저장 순서 고정 */
class PortalGradesCodecTest {

    private final AesGcmSecretEncryptor encryptor =
            new AesGcmSecretEncryptor(Base64.getEncoder().encodeToString(new byte[32]));
    private final PortalGradesCodec codec = new PortalGradesCodec(new ObjectMapper(), encryptor);

    private static PortalGrades.Grade grade(String code, String name) {
        return new PortalGrades.Grade("2026-2학기", code, name, "01", "전공필수", "3", "A+", "95", "평가완료",
                "김교수", "", "");
    }

    @Test
    void 저장한_JSON을_그대로_읽는다() {
        List<PortalGrades.Grade> items = List.of(grade("GRC2101", "자료구조"));

        assertThat(codec.decode(codec.encode(items))).containsExactlyElementsOf(items);
    }

    @Test
    void 저장_순서는_과목번호_기준으로_고정된다() {
        List<PortalGrades.Grade> reversed = List.of(grade("GRC2102", "운영체제"), grade("GRC2101", "자료구조"));
        List<PortalGrades.Grade> ordered = List.of(grade("GRC2101", "자료구조"), grade("GRC2102", "운영체제"));

        assertThat(codec.decode(codec.encode(reversed))).containsExactlyElementsOf(ordered);
    }

    @Test
    void 성적과_지문은_암호화해_저장한다() {
        String stored = codec.encode(List.of(grade("GRC2101", "자료구조")));

        // DB 조회만으로는 과목명과 성적이 보이지 않음
        assertThat(stored).startsWith("v1:").doesNotContain("자료구조", "GRC2101");
        // "A+"는 Base64 알파벳과 겹치는 2글자라 저장 문자열에서 우연히 일치할 수 있으므로
        // 접두어를 뗀 암호문 바이트에서 평문 JSON 조각이 드러나지 않는지로 확인
        String cipherText = new String(
                Base64.getDecoder().decode(stored.substring("v1:".length())), StandardCharsets.UTF_8);
        assertThat(cipherText).doesNotContain(
                "\"courseCode\":\"GRC2101\"", "\"courseName\":\"자료구조\"", "\"grade\":\"A+\"");
        assertThat(codec.sealFingerprint("abc")).startsWith("v1:").isNotEqualTo("abc");
        assertThat(codec.openFingerprint(codec.sealFingerprint("abc"))).isEqualTo("abc");
        assertThat(codec.sealed(stored)).isTrue();
    }

    @Test
    void 암호화_전에_평문으로_저장한_값도_읽는다() {
        String plain = "[{\"courseCode\":\"GRC2101\",\"courseName\":\"자료구조\",\"grade\":\"A+\"}]";

        assertThat(codec.decode(plain)).extracting(PortalGrades.Grade::courseName).containsExactly("자료구조");
        assertThat(codec.openFingerprint("plain-hash")).isEqualTo("plain-hash");
        assertThat(codec.sealed(plain)).isFalse();
    }

    @Test
    void 다른_키로_암호화한_값은_빈_목록과_null로_읽는다() {
        PortalGradesCodec other = new PortalGradesCodec(new ObjectMapper(),
                new AesGcmSecretEncryptor(Base64.getEncoder().encodeToString(new byte[] {
                        1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16,
                        17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32})));
        String stored = other.encode(List.of(grade("GRC2101", "자료구조")));

        // 키가 바뀌면 기준점부터 다시 잡음(알림 없음)
        assertThat(codec.decode(stored)).isEmpty();
        assertThat(codec.openFingerprint(other.sealFingerprint("abc"))).isNull();
    }

    @Test
    void 저장값이_없거나_손상되면_빈_목록을_돌려준다() {
        assertThat(codec.decode(null)).isEmpty();
        assertThat(codec.decode("")).isEmpty();
        assertThat(codec.decode("{broken")).isEmpty();
    }
}

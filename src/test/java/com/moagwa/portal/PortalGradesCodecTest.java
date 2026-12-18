package com.moagwa.portal;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 성적 목록 저장 형식(JSON) 변환 검증: 왕복, 빈·손상 값 처리, 저장 순서 고정 */
class PortalGradesCodecTest {

    private final PortalGradesCodec codec = new PortalGradesCodec(new ObjectMapper());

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

        // 같은 성적이면 같은 문자열이 나와 저장값 비교가 흔들리지 않도록 정렬
        assertThat(codec.encode(reversed)).isEqualTo(codec.encode(ordered));
    }

    @Test
    void 저장값이_없거나_손상되면_빈_목록을_돌려준다() {
        assertThat(codec.decode(null)).isEmpty();
        assertThat(codec.decode("")).isEmpty();
        assertThat(codec.decode("{broken")).isEmpty();
    }
}

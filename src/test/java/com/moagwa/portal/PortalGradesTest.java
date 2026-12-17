package com.moagwa.portal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 성적 도메인 모델 검증: 성적 공개 여부 판단과 포털 아이디 가림 규칙 */
class PortalGradesTest {

    private static PortalGrades.Grade withGrade(String grade, String score) {
        return new PortalGrades.Grade("2026-2학기", "GRC2101", "자료구조", "01", "전공필수", "3", grade, score,
                "미평가", "김교수", "", "");
    }

    @Test
    void 비공개_표시는_성적_미공개_상태다() {
        for (String hidden : List.of("비공개", "-", "", " ", "미공개", "교육미이수")) {
            assertThat(withGrade(hidden, hidden).published()).as(hidden).isFalse();
        }
    }

    @Test
    void 등급이나_점수_중_하나라도_있으면_공개로_본다() {
        assertThat(withGrade("A+", "95").published()).isTrue();
        assertThat(withGrade("비공개", "95").published()).isTrue();
        assertThat(withGrade("A+", "비공개").published()).isTrue();
        assertThat(withGrade(null, null).published()).isFalse();
    }

    @Test
    void 포털_아이디는_가운데를_가린다() {
        assertThat(PortalService.mask("20211234")).isEqualTo("2021**34");
        assertThat(PortalService.mask("123456")).isEqualTo("12**");
        assertThat(PortalService.mask("1234")).isEqualTo("****");
        assertThat(PortalService.mask(null)).isEqualTo("****");
    }
}

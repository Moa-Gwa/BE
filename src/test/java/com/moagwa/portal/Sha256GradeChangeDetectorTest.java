package com.moagwa.portal;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 성적 변동 감지 검증: 지문 대상 필드, 순서 무관성, 공개 전환·신규 과목 계산, 판정 종류(FIRST·UNCHANGED·CHANGED).
 * 알림 발송 여부는 이 판정 결과만으로 결정되므로 경계값을 촘촘히 확인.
 */
class Sha256GradeChangeDetectorTest {

    private final Sha256GradeChangeDetector detector = new Sha256GradeChangeDetector(new ObjectMapper());

    private static PortalGrades.Grade grade(String code, String name, String grade, String score) {
        return new PortalGrades.Grade("2026-2학기", code, name, "01", "전공필수", "3", grade, score, "평가완료",
                "김교수", "", "");
    }

    private static PortalGrades grades(PortalGrades.Grade... items) {
        return new PortalGrades(List.of(items));
    }

    @Test
    void 같은_성적이면_순서가_달라도_같은_지문이다() {
        PortalGrades first = grades(grade("GRC2101", "자료구조", "A+", "95"), grade("GRC2102", "운영체제", "B+", "85"));
        PortalGrades reversed = grades(grade("GRC2102", "운영체제", "B+", "85"), grade("GRC2101", "자료구조", "A+", "95"));

        // 포털이 같은 성적을 다른 순서로 보여도 알림이 발생하지 않아야 함
        assertThat(detector.fingerprint(first)).isEqualTo(detector.fingerprint(reversed));
    }

    @Test
    void 담당교수_이수구분_재수강_정보만_바뀌면_지문이_같다() {
        PortalGrades before = grades(grade("GRC2101", "자료구조", "A+", "95"));
        PortalGrades changed = grades(new PortalGrades.Grade("2026-2학기", "GRC2101", "자료구조", "01", "전공선택",
                "3", "A+", "95", "평가완료", "박교수", "2026", "GRC1001"));

        assertThat(detector.fingerprint(before)).isEqualTo(detector.fingerprint(changed));
    }

    @Test
    void 분반이_다르면_다른_과목으로_판정한다() {
        PortalGrades before = grades(grade("GRC2101", "자료구조", "A+", "95"));
        PortalGrades otherSection = grades(new PortalGrades.Grade("2026-2학기", "GRC2101", "자료구조", "02",
                "전공필수", "3", "A+", "95", "평가완료", "김교수", "", ""));

        assertThat(detector.fingerprint(before)).isNotEqualTo(detector.fingerprint(otherSection));
        assertThat(detector.detect(detector.fingerprint(before), before.items(), otherSection).added())
                .isEqualTo(1);
    }

    @Test
    void 비공개에서_공개로_바뀌면_CHANGED와_공개_과목_수다() {
        PortalGrades before = grades(grade("GRC2101", "자료구조", "비공개", "비공개"));
        PortalGrades after = grades(grade("GRC2101", "자료구조", "A+", "95"));

        GradeChangeDetector.Change change = detector.detect(detector.fingerprint(before), before.items(), after);

        assertThat(change.kind()).isEqualTo(GradeChangeDetector.Change.Kind.CHANGED);
        assertThat(change.newlyPublished()).isEqualTo(1);
        assertThat(change.added()).isZero();
    }

    @Test
    void 성적이_같으면_UNCHANGED다() {
        PortalGrades before = grades(grade("GRC2101", "자료구조", "A+", "95"));

        GradeChangeDetector.Change change = detector.detect(detector.fingerprint(before), before.items(), before);

        assertThat(change.kind()).isEqualTo(GradeChangeDetector.Change.Kind.UNCHANGED);
        assertThat(change.newlyPublished()).isZero();
        assertThat(change.added()).isZero();
    }

    @Test
    void 이전_스냅샷이_없으면_FIRST다() {
        PortalGrades after = grades(grade("GRC2101", "자료구조", "A+", "95"));

        GradeChangeDetector.Change change = detector.detect(null, List.of(), after);

        assertThat(change.kind()).isEqualTo(GradeChangeDetector.Change.Kind.FIRST);
        assertThat(change.fingerprint()).hasSize(64);
    }

    @Test
    void 새_과목은_추가로_집계하고_공개_집계에서는_제외한다() {
        PortalGrades before = grades(grade("GRC2101", "자료구조", "A+", "95"));
        PortalGrades after = grades(grade("GRC2101", "자료구조", "A+", "95"), grade("GRC2102", "운영체제", "B+", "85"));

        GradeChangeDetector.Change change = detector.detect(detector.fingerprint(before), before.items(), after);

        assertThat(change.kind()).isEqualTo(GradeChangeDetector.Change.Kind.CHANGED);
        assertThat(change.added()).isEqualTo(1);
        assertThat(change.newlyPublished()).isZero();
    }

    @Test
    void 과목번호가_없으면_과목명과_분반으로_같은_과목을_판별한다() {
        PortalGrades.Grade noCode = new PortalGrades.Grade("2026-2학기", null, "자료구조", "01", "전공필수", "3",
                "A+", "95", "평가완료", "김교수", "", "");
        PortalGrades before = new PortalGrades(List.of(noCode));
        PortalGrades after = new PortalGrades(List.of(new PortalGrades.Grade("2026-2학기", null, "자료구조", "01",
                "전공필수", "3", "A0", "92", "평가완료", "김교수", "", "")));

        GradeChangeDetector.Change change = detector.detect(detector.fingerprint(before), before.items(), after);

        assertThat(change.kind()).isEqualTo(GradeChangeDetector.Change.Kind.CHANGED);
        assertThat(change.added()).isZero();
        assertThat(change.newlyPublished()).isZero();
    }
}

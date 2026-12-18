package com.moagwa.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

/**
 * 트리니티 {@code 금학기 성적조회(성심)} 화면 파서.
 * 실제 화면 구조(교정구분·학년도·학기 조건, 과목번호·과목명·분반·이수구분·학점·성적·점수·재수강·평가여부·담당교수 열,
 * 성적 미공개 표시)를 그대로 줄인 HTML로 검증한다. 과목·교수 이름은 가짜 값이며 실제 학생 정보는 넣지 않는다.
 */
class TrinityGradesParserTest {

    private static final String GRADES_HTML = """
            <html><body>
            <h2>금학기 성적조회(성심)</h2>
            <div class="search">
              <select name="campus"><option value="1" selected>성심</option><option value="2">성의</option></select>
              <select name="year"><option value="2026" selected>2026</option><option value="2025">2025</option></select>
              <select name="term"><option value="2" selected>2학기</option><option value="1">1학기</option></select>
            </div>
            <h3>개인성적조회(수강자료) 확정전</h3>
            <table class="grades">
              <thead>
                <tr><th>과목번호</th><th>과목명</th><th>분반</th><th>이수구분</th><th>학점</th><th>성적</th>
                    <th>점수</th><th>재수강년도</th><th>재수강 과목번호</th><th>평가여부</th><th>담당교수</th>
                    <th>이메일</th><th>상세보기</th></tr>
              </thead>
              <tbody>
                <tr><td>GRC2101</td><td>자료구조</td><td>01</td><td>전공필수</td><td>3</td><td>A+</td><td>95</td>
                    <td></td><td></td><td>평가완료</td><td>김교수</td><td></td><td>보기</td></tr>
                <tr><td>GRC2102</td><td>운영체제</td><td>02</td><td>전공필수</td><td>3</td><td>비공개</td>
                    <td>비공개</td><td></td><td></td><td>미평가</td><td>이교수</td><td></td><td>보기</td></tr>
                <tr><td>GRC2103</td><td>캡스톤디자인</td><td>01</td><td>전공선택</td><td>2</td><td>비공개</td>
                    <td>비공개</td><td>2026</td><td>GRC1001</td><td>평가제외</td><td>박교수</td><td></td>
                    <td>보기</td></tr>
                <tr><td colspan="13">신청학점: 8.0 / 취득학점: 3.0 / 평점평균: 4.5</td></tr>
              </tbody>
            </table>
            </body></html>
            """;

    private final Sha256GradeChangeDetector detector = new Sha256GradeChangeDetector(new ObjectMapper());

    @Test
    void 머리글_이름으로_열을_찾아_성적을_읽는다() {
        PortalGrades grades = TrinityGradesParser.parse(GRADES_HTML);

        assertThat(grades.items()).hasSize(3);
        PortalGrades.Grade first = grades.items().get(0);
        assertThat(first.courseCode()).isEqualTo("GRC2101");
        assertThat(first.courseName()).isEqualTo("자료구조");
        assertThat(first.section()).isEqualTo("01");
        assertThat(first.category()).isEqualTo("전공필수");
        assertThat(first.credits()).isEqualTo("3");
        assertThat(first.grade()).isEqualTo("A+");
        assertThat(first.score()).isEqualTo("95");
        assertThat(first.evaluation()).isEqualTo("평가완료");
        assertThat(first.professor()).isEqualTo("김교수");
        assertThat(first.published()).isTrue();
    }

    @Test
    void 성적_미공개_과목은_비공개로_남기고_공개되지_않은_것으로_본다() {
        PortalGrades grades = TrinityGradesParser.parse(GRADES_HTML);

        PortalGrades.Grade second = grades.items().get(1);
        assertThat(second.grade()).isEqualTo("비공개");
        assertThat(second.score()).isEqualTo("비공개");
        assertThat(second.evaluation()).isEqualTo("미평가");
        assertThat(second.published()).isFalse();
        assertThat(grades.items().get(2).evaluation()).isEqualTo("평가제외");
    }

    @Test
    void 재수강_과목번호는_과목번호로_잘못_잡지_않는다() {
        PortalGrades grades = TrinityGradesParser.parse(GRADES_HTML);

        PortalGrades.Grade retaken = grades.items().get(2);
        assertThat(retaken.courseCode()).isEqualTo("GRC2103");
        assertThat(retaken.retakeYear()).isEqualTo("2026");
        assertThat(retaken.retakeCourseCode()).isEqualTo("GRC1001");
        assertThat(retaken.courseName()).isEqualTo("캡스톤디자인");
    }

    @Test
    void 화면_조건에서_학년도와_학기를_읽어_과목에_붙인다() {
        assertThat(TrinityGradesParser.termOf(org.jsoup.Jsoup.parse(GRADES_HTML))).isEqualTo("2026-2학기");
        assertThat(TrinityGradesParser.parse(GRADES_HTML).items()).allSatisfy(
                grade -> assertThat(grade.term()).isEqualTo("2026-2학기"));
    }

    @Test
    void 합계_행은_성적으로_세지_않는다() {
        assertThat(TrinityGradesParser.parse(GRADES_HTML).items())
                .noneMatch(grade -> grade.courseName().contains("신청학점"));
    }

    @Test
    void 비공개가_실제_성적으로_바뀌면_지문이_달라진다() {
        PortalGrades before = TrinityGradesParser.parse(GRADES_HTML);
        PortalGrades after = TrinityGradesParser.parse(GRADES_HTML
                .replaceFirst("<td>비공개</td>\\s*<td>비공개</td>", "<td>B+</td><td>85</td>"));

        assertThat(detector.fingerprint(before)).isNotEqualTo(detector.fingerprint(after));
        assertThat(detector.detect(detector.fingerprint(before), before.items(), after).newlyPublished())
                .isEqualTo(1);
    }

    @Test
    void 담당교수가_바뀌어도_지문은_그대로다() {
        PortalGrades before = TrinityGradesParser.parse(GRADES_HTML);
        PortalGrades after = TrinityGradesParser.parse(GRADES_HTML.replace("김교수", "최교수"));

        // 교수명 변경만으로 알림 미발송
        assertThat(detector.fingerprint(before)).isEqualTo(detector.fingerprint(after));
    }

    @Test
    void 머리글_순서가_달라도_같은_값을_읽는다() {
        String reordered = """
                <table><tr><th>평가여부</th><th>점수</th><th>성적</th><th>학점</th><th>과목명</th><th>담당교수</th></tr>
                <tr><td>평가완료</td><td>95</td><td>A+</td><td>3</td><td>자료구조</td><td>김교수</td></tr></table>
                """;

        PortalGrades.Grade grade = TrinityGradesParser.parse(reordered).items().get(0);
        assertThat(grade.courseName()).isEqualTo("자료구조");
        assertThat(grade.grade()).isEqualTo("A+");
        assertThat(grade.score()).isEqualTo("95");
        assertThat(grade.credits()).isEqualTo("3");
        assertThat(grade.evaluation()).isEqualTo("평가완료");
    }

    @Test
    void 성적_표가_없으면_실패로_알린다() {
        // 로그인이 만료되어 다른 화면이 오거나 표 구조가 바뀐 경우. 빈 성적을 '성적 없음'으로 저장하면 알림이 꺼진다
        assertThatThrownBy(() -> TrinityGradesParser.parse("<html><body>로그인이 필요합니다.</body></html>"))
                .isInstanceOf(PortalGradesUnavailableException.class);
        assertThatThrownBy(() -> TrinityGradesParser.parse(null))
                .isInstanceOf(PortalGradesUnavailableException.class);
    }

    @Test
    void 헤더만_다른_표는_건너뛴다() {
        String html = """
                <table><tr><th>번호</th><th>제목</th></tr><tr><td>1</td><td>공지</td></tr></table>
                <table><tr><th>과목명</th><th>성적</th></tr><tr><td>자료구조</td><td>A+</td></tr></table>
                """;

        assertThat(TrinityGradesParser.parse(html).items()).hasSize(1);
        assertThat(TrinityGradesParser.parse(html).items().get(0).courseName()).isEqualTo("자료구조");
    }
}

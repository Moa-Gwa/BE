package com.moagwa.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 성적 목록 JSON(findSninLectureScore.json) 파서. 키 이름이 한글·영문 약어 어느 쪽이어도 읽는다 */
class TrinityGradesJsonTest {

    private final ObjectMapper json = new ObjectMapper();
    private final Sha256GradeChangeDetector detector = new Sha256GradeChangeDetector(json);

    /** 실제 응답을 줄인 것. 학생 정보(학번·이름)는 넣지 않는다 */
    private static final String KOREAN_KEYS = """
            {
              "dsSninLectureScore": [
                {"학년도":"2026","학기":"2","과목번호":"GRC2101","과목명":"자료구조","분반":"01","이수구분":"전공필수",
                 "학점":"3","성적":"A+","점수":"95","재수강년도":"","재수강 과목번호":"","평가여부":"평가완료",
                 "담당교수":"김교수","이메일":"prof@example.com","상세보기":"Y"},
                {"학년도":"2026","학기":"2","과목번호":"GRC2102","과목명":"운영체제","분반":"02","이수구분":"전공필수",
                 "학점":"3","성적":"비공개","점수":"비공개","재수강년도":"","재수강 과목번호":"","평가여부":"미평가",
                 "담당교수":"이교수"},
                {"과목명":"합계","성적":"","점수":""}
              ]
            }
            """;

    private static final String ENGLISH_KEYS = """
            {"list":[{"yy":"2026","smt":"2","sbjtNo":"GRC2101","sbjtNm":"자료구조","dclssNo":"01",
                      "cptnNm":"전공필수","crdt":"3","grd":"A+","scor":"95","evltnYn":"평가완료","profNm":"김교수"}]}
            """;

    @Test
    void 한글_키_응답을_성적으로_읽는다() {
        PortalGrades grades = TrinityGradesJson.parse(json, KOREAN_KEYS);

        assertThat(grades.items()).hasSize(2);
        PortalGrades.Grade first = grades.items().get(0);
        assertThat(first.term()).isEqualTo("2026-2학기");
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
    void 영문_약어_키도_같은_값으로_읽는다() {
        PortalGrades grades = TrinityGradesJson.parse(json, ENGLISH_KEYS);

        PortalGrades.Grade grade = grades.items().get(0);
        assertThat(grade.courseCode()).isEqualTo("GRC2101");
        assertThat(grade.courseName()).isEqualTo("자료구조");
        assertThat(grade.section()).isEqualTo("01");
        assertThat(grade.credits()).isEqualTo("3");
        assertThat(grade.grade()).isEqualTo("A+");
        assertThat(grade.score()).isEqualTo("95");
    }

    @Test
    void 비공개_과목은_공개되지_않은_것으로_본다() {
        PortalGrades grades = TrinityGradesJson.parse(json, KOREAN_KEYS);

        PortalGrades.Grade second = grades.items().get(1);
        assertThat(second.published()).isFalse();
        assertThat(second.evaluation()).isEqualTo("미평가");
        assertThat(second.section()).isEqualTo("02");
    }

    @Test
    void 합계_행은_성적으로_세지_않는다() {
        assertThat(TrinityGradesJson.parse(json, KOREAN_KEYS).items())
                .noneMatch(grade -> grade.courseName().contains("합계"));
    }

    @Test
    void 목록이_없거나_JSON이_아니면_실패로_알린다() {
        // 로그인 화면(HTML)이 오거나 응답 구조가 바뀐 경우. 빈 성적으로 저장하면 알림이 조용히 꺼진다
        assertThatThrownBy(() -> TrinityGradesJson.parse(json, "{\"list\":[]}"))
                .isInstanceOf(PortalGradesUnavailableException.class);
        assertThatThrownBy(() -> TrinityGradesJson.parse(json, "<html><body>로그인</body></html>"))
                .isInstanceOf(PortalGradesUnavailableException.class);
        assertThatThrownBy(() -> TrinityGradesJson.parse(json, ""))
                .isInstanceOf(PortalGradesUnavailableException.class);
    }

    @Test
    void 감싸진_목록도_찾아_읽는다() {
        String wrapped = """
                {"data":{"grid":{"rows":[{"과목명":"자료구조","성적":"A+"}]}}}
                """;

        assertThat(TrinityGradesJson.parse(json, wrapped).items()).hasSize(1);
    }

    @Test
    void 성적_JSON은_화면_표와_같은_지문_규칙을_따른다() {
        PortalGrades grades = TrinityGradesJson.parse(json, KOREAN_KEYS);
        List<PortalGrades.Grade> scraped = new ArrayList<>(grades.items());

        // 같은 목록을 순서만 바꿔도 지문이 같아야 알림이 반복되지 않는다
        java.util.Collections.reverse(scraped);
        assertThat(detector.fingerprint(new PortalGrades(scraped))).isEqualTo(detector.fingerprint(grades));
    }
}

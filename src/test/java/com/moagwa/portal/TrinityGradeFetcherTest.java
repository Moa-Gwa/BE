package com.moagwa.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 성적 조회 어댑터. 실제 포털 대신 주소별 응답을 준비해 JSON 우선·화면 표 대체·조회 조건 생성을 확인한다.
 */
class TrinityGradeFetcherTest {

    private static final String PAGE_URL = "https://uportal.example/stw/scsr/ssco/sscoSemesterGradesInq.do";
    private static final String JSON_URL = "https://uportal.example/stw/scsr/ssco/findSninLectureScore.json";

    private static final String PAGE_HTML = """
            <html><body>
            <select name="year"><option value="2026" selected>2026</option></select>
            <select name="term"><option value="2" selected>2학기</option></select>
            <table><tr><th>과목번호</th><th>과목명</th><th>학점</th><th>성적</th><th>점수</th></tr>
            <tr><td>GRC2101</td><td>자료구조</td><td>3</td><td>A+</td><td>95</td></tr>
            <tr><td>GRC2102</td><td>운영체제</td><td>3</td><td>비공개</td><td>비공개</td></tr>
            <tr><td>GRC2103</td><td>캡스톤디자인</td><td>2</td><td>비공개</td><td>비공개</td></tr>
            </table></body></html>
            """;

    private static final String PAGE_WITHOUT_CONDITIONS = """
            <html><body><table><tr><th>과목명</th><th>성적</th></tr>
            <tr><td>자료구조</td><td>A+</td></tr></table></body></html>
            """;

    private static final String JSON_BODY = """
            {"dsSninLectureScore":[
              {"학년도":"2026","학기":"2","과목번호":"GRC2101","과목명":"자료구조","학점":"3","성적":"A+","점수":"95"},
              {"학년도":"2026","학기":"2","과목번호":"GRC2102","과목명":"운영체제","학점":"3","성적":"비공개","점수":"비공개"}
            ]}
            """;

    private final ObjectMapper json = new ObjectMapper();
    private final List<String> requested = new ArrayList<>();
    private final Map<String, String> responses = new HashMap<>();

    private PortalPageLoader loader() {
        return (url, session) -> {
            requested.add(url);
            String key = url.contains("?") ? url.substring(0, url.indexOf('?')) : url;
            String body = responses.get(key);
            if (body == null) {
                throw new PortalUnreachableException("준비되지 않은 주소: " + key);
            }
            return new PortalHttpClient.Page(200, url, body);
        };
    }

    private TrinityGradeFetcher scraper(String pageUrl, String jsonUrl) {
        return new TrinityGradeFetcher(loader(), json, pageUrl, jsonUrl, "yy={year}&smt={term}");
    }

    @Test
    void JSON이_있으면_JSON으로_읽고_화면_조건을_쿼리로_넘긴다() {
        responses.put(PAGE_URL, PAGE_HTML);
        responses.put(JSON_URL, JSON_BODY);

        PortalGrades grades = scraper(PAGE_URL, JSON_URL).fetch(new PortalSession(new PortalCookieJar()));

        // JSON 2과목·화면 표 3과목 → 조회 경로 구분용
        assertThat(grades.items()).hasSize(2);
        assertThat(requested).contains(JSON_URL + "?yy=2026&smt=2");
    }

    @Test
    void JSON을_못_읽으면_화면_표로_읽는다() {
        responses.put(PAGE_URL, PAGE_HTML);
        responses.put(JSON_URL, "<html><body>오류</body></html>");

        PortalGrades grades = scraper(PAGE_URL, JSON_URL).fetch(new PortalSession(new PortalCookieJar()));

        assertThat(grades.items()).hasSize(3);
        assertThat(grades.items().get(0).courseName()).isEqualTo("자료구조");
    }

    @Test
    void 화면에_학기_조건이_없으면_쿼리_없이_부른다() {
        responses.put(PAGE_URL, PAGE_WITHOUT_CONDITIONS);
        responses.put(JSON_URL, JSON_BODY);

        scraper(PAGE_URL, JSON_URL).fetch(new PortalSession(new PortalCookieJar()));

        assertThat(requested).contains(JSON_URL);
        assertThat(requested).noneMatch(url -> url.startsWith(JSON_URL + "?"));
    }

    @Test
    void 화면주소가_없어도_JSON으로_확인한다() {
        responses.put(JSON_URL, JSON_BODY);

        PortalGrades grades = scraper("", JSON_URL).fetch(new PortalSession(new PortalCookieJar()));

        assertThat(grades.items()).hasSize(2);
        assertThat(requested).containsExactly(JSON_URL);
    }

    @Test
    void 둘_다_없으면_로그인조차_하지_않는다() {
        TrinityGradeFetcher scraper = scraper("", "");

        assertThat(scraper.configured()).isFalse();
        assertThatThrownBy(() -> scraper.fetch(new PortalSession(new PortalCookieJar())))
                .isInstanceOf(PortalGradesUnavailableException.class);
        assertThat(requested).isEmpty();
    }

    @Test
    void 학기_조건으로_쿼리를_만든다() {
        TrinityGradeFetcher scraper = scraper(PAGE_URL, JSON_URL);

        assertThat(scraper.queryFor("2026-2학기")).isEqualTo("yy=2026&smt=2");
        assertThat(scraper.queryFor("2025-1학기")).isEqualTo("yy=2025&smt=1");
        assertThat(scraper.queryFor(null)).isEmpty();
        assertThat(scraper.queryFor("2학기")).isEmpty();
        assertThat(new TrinityGradeFetcher(loader(), json, PAGE_URL, JSON_URL, "").queryFor("2026-2학기")).isEmpty();
    }
}

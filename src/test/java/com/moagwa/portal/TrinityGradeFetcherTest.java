package com.moagwa.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 성적 조회 어댑터. 실제 포털 대신 주소별 응답을 준비해, 화면 스크립트와 같은 순서의 JSON 조회와 화면 표 대체를 확인.
 * 응답 모양은 실제 트리니티 응답의 키 이름을 그대로 줄인 것.
 */
class TrinityGradeFetcherTest {

    private static final String PAGE_URL = "https://uportal.example/stw/scsr/ssco/sscoSemesterGradesInq.do";
    private static final String JSON_URL = "https://uportal.example/stw/scsr/ssco/findSninLectureScore.json";
    private static final String SEARCH_URL = "https://uportal.example/stw/scsr/ssco/findSemtGrdSearchData.json";

    private static final String TABLE = """
            <table><tr><th>과목번호</th><th>과목명</th><th>학점</th><th>성적</th><th>점수</th></tr>
            <tr><td>GRC2101</td><td>자료구조</td><td>3</td><td>A+</td><td>95</td></tr>
            <tr><td>GRC2102</td><td>운영체제</td><td>3</td><td>비공개</td><td>비공개</td></tr>
            <tr><td>GRC2103</td><td>캡스톤디자인</td><td>2</td><td>비공개</td><td>비공개</td></tr>
            </table>""";

    private static final String PAGE_HTML = """
            <html><head><meta id="_csrf" name="_csrf" content="csrf-1"></head><body>
            <input type="text" id="edStdNo" value="202112345" disabled="disabled">
            """ + TABLE + "</body></html>";

    private static final String SEARCH_BODY = """
            {"codeMap":{"DS_POBT_FG":[{"cdNo":"44","data":"전공선택"}]},
             "initData":{"DS_CURR_CSBE030":[{"yyyy":"2026","shtmFg":"20","shtmFgNm":"2학기","campFg":"M"}]}}
            """;

    private static final String JSON_BODY = """
            {"accessDeniedError":"","DS_COUR_TALA010":[
              {"sbjtNo":"02101","sbjtKorNm":"자료구조","clssNo":"01","pobtFg":"44","pntCnt":"3","grd":"A+",
               "centesScor":"95","estiYn":"평가완료","respProfNm":"김교수"},
              {"sbjtNo":"02102","sbjtKorNm":"운영체제","clssNo":"02","pobtFg":"44","pntCnt":"3","grd":"교육미이수",
               "centesScor":"교육미이수","estiYn":"평가완료","respProfNm":"이교수"}
            ]}
            """;

    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, String> responses = new HashMap<>();
    private final Map<String, Map<String, String>> posted = new HashMap<>();
    private final Map<String, String> postedTokens = new HashMap<>();

    private final PortalPageLoader loader = new PortalPageLoader() {
        @Override
        public PortalHttpClient.Page get(String url, PortalSession session) {
            return page(url);
        }

        @Override
        public PortalHttpClient.Page postJson(String url, Map<String, String> fields, String csrfToken,
                                              PortalSession session) {
            posted.put(url, fields);
            postedTokens.put(url, csrfToken);
            return page(url);
        }

        private PortalHttpClient.Page page(String url) {
            String body = responses.get(url);
            if (body == null) {
                throw new PortalUnreachableException("준비되지 않은 주소: " + url);
            }
            return new PortalHttpClient.Page(200, url, body);
        }
    };

    private TrinityGradeFetcher fetcher(String pageUrl) {
        return new TrinityGradeFetcher(loader, json, pageUrl, JSON_URL, SEARCH_URL);
    }

    private PortalGrades fetch() {
        return fetcher(PAGE_URL).fetch(new PortalSession(new PortalCookieJar()));
    }

    @Test
    void 화면_스크립트처럼_조회조건을_받아_CSRF_토큰과_함께_JSON을_요청한다() {
        responses.put(PAGE_URL, PAGE_HTML);
        responses.put(SEARCH_URL, SEARCH_BODY);
        responses.put(JSON_URL, JSON_BODY);

        PortalGrades grades = fetch();

        // JSON 2과목, 화면 표 3과목이므로 조회 경로 구분 가능
        assertThat(grades.items()).hasSize(2);
        assertThat(posted.get(JSON_URL)).containsEntry("campFg", "M").containsEntry("tlsnYyyy", "2026")
                .containsEntry("tlsnShtm", "20").containsEntry("stdNo", "202112345");
        assertThat(postedTokens).containsEntry(SEARCH_URL, "csrf-1").containsEntry(JSON_URL, "csrf-1");
        PortalGrades.Grade first = grades.items().get(0);
        assertThat(first.courseName()).isEqualTo("자료구조");
        assertThat(first.grade()).isEqualTo("A+");
        assertThat(first.credits()).isEqualTo("3");
        // 목록에 없는 학기는 조회 조건 학기로, 이수구분 코드는 이름으로 채움
        assertThat(first.term()).isEqualTo("2026-2학기");
        assertThat(first.category()).isEqualTo("전공선택");
    }

    @Test
    void JSON을_못_읽으면_화면_표로_읽는다() {
        responses.put(PAGE_URL, PAGE_HTML);
        responses.put(SEARCH_URL, SEARCH_BODY);
        responses.put(JSON_URL, "<html><body>오류</body></html>");

        PortalGrades grades = fetch();

        assertThat(grades.items()).hasSize(3);
        assertThat(grades.items().get(0).courseName()).isEqualTo("자료구조");
    }

    @Test
    void 화면에_CSRF_토큰이_없으면_JSON을_요청하지_않고_화면_표로_읽는다() {
        responses.put(PAGE_URL, "<html><body>" + TABLE + "</body></html>");

        PortalGrades grades = fetch();

        assertThat(grades.items()).hasSize(3);
        assertThat(posted).isEmpty();
    }

    @Test
    void 화면_주소가_없으면_로그인조차_하지_않는다() {
        TrinityGradeFetcher fetcher = fetcher("");

        assertThat(fetcher.configured()).isFalse();
        assertThatThrownBy(() -> fetcher.fetch(new PortalSession(new PortalCookieJar())))
                .isInstanceOf(PortalGradesUnavailableException.class);
    }
}

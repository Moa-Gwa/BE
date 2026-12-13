package com.moagwa.portal;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 트리니티(가톨릭대 포털) 성적 조회 {@link PortalGradeFetcher} 구현체.
 *
 * <p>화면은 {@code sscoSemesterGradesInq.do}(금학기 성적조회(성심), 개인성적조회(수강자료) 확정전)이고 표는 서버가
 * {@code findSninLectureScore.json}으로 준 목록을 그리는 구조. 그래서 JSON 우선 조회 후, 실패 시 같은 화면의
 * HTML 표를 해석하는 2단계 전략을 사용.
 *
 * <p>조회 조건(학년도·학기)은 화면 선택값에서 읽어 쿼리로 전달. 조건 이름이 다른 화면은
 * {@code moagwa.portal.grades-query} 설정으로 교체 가능(기본 {@code yy={year}&smt={term}}).
 *
 * <p>다른 대학·다른 화면 추가 시 이 클래스와 같은 인터페이스 구현체를 추가하는 방식으로 확장(OCP).
 */
@Slf4j
@Component
public class TrinityGradeFetcher implements PortalGradeFetcher {

    /** 금학기 성적조회(성심) 화면 주소 */
    static final String DEFAULT_GRADES_PAGE_URL = CatholicPortalClient.GRADES_PAGE_URL;
    /** 금학기 성적 목록 JSON 주소(화면이 표를 그릴 때 쓰는 요청) */
    static final String DEFAULT_GRADES_JSON_URL = CatholicPortalClient.GRADES_JSON_URL;
    private static final String DEFAULT_QUERY = "yy={year}&smt={term}";
    private static final Pattern TERM = Pattern.compile("(20\\d{2})\\D*([1-4])");

    private final PortalPageLoader loader;
    private final ObjectMapper json;
    private final String gradesPageUrl;
    private final String gradesJsonUrl;
    private final String queryTemplate;

    TrinityGradeFetcher(PortalPageLoader loader, ObjectMapper json,
                        @Value("${moagwa.portal.grades-url:" + DEFAULT_GRADES_PAGE_URL + "}") String gradesPageUrl,
                        @Value("${moagwa.portal.grades-json-url:" + DEFAULT_GRADES_JSON_URL + "}") String gradesJsonUrl,
                        @Value("${moagwa.portal.grades-query:" + DEFAULT_QUERY + "}") String queryTemplate) {
        this.loader = loader;
        this.json = json;
        this.gradesPageUrl = gradesPageUrl == null ? "" : gradesPageUrl.trim();
        this.gradesJsonUrl = gradesJsonUrl == null ? "" : gradesJsonUrl.trim();
        this.queryTemplate = queryTemplate == null ? "" : queryTemplate.trim();
        if (!configured()) {
            log.info("포털 성적 수집 꺼짐 (moagwa.portal.grades-url 또는 grades-json-url 설정 시 켜짐)");
        }
    }

    @Override
    public boolean configured() {
        return !gradesJsonUrl.isEmpty() || !gradesPageUrl.isEmpty();
    }

    @Override
    public PortalGrades fetch(PortalSession session) {
        String pageHtml = gradesPageUrl.isEmpty() ? null : loader.get(gradesPageUrl, session).body();
        String term = pageHtml == null ? null : TrinityGradesParser.termOf(Jsoup.parse(pageHtml));

        PortalGrades grades = null;
        if (!gradesJsonUrl.isEmpty()) {
            try {
                PortalHttpClient.Page page = loader.get(withQuery(gradesJsonUrl, queryFor(term)), session);
                grades = TrinityGradesJson.parse(json, page.body());
            } catch (PortalGradesUnavailableException e) {
                // JSON 구조 변경·빈 목록 대비 HTML 표 대체 조회
                log.info("성적 JSON을 읽지 못해 화면 표로 확인: {}", e.getMessage());
            }
        }
        if (grades == null && pageHtml != null) {
            grades = TrinityGradesParser.parse(pageHtml);
        }
        if (grades == null) {
            throw new PortalGradesUnavailableException("성적을 읽을 화면이나 JSON 주소가 설정되지 않았습니다.");
        }
        return grades;
    }

    /** 화면 선택값 기반 조회 쿼리 생성. 학기를 모르면 파라미터 없이 호출(서버가 현재 학기 사용) */
    String queryFor(String term) {
        if (term == null || queryTemplate.isEmpty()) {
            return "";
        }
        Matcher matcher = TERM.matcher(term);
        if (!matcher.find()) {
            return "";
        }
        return queryTemplate.replace("{year}", matcher.group(1)).replace("{term}", matcher.group(2));
    }

    private static String withQuery(String url, String query) {
        if (query.isEmpty()) {
            return url;
        }
        return url + (url.contains("?") ? "&" : "?") + query;
    }
}

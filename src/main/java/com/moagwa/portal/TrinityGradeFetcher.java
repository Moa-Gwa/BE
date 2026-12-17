package com.moagwa.portal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 트리니티(가톨릭대 포털) 성적 조회 {@link PortalGradeFetcher} 구현체.
 *
 * <p>화면은 {@code sscoSemesterGradesInq.do}(금학기 성적조회(성심), 개인성적조회(수강자료) 확정전)이고 표는 화면
 * 스크립트가 JSON으로 받아 그리는 구조. 스크립트와 같은 순서로 요청: 화면의 CSRF 토큰과 학번을 읽고,
 * {@code findSemtGrdSearchData.json}에서 현재 학년도, 학기, 캠퍼스를 받아 {@code findSninLectureScore.json}에
 * POST. JSON을 읽지 못하면 같은 화면의 HTML 표를 해석(대체 경로).
 *
 * <p>다른 대학, 다른 화면 추가 시 이 클래스와 같은 인터페이스 구현체를 추가하는 방식으로 확장(OCP).
 */
@Slf4j
@Component
public class TrinityGradeFetcher implements PortalGradeFetcher {

    /** 금학기 성적조회(성심) 화면 주소 */
    static final String DEFAULT_GRADES_PAGE_URL = CatholicPortalClient.GRADES_PAGE_URL;
    /** 금학기 성적 목록 JSON 주소(화면이 표를 그릴 때 쓰는 요청) */
    static final String DEFAULT_GRADES_JSON_URL = CatholicPortalClient.GRADES_JSON_URL;

    private final PortalPageLoader loader;
    private final ObjectMapper json;
    private final String gradesPageUrl;
    private final String gradesJsonUrl;
    private final String searchUrl;

    TrinityGradeFetcher(PortalPageLoader loader, ObjectMapper json,
                        @Value("${moagwa.portal.grades-url:" + DEFAULT_GRADES_PAGE_URL + "}") String gradesPageUrl,
                        @Value("${moagwa.portal.grades-json-url:" + DEFAULT_GRADES_JSON_URL + "}") String gradesJsonUrl,
                        @Value("${moagwa.portal.search-url:" + CatholicPortalClient.SEARCH_CONDITION_URL + "}")
                        String searchUrl) {
        this.loader = loader;
        this.json = json;
        this.gradesPageUrl = gradesPageUrl == null ? "" : gradesPageUrl.trim();
        this.gradesJsonUrl = gradesJsonUrl == null ? "" : gradesJsonUrl.trim();
        this.searchUrl = searchUrl;
        if (!configured()) {
            log.info("포털 성적 수집 꺼짐 (moagwa.portal.grades-url 설정 시 켜짐)");
        }
    }

    @Override
    public boolean configured() {
        // JSON 요청에 화면의 CSRF 토큰이 필요하므로 화면 주소는 필수
        return !gradesPageUrl.isEmpty();
    }

    @Override
    public PortalGrades fetch(PortalSession session) {
        if (!configured()) {
            throw new PortalGradesUnavailableException("성적 화면 주소가 설정되지 않았습니다.");
        }
        String pageHtml = loader.get(gradesPageUrl, session).body();
        if (!gradesJsonUrl.isEmpty()) {
            try {
                return fetchJson(pageHtml, session);
            } catch (PortalGradesUnavailableException e) {
                // JSON 구조 변경, 빈 목록 대비 HTML 표 대체 조회
                log.info("성적 JSON을 읽지 못해 화면 표로 확인: {}", e.getMessage());
            }
        }
        return TrinityGradesParser.parse(pageHtml);
    }

    private PortalGrades fetchJson(String pageHtml, PortalSession session) {
        String csrf = CatholicPortalClient.csrfToken(pageHtml);
        if (csrf == null) {
            throw new PortalGradesUnavailableException("성적 화면에 CSRF 토큰이 없습니다.");
        }
        Element stdNo = Jsoup.parse(pageHtml).selectFirst("#edStdNo");
        JsonNode search = readJson(loader.postJson(searchUrl, Map.of(), csrf, session).body());
        JsonNode current = search.path("initData").path("DS_CURR_CSBE030").path(0);
        Map<String, String> params = Map.of(
                "campFg", current.path("campFg").asText(""),
                "tlsnYyyy", current.path("yyyy").asText(""),
                "tlsnShtm", current.path("shtmFg").asText(""),
                "stdNo", stdNo == null ? "" : stdNo.attr("value"));
        if (params.containsValue("")) {
            throw new PortalGradesUnavailableException("성적 조회 조건(학년도, 학기, 캠퍼스, 학번)을 찾지 못했습니다.");
        }
        String term = current.path("yyyy").asText() + "-" + current.path("shtmFgNm").asText();
        return TrinityGradesJson.parse(json, loader.postJson(gradesJsonUrl, params, csrf, session).body(), term,
                codeNames(search.path("codeMap").path("DS_POBT_FG")));
    }

    private JsonNode readJson(String body) {
        try {
            return json.readTree(body == null ? "" : body);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new PortalGradesUnavailableException("성적 조회 조건 JSON을 읽지 못했습니다.");
        }
    }

    /** 코드 목록({@code cdNo}, {@code data})을 코드→이름으로. 이수구분 코드(예: 44)를 이름으로 바꾸는 데 사용 */
    private static Map<String, String> codeNames(JsonNode codes) {
        Map<String, String> names = new HashMap<>();
        codes.forEach(code -> names.put(code.path("cdNo").asText(), code.path("data").asText()));
        return names;
    }
}

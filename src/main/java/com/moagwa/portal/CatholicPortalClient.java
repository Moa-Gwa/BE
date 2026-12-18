package com.moagwa.portal;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 가톨릭대 통합인증(SSO) 로그인과 로그인 뒤 화면 조회를 담당하는 클라이언트.
 *
 * <p>{@link PortalAuthClient}와 {@link PortalPageLoader} 두 인터페이스의 구현체. 서비스는 로그인만,
 * 성적 조회 구현체는 화면 조회만 필요로 하므로 인터페이스를 분리해 각자 필요한 메서드에만 의존(ISP).
 *
 * <p>로그인 화면({@code /sso/jsp/sso/ip/login_form.jsp})의 폼은 hidden 값(samlRequest·relayState·token·
 * returnPage·mobileAgentType·userAgent·userAgentIp)과 아이디·비밀번호를 {@code /sso/processAuthnResponse.do}로
 * POST하는 구조. hidden 값은 화면이 준 값을 그대로 되돌려야 하므로 매 요청마다 로그인 화면을 먼저 읽어 폼에서 추출.
 *
 * <p>실패 시 서버는 로그인 화면을 다시 반환하고, 실패 횟수 초과 시 {@code loginFailCntOver} 표시를 덧붙임.
 * 잠금 상태에서 재시도하면 학교 계정이 잠기므로 {@link PortalAuthException.Reason#LOCKED}로 구분해 자동 확인 중단.
 */
@Slf4j
@Component
public class CatholicPortalClient implements PortalAuthClient, PortalPageLoader {

    /** 통합인증 로그인 화면. 변경 시 moagwa.portal.login-url로 대체 */
    static final String DEFAULT_LOGIN_URL = "https://uportal.catholic.ac.kr/sso/jsp/sso/ip/login_form.jsp";
    /** 로그인 폼 수신 주소 */
    static final String DEFAULT_LOGIN_ACTION_URL = "https://uportal.catholic.ac.kr/sso/processAuthnResponse.do";

    // 로그인 뒤 사용하는 트리니티(포털) 주소. 주소 변경 시 moagwa.portal.* 설정으로 대체
    /** 금학기 성적조회(성심) 화면 — 제목 "개인성적조회(수강자료) 확정전" */
    public static final String GRADES_PAGE_URL =
            "https://uportal.catholic.ac.kr/stw/scsr/ssco/sscoSemesterGradesInq.do";
    /** 성적조회 조건(학년도·학기·학번) JSON */
    public static final String SEARCH_CONDITION_URL =
            "https://uportal.catholic.ac.kr/stw/scsr/ssco/findSemtGrdSearchData.json";
    /** 금학기 성적 목록 JSON. 성적 표의 원본 데이터 */
    public static final String GRADES_JSON_URL =
            "https://uportal.catholic.ac.kr/stw/scsr/ssco/findSninLectureScore.json";
    /**
     * 로그인 사용자 정보 JSON(이름, 학번). 로그인 성공 확인에 사용(로그인하지 않으면 403).
     * 개인정보이므로 저장, 로그 기록 금지.
     */
    public static final String USER_INFO_URL =
            "https://uportal.catholic.ac.kr/stw/main/menu/findComUser.json";

    private static final String DEFAULT_RELAY_STATE = "https://uportal.catholic.ac.kr";
    private static final String LOGIN_FORM_ID = "IdentityProviderForm";
    /** SSO가 브라우저에 자동 제출시키는 SAML 폼의 입력 이름 */
    private static final String SAML_INPUT = "input[name~=(?i)^saml(response|request)$]";
    /** SAML 폼 자동 제출 최대 횟수(무한 반복 방지) */
    private static final int MAX_SAML_HOPS = 5;
    /** 실패 횟수 초과(잠금) 표시 */
    private static final String LOCKED_MARKER = "loginFailCntOver";

    private final PortalHttpClient http;
    private final String loginUrl;
    private final String loginActionUrl;
    private final String userInfoUrl;
    /** CSRF 토큰을 주는 트리니티 화면(성적 화면 재사용) */
    private final String tokenPageUrl;

    CatholicPortalClient(PortalHttpClient http,
                        @Value("${moagwa.portal.login-url:" + DEFAULT_LOGIN_URL + "}") String loginUrl,
                        @Value("${moagwa.portal.login-action-url:" + DEFAULT_LOGIN_ACTION_URL + "}") String loginActionUrl,
                        @Value("${moagwa.portal.user-info-url:" + USER_INFO_URL + "}") String userInfoUrl,
                        @Value("${moagwa.portal.grades-url:" + GRADES_PAGE_URL + "}") String tokenPageUrl) {
        this.http = http;
        this.loginUrl = loginUrl;
        this.loginActionUrl = loginActionUrl;
        this.userInfoUrl = userInfoUrl;
        this.tokenPageUrl = tokenPageUrl;
    }

    /**
     * 아이디·비밀번호 로그인 후 세션 쿠키를 담은 세션 반환.
     *
     * @throws PortalAuthException        자격 증명 불일치 또는 실패 횟수 초과로 잠김
     * @throws PortalUnreachableException 포털 무응답 또는 로그인 화면 구조 변경
     */
    @Override
    public PortalSession login(String portalId, String portalPassword) {
        PortalCookieJar jar = new PortalCookieJar();
        PortalHttpClient.Page loginPage = http.get(loginUrl, jar);
        Map<String, String> form = hiddenFormFields(loginPage.body());
        if (form == null) {
            // 점검 페이지 등 로그인 화면이 아닌 응답에는 자격 증명을 보내지 않음(실패 횟수 누적 방지)
            throw new PortalUnreachableException("포털 로그인 화면을 읽지 못했습니다. 잠시 후 다시 시도해 주세요.");
        }

        form.put("userId", portalId);
        form.put("password", portalPassword);
        PortalHttpClient.Page result = submitSamlForms(http.postForm(loginActionUrl, form, jar), jar);

        if (isLoginForm(result.body())) {
            if (isLocked(result)) {
                log.info("포털 로그인 실패 횟수 초과(계정 잠김) - 자동 확인 중단");
                throw new PortalAuthException(PortalAuthException.Reason.LOCKED,
                        "로그인 실패 횟수가 넘어 포털 계정이 잠겼어요. 포털에서 잠금을 푼 뒤 다시 연동해 주세요.");
            }
            log.info("포털 로그인 거부(아이디 또는 비밀번호 불일치)");
            throw new PortalAuthException(PortalAuthException.Reason.INVALID_CREDENTIALS,
                    "포털 아이디 또는 비밀번호가 맞지 않아요. 확인 후 다시 시도해 주세요.");
        }
        if (result.status() >= 500) {
            throw new PortalUnreachableException("포털이 오류를 돌려줬습니다(" + result.status() + ").");
        }
        // 틀린 비밀번호에 로그인 화면이 아닌 오류 화면(404 등)이 오기도 하므로, 로그인한 사람만 읽을 수 있는
        // 사용자 정보에 입력한 아이디가 있을 때만 성공으로 봄. 사용자 정보는 화면 스크립트처럼
        // 화면의 CSRF 토큰을 붙인 POST로만 응답(GET은 거부)
        PortalHttpClient.Page tokenPage = submitSamlForms(http.get(tokenPageUrl, jar), jar);
        String csrf = csrfToken(tokenPage.body());
        PortalHttpClient.Page me = csrf == null ? tokenPage : http.postAjax(userInfoUrl, Map.of(), csrf, jar);
        if (me.status() >= 500) {
            throw new PortalUnreachableException("포털 사용자 정보를 읽지 못했습니다(" + me.status() + ").");
        }
        // 토큰이 없으면 로그인 전 화면이므로 사용자 정보를 읽지 않은 것으로 봄
        if (csrf == null || !me.ok()
                || !me.body().toLowerCase(Locale.ROOT).contains(portalId.toLowerCase(Locale.ROOT))) {
            // 응답 모양(경로, 폼, 항목 이름)만 기록. 값은 개인정보일 수 있어 남기지 않음
            log.info("포털 로그인 거부(로그인 뒤 사용자 정보 확인 실패). 로그인 응답 {} / 토큰 화면 {} / 사용자 정보 응답 {}",
                    shape(result), shape(tokenPage), csrf == null ? "-" : shape(me));
            throw new PortalAuthException(PortalAuthException.Reason.INVALID_CREDENTIALS,
                    "포털 아이디 또는 비밀번호가 맞지 않아요. 확인 후 다시 시도해 주세요.");
        }
        log.info("포털 로그인 성공");
        return new PortalSession(jar);
    }

    /** 로그인 세션 기반 화면 조회. 성적 조회 구현체가 사용 */
    @Override
    public PortalHttpClient.Page get(String url, PortalSession session) {
        PortalHttpClient.Page page = submitSamlForms(http.get(url, session.cookies()), session.cookies());
        if (!page.ok()) {
            throw new PortalUnreachableException("포털 화면을 읽지 못했습니다(" + page.status() + ").");
        }
        if (isLoginForm(page.body())) {
            // 세션 만료 또는 권한 없는 화면. 재로그인 필요
            throw new PortalAuthException(PortalAuthException.Reason.UNEXPECTED_PAGE,
                    "포털 세션이 만료되었습니다. 다시 연동해 주세요.");
        }
        return page;
    }

    /** 로그인 세션으로 JSON 요청. 화면에서 읽은 CSRF 토큰 필요 */
    @Override
    public PortalHttpClient.Page postJson(String url, Map<String, String> fields, String csrfToken,
                                          PortalSession session) {
        PortalHttpClient.Page page = http.postAjax(url, fields, csrfToken, session.cookies());
        if (page.status() == 403 || isLoginForm(page.body())) {
            throw new PortalAuthException(PortalAuthException.Reason.UNEXPECTED_PAGE,
                    "포털 세션이 만료되었습니다. 다시 연동해 주세요.");
        }
        if (!page.ok()) {
            throw new PortalUnreachableException("포털 화면을 읽지 못했습니다(" + page.status() + ").");
        }
        return page;
    }

    /** 트리니티 화면의 CSRF 토큰({@code <meta name="_csrf">}). 없으면 null */
    static String csrfToken(String html) {
        Element meta = Jsoup.parse(html == null ? "" : html).selectFirst("meta[name=_csrf]");
        return meta == null || meta.attr("content").isBlank() ? null : meta.attr("content");
    }

    /**
     * 로그인 화면 폼의 hidden 입력값을 이름→값으로 추출. 로그인 화면이 아니면 null.
     * 아이디·비밀번호 칸은 여기서 채우지 않음.
     */
    static Map<String, String> hiddenFormFields(String html) {
        Document doc = Jsoup.parse(html == null ? "" : html);
        // 실제 로그인 화면에는 같은 이름의 form 태그가 둘(하나는 빈 태그)이므로 비밀번호 칸이 있는 폼 선택
        Element form = null;
        for (Element candidate : doc.select("form")) {
            if (candidate.selectFirst("input[type=password]") != null) {
                form = candidate;
                break;
            }
        }
        if (form == null) {
            form = doc.selectFirst("form#" + LOGIN_FORM_ID + ", form[name=" + LOGIN_FORM_ID + "]");
        }
        if (form == null) {
            return null;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        for (Element input : form.select("input[name]")) {
            String name = input.attr("name");
            if ("userId".equalsIgnoreCase(name) || "password".equalsIgnoreCase(name)) {
                continue;
            }
            fields.put(name, input.attr("value"));
        }
        fields.putIfAbsent("relayState", DEFAULT_RELAY_STATE);
        return fields;
    }

    /**
     * SSO 중간 화면의 SAML 폼을 대신 제출. 브라우저는 이 폼을 JavaScript로 바로 제출해 다음 화면으로 넘어가지만
     * 서버의 HTTP 요청은 스크립트를 실행하지 않으므로, 폼이 없어질 때까지 같은 값으로 직접 POST
     */
    private PortalHttpClient.Page submitSamlForms(PortalHttpClient.Page page, PortalCookieJar jar) {
        for (int hop = 0; hop < MAX_SAML_HOPS; hop++) {
            Document doc = Jsoup.parse(page.body(), page.url() == null ? "" : page.url());
            Element form = doc.select("form").stream()
                    // 로그인 화면에도 빈 samlRequest 칸이 있으므로 비밀번호 칸이 있는 폼은 제외
                    .filter(candidate -> candidate.selectFirst(SAML_INPUT) != null
                            && candidate.selectFirst("input[type=password]") == null)
                    .findFirst().orElse(null);
            if (form == null) {
                return page;
            }
            String action = form.absUrl("action");
            Map<String, String> fields = new LinkedHashMap<>();
            for (Element input : form.select("input[name]")) {
                fields.put(input.attr("name"), input.attr("value"));
            }
            page = http.postForm(action.isBlank() ? page.url() : action, fields, jar);
        }
        return page;
    }

    /** 진단용 응답 모양: 상태, 경로(쿼리 제외), 폼 주소와 입력 이름, JSON 키. 값은 포함하지 않음 */
    static String shape(PortalHttpClient.Page page) {
        String path;
        try {
            path = page.url() == null ? "" : URI.create(page.url()).getPath();
        } catch (IllegalArgumentException e) {
            path = "?";
        }
        String body = page.body() == null ? "" : page.body();
        Document doc = Jsoup.parse(body);
        List<String> forms = doc.select("form").stream()
                .map(form -> form.attr("action").replaceAll("\\?.*", "") + form.select("input[name]").eachAttr("name"))
                .toList();
        List<String> keys = java.util.regex.Pattern.compile("\"([A-Za-z_][A-Za-z0-9_]*)\"\\s*:").matcher(body)
                .results().map(match -> match.group(1)).distinct().limit(20).toList();
        return page.status() + " " + path + " title=" + doc.title().trim() + " forms=" + forms + " jsonKeys=" + keys
                + " length=" + body.length();
    }

    /** 응답이 로그인 화면(비밀번호 입력 칸이 있는 폼)인지 판별 */
    static boolean isLoginForm(String html) {
        if (html == null || html.isBlank()) {
            return false;
        }
        String lower = html.toLowerCase(Locale.ROOT);
        boolean form = lower.contains("id='" + LOGIN_FORM_ID.toLowerCase(Locale.ROOT) + "'")
                || lower.contains("id=\"" + LOGIN_FORM_ID.toLowerCase(Locale.ROOT) + "\"")
                || lower.contains("name=\"" + LOGIN_FORM_ID.toLowerCase(Locale.ROOT) + "\"");
        return form && (lower.contains("type=\"password\"") || lower.contains("type='password'"));
    }

    private static boolean isLocked(PortalHttpClient.Page page) {
        String url = page.url() == null ? "" : page.url();
        return url.contains(LOCKED_MARKER) || page.body().contains(LOCKED_MARKER)
                || page.body().contains("실패 횟수");
    }
}

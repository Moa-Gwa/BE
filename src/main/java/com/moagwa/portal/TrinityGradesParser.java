package com.moagwa.portal;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/**
 * 트리니티 {@code 금학기 성적조회(성심)} 화면(개인성적조회(수강자료) 확정전)의 표를 {@link PortalGrades}로 바꾼다.
 *
 * <p>화면의 성적 표는 다음 열로 되어 있다(순서·일부 열은 학기·교정에 따라 달라질 수 있어 이름으로 찾는다):
 * 교과목번호 · 과목명 · 이수구분 · 학점 · 성적 · 점수 · 재수강년도 · 재수강 과목번호 · 평가여부 · 담당교수.
 * 성적 미공개 과목은 성적·점수가 {@code 비공개}, 평가여부가 {@code 미평가}·{@code 평가제외} 등으로 표시.
 *
 * <p><b>남은 작업:</b> 실제 화면에서 이 표를 감싼 요소 이름이나, 표가 아니라 스크립트로 그려지는 경우의 JSON 요청을
 * 확인 단계. 표 구조가 예시와 같으면 이 파서 그대로 동작.
 */
final class TrinityGradesParser {

    // TODO(트리니티 성적조회): 실제 화면 머리글을 확인해 아래 키워드를 맞춘다(현재 값은 금학기 성적조회(성심) 기준)
    private static final String[] COURSE_CODE_KEYS = {"교과목번호", "과목번호", "학수번호", "과목코드"};
    private static final String[] COURSE_NAME_KEYS = {"교과목명", "과목명"};
    private static final String[] SECTION_KEYS = {"분반"};
    private static final String[] CATEGORY_KEYS = {"이수구분"};
    private static final String[] CREDITS_KEYS = {"학점"};
    private static final String[] GRADE_KEYS = {"성적", "등급"};
    private static final String[] SCORE_KEYS = {"점수"};
    private static final String[] EVALUATION_KEYS = {"평가여부", "평가"};
    private static final String[] PROFESSOR_KEYS = {"담당교수"};
    private static final String[] TERM_KEYS = {"학년도", "학기"};
    /**
     * 재수강 정보는 성적이 아니라 이력이라, 같은 성적이면 해시가 그대로여야 알림이 가지 않는다.
     * 열 탐색 시 재수강 과목번호를 과목번호로 오인하지 않도록 우선 분리.
     */
    private static final String RETAKE = "재수강";
    private static final String[] SUMMARY_MARKERS = {"합계", "총계", "소계", "신청학점", "취득학점", "평점평균"};
    private static final Pattern YEAR = Pattern.compile("(20\\d{2})");
    private static final Pattern SEMESTER = Pattern.compile("([1-4])\\s*학기");

    private TrinityGradesParser() {
    }

    static PortalGrades parse(String html) {
        Document doc = Jsoup.parse(html == null ? "" : html);
        String term = termOf(doc);
        List<PortalGrades.Grade> grades = new ArrayList<>();
        for (Element table : doc.select("table")) {
            List<Element> rows = table.select("tr");
            if (rows.size() < 2) {
                continue;
            }
            Columns columns = Columns.of(rows.get(0));
            if (columns == null) {
                continue;
            }
            for (int i = 1; i < rows.size(); i++) {
                PortalGrades.Grade grade = columns.read(rows.get(i), term);
                if (grade != null) {
                    grades.add(grade);
                }
            }
        }
        if (grades.isEmpty()) {
            throw new PortalGradesUnavailableException(
                    "성적 표를 찾지 못했습니다. 트리니티 성적 화면 주소와 표 구조를 확인해 주세요.");
        }
        return new PortalGrades(grades);
    }

    /**
     * 화면 위쪽 조건(교정구분·학년도·학기)에서 이수 학기를 읽는다. 표 안에 학기 열이 없을 때 과목마다 붙일 이름으로 쓴다.
     * 읽지 못하면 null(성적 비교에는 영향이 없고, 화면에 학기가 비어 보일 뿐이다).
     */
    static String termOf(Document doc) {
        String year = selectedValue(doc, YEAR);
        String semester = selectedValue(doc, SEMESTER);
        if (year == null && semester == null) {
            return null;
        }
        if (year == null) {
            return semester + "학기";
        }
        return semester == null ? year : year + "-" + semester + "학기";
    }

    private static String selectedValue(Document doc, Pattern pattern) {
        for (Element element : doc.select("option[selected], input[type=hidden], input[type=text]")) {
            // 화면에 따라 고른 값이 글자로 보이기도 하고 value 속성에 들어 있기도 해서 둘 다 본다
            for (String candidate : new String[] {element.text(), element.attr("value")}) {
                if (candidate == null || candidate.isBlank()) {
                    continue;
                }
                Matcher matcher = pattern.matcher(candidate);
                if (matcher.find()) {
                    return matcher.group(1);
                }
            }
        }
        return null;
    }

    /** 머리글에서 열 위치를 찾은 결과. -1은 그 열이 없는 화면 */
    private record Columns(int code, int name, int section, int category, int credits, int grade, int score,
                           int evaluation, int professor, int retakeYear, int retakeCourse, int term) {

        static Columns of(Element headerRow) {
            int code = -1;
            int name = -1;
            int section = -1;
            int category = -1;
            int credits = -1;
            int grade = -1;
            int score = -1;
            int evaluation = -1;
            int professor = -1;
            int retakeYear = -1;
            int retakeCourse = -1;
            int term = -1;
            List<Element> cells = headerRow.select("th, td");
            for (int i = 0; i < cells.size(); i++) {
                String text = normalize(cells.get(i).text());
                if (text.isEmpty()) {
                    continue;
                }
                if (text.contains(RETAKE + "년도")) {
                    retakeYear = i;
                } else if (text.contains(RETAKE)) {
                    retakeCourse = i;
                } else if (containsAny(text, TERM_KEYS)) {
                    term = i;
                } else if (containsAny(text, CATEGORY_KEYS)) {
                    category = i;
                } else if (containsAny(text, EVALUATION_KEYS)) {
                    evaluation = i;
                } else if (containsAny(text, PROFESSOR_KEYS)) {
                    professor = i;
                } else if (containsAny(text, COURSE_CODE_KEYS)) {
                    code = i;
                } else if (containsAny(text, COURSE_NAME_KEYS)) {
                    name = i;
                } else if (containsAny(text, SECTION_KEYS)) {
                    section = i;
                } else if (containsAny(text, SCORE_KEYS)) {
                    score = i;
                } else if (containsAny(text, CREDITS_KEYS)) {
                    credits = i;
                } else if (containsAny(text, GRADE_KEYS)) {
                    grade = i;
                }
            }
            // 과목명 미존재 시 성적 표 아님
            return name < 0 ? null : new Columns(code, name, section, category, credits, grade, score, evaluation,
                    professor, retakeYear, retakeCourse, term);
        }

        PortalGrades.Grade read(Element row, String pageTerm) {
            List<Element> cells = row.select("th, td");
            String courseName = cell(cells, name);
            if (courseName.isEmpty() || containsAny(courseName, SUMMARY_MARKERS)) {
                return null;
            }
            String rowTerm = cell(cells, term);
            return new PortalGrades.Grade(rowTerm.isEmpty() ? pageTerm : rowTerm,
                    cell(cells, code), courseName, cell(cells, section), cell(cells, category), cell(cells, credits),
                    cell(cells, grade), cell(cells, score), cell(cells, evaluation), cell(cells, professor),
                    cell(cells, retakeYear), cell(cells, retakeCourse));
        }

        private static String cell(List<Element> cells, int index) {
            if (index < 0 || index >= cells.size()) {
                return "";
            }
            return cells.get(index).text().replace('\u00a0', ' ').trim().replaceAll("\\s+", " ");
        }
    }

    private static String normalize(String text) {
        return text == null ? "" : text.replace('\u00a0', ' ').replaceAll("\\s+", "");
    }

    private static boolean containsAny(String text, String[] keys) {
        String normalized = text.toLowerCase(Locale.ROOT);
        for (String key : keys) {
            if (normalized.contains(key.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }
}

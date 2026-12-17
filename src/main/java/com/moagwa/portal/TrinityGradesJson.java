package com.moagwa.portal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 트리니티 성적 조회 JSON({@code findSninLectureScore.json})을 {@link PortalGrades}로 바꾼다.
 *
 * <p>화면이 표를 서버에서 JSON으로 받아 그리는 구조라, HTML 표가 아니라 이 응답을 읽는 쪽이 정확하다.
 * 응답의 키 이름은 화면마다 영문 약어(sbjtNo 등)와 한글(과목번호)이 섞일 수 있어, 아래 별칭 목록으로 찾는다.
 * 모르는 키 증가 시 별칭 추가만으로 대응.
 */
final class TrinityGradesJson {

    /** JSON 키 별칭. 비교할 때 공백·기호를 빼고 소문자로 맞춘다 */
    private static final Map<String, String[]> KEYS = Map.ofEntries(
            Map.entry("code", new String[] {"과목번호", "교과목번호", "sbjtNo", "sbjtCd", "subjNo", "courseCode",
                    "sbjtId", "sbjtNoStr"}),
            Map.entry("name", new String[] {"과목명", "교과목명", "sbjtNm", "subjNm", "courseName", "sbjtNmKor", "sbjtKorNm"}),
            Map.entry("section", new String[] {"분반", "dclssNo", "classNo", "sectNo", "division", "bnpn", "clssNo"}),
            Map.entry("category", new String[] {"이수구분", "cptnNm", "cptnDivNm", "isuPareNm", "gradeGbNm",
                    "cmpsjDivNm", "pobtFg"}),
            Map.entry("credits", new String[] {"학점", "crdt", "credit", "crdtCnt", "hakjom", "pntCnt"}),
            Map.entry("grade", new String[] {"성적", "grd", "grade", "gradeNm", "grdNm"}),
            Map.entry("score", new String[] {"점수", "scor", "score", "totalScore", "grdScor", "centesScor"}),
            Map.entry("retakeYear", new String[] {"재수강년도", "retakeYear", "reTakeYear", "rtkYear", "reTlsnYyyy"}),
            Map.entry("retakeCode", new String[] {"재수강과목번호", "retakeCourseCode", "reTakeSbjtNo", "rtkSbjtNo", "reTlsnSbjtNo"}),
            Map.entry("evaluation", new String[] {"평가여부", "evltn", "evalYn", "evltnYn", "assmntYn", "pyeYn", "estiYn"}),
            Map.entry("professor", new String[] {"담당교수", "profNm", "extcPrfsNm", "professor", "prfsNm", "respProfNm"}),
            Map.entry("year", new String[] {"학년도", "yy", "year", "syy"}),
            Map.entry("semester", new String[] {"학기", "smt", "term", "smtCd"}));

    /** 성적이 아니라 요약인 줄은 저장하지 않는다(요약이 바뀌어도 같은 성적이면 알리지 않게) */
    private static final String[] SUMMARY_MARKERS = {"합계", "총계", "소계", "신청학점", "취득학점", "평점평균"};

    private TrinityGradesJson() {
    }

    static PortalGrades parse(ObjectMapper mapper, String body) {
        return parse(mapper, body, null, Map.of());
    }

    /**
     * 학기가 없는 줄은 defaultTerm으로, 이수구분이 코드인 줄은 categoryNames로 이름을 채움
     * (트리니티 목록은 학기 없이 조회 조건의 학기만 담고, 이수구분은 코드로 줌)
     */
    static PortalGrades parse(ObjectMapper mapper, String body, String defaultTerm, Map<String, String> categoryNames) {
        JsonNode root = readTree(mapper, body);
        JsonNode rows = firstObjectArray(root);
        if (rows == null) {
            throw new PortalGradesUnavailableException("성적 JSON에서 목록을 찾지 못했습니다.");
        }
        List<PortalGrades.Grade> grades = new ArrayList<>();
        for (JsonNode row : rows) {
            if (!row.isObject()) {
                continue;
            }
            Map<String, String> values = values(row);
            String courseName = values.getOrDefault("name", "");
            if (courseName.isBlank() || containsSummaryMarker(courseName)) {
                continue;
            }
            String term = termOf(values);
            String category = values.get("category");
            grades.add(new PortalGrades.Grade(term == null ? defaultTerm : term, values.get("code"), courseName,
                    values.get("section"), category == null ? null : categoryNames.getOrDefault(category, category), values.get("credits"), values.get("grade"),
                    values.get("score"), values.get("evaluation"), values.get("professor"),
                    values.get("retakeYear"), values.get("retakeCode")));
        }
        if (grades.isEmpty()) {
            throw new PortalGradesUnavailableException("성적 JSON에 과목이 없습니다.");
        }
        return new PortalGrades(grades);
    }

    private static JsonNode readTree(ObjectMapper mapper, String body) {
        if (body == null || body.isBlank()) {
            throw new PortalGradesUnavailableException("성적 JSON 응답이 비어 있습니다.");
        }
        try {
            return mapper.readTree(body);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            // 로그인 화면(HTML)이 오는 경우가 여기로 온다
            throw new PortalGradesUnavailableException("성적 JSON을 읽지 못했습니다.");
        }
    }

    /** 응답이 목록을 한 겹 감싸기도 해서, 객체 안을 너비 우선으로 훑어 객체 배열을 찾는다 */
    static JsonNode firstObjectArray(JsonNode node) {
        if (node == null) {
            return null;
        }
        List<JsonNode> queue = new ArrayList<>();
        queue.add(node);
        while (!queue.isEmpty()) {
            JsonNode current = queue.remove(0);
            if (current.isArray()) {
                for (JsonNode element : current) {
                    if (element.isObject()) {
                        return current;
                    }
                }
            } else if (current.isObject()) {
                Iterator<JsonNode> children = current.elements();
                while (children.hasNext()) {
                    queue.add(children.next());
                }
            }
        }
        return null;
    }

    private static Map<String, String> values(JsonNode row) {
        Map<String, String> normalized = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = row.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            JsonNode value = field.getValue();
            if (value == null || value.isNull() || value.isContainerNode()) {
                continue;
            }
            normalized.putIfAbsent(normalize(field.getKey()), value.asText(""));
        }
        Map<String, String> found = new LinkedHashMap<>();
        KEYS.forEach((field, aliases) -> {
            for (String alias : aliases) {
                String value = normalized.get(normalize(alias));
                if (value != null && !value.isBlank()) {
                    found.put(field, value.trim().replaceAll("\\s+", " "));
                    return;
                }
            }
        });
        return found;
    }

    private static String termOf(Map<String, String> values) {
        String year = values.get("year");
        String semester = values.get("semester");
        if (year == null && semester == null) {
            return null;
        }
        String semesterNumber = semester == null ? null : semester.replaceAll("[^0-9]", "");
        if (year == null) {
            return semesterNumber == null ? semester : semesterNumber + "학기";
        }
        return semesterNumber == null || semesterNumber.isEmpty() ? year : year + "-" + semesterNumber + "학기";
    }

    private static boolean containsSummaryMarker(String text) {
        String normalized = text.replaceAll("\\s+", "");
        for (String marker : SUMMARY_MARKERS) {
            if (normalized.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    /** 키 비교용: 공백·밑줄·하이픈 같은 기호를 빼고 소문자로 */
    static String normalize(String key) {
        return key == null ? "" : key.replaceAll("[^0-9a-zA-Z가-힣]", "").toLowerCase(Locale.ROOT);
    }
}

package com.moagwa.portal;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 성적 목록의 저장(JSON) 형식 변환. DB 컬럼에 넣을 문자열과 다시 읽은 목록 사이의 변환만 담당(SRP).
 * 저장 순서는 학기·과목번호 기준 고정(동일 성적 → 동일 문자열 보장).
 */
@Component
public class PortalGradesCodec {

    private static final Comparator<PortalGrades.Grade> ORDER = Comparator
            .comparing((PortalGrades.Grade grade) -> nullSafe(grade.term()))
            .thenComparing(grade -> nullSafe(grade.courseCode()))
            .thenComparing(grade -> nullSafe(grade.courseName()))
            .thenComparing(grade -> nullSafe(grade.section()));

    private final ObjectMapper json;

    PortalGradesCodec(ObjectMapper json) {
        this.json = json;
    }

    public String encode(List<PortalGrades.Grade> items) {
        try {
            return json.writeValueAsString(items.stream().sorted(ORDER).toList());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("성적을 저장 형식으로 바꾸지 못했습니다.", e);
        }
    }

    /** 저장값이 없거나 깨졌으면 빈 목록. 저장 형식 오류로 알림이 멈추지 않게 함 */
    public List<PortalGrades.Grade> decode(String stored) {
        if (stored == null || stored.isBlank()) {
            return List.of();
        }
        try {
            return json.readValue(stored,
                    json.getTypeFactory().constructCollectionType(List.class, PortalGrades.Grade.class));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return List.of();
        }
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }
}

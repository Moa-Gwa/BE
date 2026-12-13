package com.moagwa.portal;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 성적 관련 값만으로 SHA-256 지문을 만들고, 이전 스냅샷과 비교하는 {@link GradeChangeDetector} 구현체.
 *
 * <p>지문 대상은 학기·과목번호·과목명·분반·학점·성적·점수. 담당교수·이수구분·재수강 정보·평가여부는 빼서,
 * 성적과 무관한 값만 바뀐 경우 알림 미발생 보장.
 */
@Component
public class Sha256GradeChangeDetector implements GradeChangeDetector {

    private final ObjectMapper json;

    Sha256GradeChangeDetector(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public String fingerprint(PortalGrades grades) {
        List<GradedRow> rows = grades.items().stream().map(GradedRow::of).sorted(GradedRow.ORDER).toList();
        try {
            byte[] serialized = json.writeValueAsBytes(rows);
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha.digest(serialized));
        } catch (com.fasterxml.jackson.core.JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("성적 지문을 만들지 못했습니다.", e);
        }
    }

    @Override
    public Change detect(String previousFingerprint, List<PortalGrades.Grade> previousItems, PortalGrades next) {
        String fingerprint = fingerprint(next);
        if (fingerprint.equals(previousFingerprint)) {
            return new Change(Change.Kind.UNCHANGED, fingerprint, 0, 0);
        }
        long published = newlyPublished(previousItems, next.items());
        long added = added(previousItems, next.items());
        return new Change(previousFingerprint == null ? Change.Kind.FIRST : Change.Kind.CHANGED, fingerprint,
                published, added);
    }

    /** 지문에 넣는 값만 남긴 행. 필드 순서가 곧 직렬화 순서라 지문의 일부 */
    private record GradedRow(String term, String courseCode, String courseName, String section, String credits,
                             String grade, String score) {

        private static final Comparator<GradedRow> ORDER = Comparator
                .comparing((GradedRow row) -> nullSafe(row.term()))
                .thenComparing(row -> nullSafe(row.courseCode()))
                .thenComparing(row -> nullSafe(row.courseName()))
                .thenComparing(row -> nullSafe(row.section()))
                .thenComparing(row -> nullSafe(row.credits()))
                .thenComparing(row -> nullSafe(row.grade()))
                .thenComparing(row -> nullSafe(row.score()));

        static GradedRow of(PortalGrades.Grade grade) {
            return new GradedRow(grade.term(), grade.courseCode(), grade.courseName(), grade.section(),
                    grade.credits(), grade.grade(), grade.score());
        }
    }

    /** 이전에는 비공개였는데 이번에 공개된 과목 수. 이전에 없던 과목은 {@link #added}에서 셈 */
    private static long newlyPublished(List<PortalGrades.Grade> before, List<PortalGrades.Grade> now) {
        long count = 0;
        for (PortalGrades.Grade grade : now) {
            if (!grade.published()) {
                continue;
            }
            List<PortalGrades.Grade> same = before.stream().filter(old -> sameCourse(old, grade)).toList();
            if (!same.isEmpty() && same.stream().noneMatch(PortalGrades.Grade::published)) {
                count++;
            }
        }
        return count;
    }

    /** 이전 목록에 없던 과목 수. 같은 과목의 성적 변경은 세지 않음 */
    private static long added(List<PortalGrades.Grade> before, List<PortalGrades.Grade> now) {
        return now.stream().filter(grade -> before.stream().noneMatch(old -> sameCourse(old, grade))).count();
    }

    /** 같은 과목 판별: 과목번호가 있으면 번호+분반, 없으면 과목명+분반 */
    private static boolean sameCourse(PortalGrades.Grade a, PortalGrades.Grade b) {
        boolean bothHaveCode = a.courseCode() != null && !a.courseCode().isBlank()
                && b.courseCode() != null && !b.courseCode().isBlank();
        if (bothHaveCode) {
            return a.courseCode().equals(b.courseCode()) && nullSafe(a.section()).equals(nullSafe(b.section()));
        }
        return nullSafe(a.courseName()).equals(nullSafe(b.courseName()))
                && nullSafe(a.section()).equals(nullSafe(b.section()));
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }
}

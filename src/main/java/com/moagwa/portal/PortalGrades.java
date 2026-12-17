package com.moagwa.portal;

import java.util.List;

/**
 * 성적 한 벌을 표현하는 도메인 모델. 트리니티 성적조회 화면의 한 행이 {@link Grade} 하나.
 *
 * <p>성적 미공개 판단({@link Grade#published()})처럼 값 자체의 의미만 담고, 지문·직렬화·비교는 각각
 * {@link GradeChangeDetector}·{@link PortalGradesCodec}가 담당(SRP).
 */
public record PortalGrades(List<Grade> items) {

    /** 화면이 성적을 아직 공개하지 않았을 때 쓰는 표시 */
    public static final String HIDDEN = "비공개";

    /**
     * @param term             학년도·학기(예: 2026-2학기). 화면에서 읽지 못하면 null
     * @param courseCode       과목번호
     * @param courseName       과목명
     * @param section          분반
     * @param category         이수구분(전공필수 등)
     * @param credits          학점
     * @param grade            성적 등급. 미공개면 보통 {@link #HIDDEN}, 화면에 따라 "-"나 빈 값
     * @param score            점수. 미공개면 보통 {@link #HIDDEN}
     * @param evaluation       평가여부(평가완료·미평가·평가제외 등)
     * @param professor        담당교수
     * @param retakeYear       재수강년도
     * @param retakeCourseCode 재수강 과목번호
     */
    public record Grade(String term, String courseCode, String courseName, String section, String category,
                        String credits, String grade, String score, String evaluation, String professor,
                        String retakeYear, String retakeCourseCode) {

        /** 성적 공개 여부. 등급·점수 모두 미공개 표시(비공개·-·빈 값)면 false */
        public boolean published() {
            return published(grade) || published(score);
        }

        /** 등급이나 점수 중 하나라도 실제 값이면 공개된 것으로 판단 */
        static boolean published(String value) {
            if (value == null) {
                return false;
            }
            String normalized = value.replaceAll("\\s+", "");
            // 교육미이수: 학교 필수 교육을 마치지 않아 성적을 가린 상태(트리니티 표시)
            return !normalized.isEmpty() && !HIDDEN.equals(normalized) && !"-".equals(normalized)
                    && !"미공개".equals(normalized) && !"교육미이수".equals(normalized);
        }
    }

    public PortalGrades {
        items = items == null ? List.of() : List.copyOf(items);
    }
}

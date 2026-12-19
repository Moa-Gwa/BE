package com.moagwa.portal;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

/** 포털 연동 API의 요청·응답 모양 */
public final class PortalDto {

    private PortalDto() {
    }

    /** 포털 로그인 정보. 응답이나 로그에 다시 담지 않는다 */
    public record ConnectRequest(
            @NotBlank(message = "포털 아이디를 입력해 주세요.")
            @Size(max = 20, message = "포털 아이디는 20자 이하여야 합니다.") String portalId,
            @NotBlank(message = "포털 비밀번호를 입력해 주세요.")
            @Size(min = 3, max = 100, message = "포털 비밀번호를 확인해 주세요.") String portalPassword) {
    }

    /**
     * status: DISABLED(서버에 암호화 키가 없어 기능 꺼짐) / DISCONNECTED(연동 안 함) /
     * ACTIVE(연동됨) / AUTH_FAILED(로그인 실패로 자동 확인 중단)
     *
     * @param portalId     연동한 포털 아이디(가운데를 가린 값). 연동하지 않았으면 null
     * @param gradeCount   마지막으로 확인한 성적 건수
     * @param gradesEnabled 성적 자동 확인(수집)까지 켜져 있는지. false면 로그인만 확인하고 알림은 보내지 않는다
     * @param newConnectionPaused 신규 트리니티 연동 일시 중단 여부. true면 연동·재연동을 받지 않고 기존 연동의 조회·해제만 허용
     */
    public record Status(String status, String portalId, Instant lastCheckedAt, Instant connectedAt,
                         int gradeCount, boolean gradesEnabled, boolean newConnectionPaused, String message) {
    }

    /**
     * 성적 한 과목. 성적이 아직 공개되지 않았으면 grade·score가 "비공개"이고 published가 false다.
     * 화면은 published가 false일 때 "성적 미공개" 배지를 보여 준다.
     */
    public record GradeItem(String term, String courseCode, String courseName, String section, String category,
                            String credits, String grade, String score, String evaluation, String professor,
                            boolean published) {
    }

    public record Grades(List<GradeItem> items, Instant checkedAt) {
    }
}

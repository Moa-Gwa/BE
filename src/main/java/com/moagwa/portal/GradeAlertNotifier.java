package com.moagwa.portal;

/**
 * 성적 변동 알림 발송. 서비스는 이 인터페이스에만 의존하고, 실제 발송 수단(푸시·알림센터·메일)은 구현체가 담당.
 */
public interface GradeAlertNotifier {

    /** 비공개였던 성적이 공개된 경우 */
    void published(long userId, long courseCount);

    /** 이전에 없던 과목이 생긴 경우 */
    void added(long userId, long courseCount);

    /** 성적·점수가 바뀐 경우 */
    void changed(long userId);

    /** 다시 연동이 필요한 경우(비밀번호 변경·로그인 거부) */
    void reconnect(long userId);
}

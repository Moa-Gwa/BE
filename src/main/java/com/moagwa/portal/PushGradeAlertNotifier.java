package com.moagwa.portal;

import com.moagwa.notification.PushRequested;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 기존 모아과 푸시(FCM)로 성적 알림을 보내는 {@link GradeAlertNotifier} 구현체.
 * 푸시 요청은 커밋 이후 {@code PushSender}가 발송하므로, 알림 실패가 성적 저장을 되돌리지 않음.
 */
@Component
public class PushGradeAlertNotifier implements GradeAlertNotifier {

    private static final String TITLE = "모아과 성적 알림";
    private static final String URL = "/my";

    private final ApplicationEventPublisher events;

    PushGradeAlertNotifier(ApplicationEventPublisher events) {
        this.events = events;
    }

    @Override
    public void published(long userId, long courseCount) {
        send(userId, "성적이 공개됐어요. " + courseCount + "과목 성적을 확인해 보세요.");
    }

    @Override
    public void added(long userId, long courseCount) {
        send(userId, "새로 입력된 성적이 " + courseCount + "건 있어요. 내 정보에서 확인해 보세요.");
    }

    @Override
    public void changed(long userId) {
        send(userId, "성적이 바뀌었어요. 내 정보에서 확인해 보세요.");
    }

    @Override
    public void reconnect(long userId) {
        send(userId, "포털에 다시 로그인하지 못했어요. 비밀번호를 확인한 뒤 다시 연동해 주세요.");
    }

    private void send(long userId, String body) {
        events.publishEvent(new PushRequested(List.of(userId), TITLE, body, URL));
    }
}

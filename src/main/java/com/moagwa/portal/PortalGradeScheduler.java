package com.moagwa.portal;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 주기적인 포털 성적 확인 트리거. 확인 주기 기본 1시간, 시작 지연 2분.
 * 포털 부담을 줄이기 위해 계정을 나눠 순서대로 확인하는 일은 {@link PortalGradeSync}가 담당.
 */
@Component
@RequiredArgsConstructor
class PortalGradeScheduler {

    private final PortalGradeSync sync;

    @Scheduled(fixedDelayString = "${moagwa.portal.check-interval:PT1H}",
            initialDelayString = "${moagwa.portal.initial-delay:PT2M}")
    void tick() {
        sync.checkAll();
    }
}

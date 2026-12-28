package com.moagwa.portal;

import java.time.Clock;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 주기적인 포털 성적 확인 트리거. 확인 주기 기본 1시간, 시작 지연 2분.
 * 포털 부담을 줄이기 위해 계정을 나눠 순서대로 확인하는 일은 {@link PortalGradeSync}가 담당.
 * 확인이 끝나면 로그인 거부 뒤 보관 기간이 지난 연동의 계정 정보와 성적도 삭제.
 */
@Slf4j
@Component
class PortalGradeScheduler {

    private final PortalGradeSync sync;
    private final PortalConnectionStore store;
    private final Clock clock;
    /** 자동 확인이 중단된 연동의 아이디와 성적 보관 기간(비밀번호는 로그인 거부 즉시 삭제). 값의 근거는 docs/portal-grade-alert.md */
    private final Duration authFailedRetention;

    PortalGradeScheduler(PortalGradeSync sync, PortalConnectionStore store, Clock clock,
                         @Value("${moagwa.portal.auth-failed-retention:P30D}") Duration authFailedRetention) {
        this.sync = sync;
        this.store = store;
        this.clock = clock;
        this.authFailedRetention = authFailedRetention;
    }

    @Scheduled(fixedDelayString = "${moagwa.portal.check-interval:PT1H}",
            initialDelayString = "${moagwa.portal.initial-delay:PT2M}")
    void tick() {
        sync.checkAll();
        int erased = store.eraseAuthFailed(clock.instant().minus(authFailedRetention));
        if (erased > 0) {
            log.info("포털 로그인 거부 뒤 보관 기간이 지난 계정 정보 삭제: {}건", erased);
        }
    }
}

package com.moagwa.portal;

import java.util.List;

/**
 * 성적 변경 판정 담당. 지문(해시) 계산과 이전 스냅샷 비교, 알림 판단에 필요한 값 산출.
 * 판정 규칙(무엇을 '성적'으로 볼지)은 구현체에 응집되고, 서비스는 결과만 사용.
 */
public interface GradeChangeDetector {

    /** 성적 관련 값만 모은 지문(해시). 담당교수·재수강 정보처럼 성적과 무관한 값은 제외 */
    String fingerprint(PortalGrades grades);

    /**
     * 이전 스냅샷과 비교한 결과.
     *
     * @param newlyPublished 이전에 비공개였는데 이번에 공개된 과목 수
     * @param added          이전에 없던 과목 수
     */
    Change detect(String previousFingerprint, List<PortalGrades.Grade> previousItems, PortalGrades next);

    record Change(Kind kind, String fingerprint, long newlyPublished, long added) {

        public enum Kind { FIRST, UNCHANGED, CHANGED }
    }
}

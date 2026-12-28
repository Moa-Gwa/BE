package com.moagwa.portal;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 포털 연동 정보 저장소. 서비스는 이 인터페이스에만 의존하고, 테이블 구조·SQL은 구현체가 담당(DIP).
 */
public interface PortalConnectionStore {

    /** 주기 확인 대상 상태 */
    String ACTIVE = "ACTIVE";
    /** 로그인 거부로 자동 확인을 멈춘 상태(계정 잠금 방지) */
    String AUTH_FAILED = "AUTH_FAILED";

    /** 저장된 연동 한 건. 암호문과 마지막 성적 스냅샷만 담고 평문은 담지 않음 */
    record PortalConnection(long userId, String encryptedPortalId, String encryptedPortalPw, String status,
                            String lastFingerprint, String lastGradesJson, Instant lastCheckedAt,
                            Instant createdAt) {

        /** 보관 기간이 지나 저장한 계정 정보를 지운 연동인지(비밀번호는 로그인 거부 즉시 지우므로 아이디로 판단) */
        boolean erased() {
            return encryptedPortalId.isEmpty();
        }
    }

    Optional<PortalConnection> find(long userId);

    /** 신규 연동 또는 재연동. ACTIVE로 초기화하고, 다른 포털 계정으로 바꾼 경우에만 이전 성적 기준점을 버림 */
    void save(long userId, String portalIdHash, String encryptedPortalId, String encryptedPortalPw, Instant now);

    /** 이 포털 아이디(검색용 해시)를 연동한 계정. 여러 개면 가장 최근에 연동한 계정 */
    Optional<Long> findUserIdByPortalIdHash(String portalIdHash);

    /** 연동 해제. 암호화한 자격 증명과 성적을 함께 삭제 */
    void delete(long userId);

    /** 로그인 거부 상태로 전환하고 비밀번호를 즉시 삭제. 아이디와 성적은 보관 기간 동안 유지 */
    void markAuthFailed(long userId, Instant now);

    /** 복호화 실패로 자동 확인 중단. 암호화 키 설정 실수일 수 있어 비밀번호 암호문도 보관 기간 동안 유지 */
    void markDecryptFailed(long userId, Instant now);

    /**
     * failedBefore 이전에 자동 확인이 중단된 뒤 그대로인 연동의 아이디, 비밀번호, 성적 삭제. 지운 건수 반환.
     * 행과 검색용 해시는 유지(신규 연동 중단 중에도 학생이 트리니티 로그인으로 복구할 수 있어야 함)
     */
    int eraseAuthFailed(Instant failedBefore);

    /** 성적 변화 없음. 확인 시각만 갱신 */
    void touchChecked(long userId, Instant now);

    /** 새 성적 저장. 지문과 목록, 확인 시각 갱신 */
    void updateGrades(long userId, String fingerprint, String gradesJson, Instant now);

    /** 주기 확인 대상. 오래 확인하지 않은 순서로 limit건 */
    List<PortalConnection> active(int limit);
}

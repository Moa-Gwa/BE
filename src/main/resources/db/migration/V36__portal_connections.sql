-- 가톨릭대 포털(통합인증) 계정 연동과 마지막으로 확인한 성적.
-- 포털 아이디·비밀번호는 AES-256-GCM 암호화 저장. 연동 해제·회원 탈퇴 시 행 단위 삭제.
-- status: ACTIVE(주기적 성적 확인) / AUTH_FAILED(로그인 실패로 자동 확인 중단 - 계정 잠금 방지)
CREATE TABLE portal_connections (
    user_id             BIGINT       PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    encrypted_portal_id TEXT         NOT NULL,
    encrypted_portal_pw TEXT         NOT NULL,
    last_grade_hash     VARCHAR(64),
    last_grades_json    TEXT,
    status              VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'AUTH_FAILED')),
    last_checked_at     TIMESTAMPTZ,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT now()
);

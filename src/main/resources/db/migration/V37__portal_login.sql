-- 트리니티 로그인: 포털 아이디로 연동 계정을 찾기 위한 검색용 해시(HMAC-SHA256, 암호화 키에서 파생한 별도 키).
-- 아이디 자체는 계속 암호문으로만 저장. 한 포털 아이디를 여러 계정이 연동할 수 있어 고유 제약은 두지 않음
ALTER TABLE portal_connections ADD COLUMN portal_id_hash VARCHAR(64);
CREATE INDEX idx_portal_connections_id_hash ON portal_connections (portal_id_hash);

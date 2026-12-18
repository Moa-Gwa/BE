-- 성적 지문을 암호화 저장(v1: + Base64, 약 130자)하므로 64자 제한 해제
ALTER TABLE portal_connections ALTER COLUMN last_grade_hash TYPE TEXT;

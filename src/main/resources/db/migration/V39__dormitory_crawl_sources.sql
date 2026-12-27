-- 기숙사 공지 수집처. 대학 종류 기관으로 두고, 게시판에 분류가 없어 관마다 기숙사 카테고리를 기본값으로 붙임.
-- 학생은 관심 카테고리에서 자기 관을 골라 피드로 받음. 게시판은 학교 공통 형식이라 기본 선택자 사용
ALTER TABLE crawl_sources ADD COLUMN default_category VARCHAR(30);

INSERT INTO categories (code, name, sort_order) VALUES
    ('DORM_STEPHEN', '스테파노/안드레아관', 11),
    ('DORM_FRANCIS', '프란치스코관', 12);

INSERT INTO organizations (name, type, college, is_verified) VALUES
    ('기숙사 스테파노관, 안드레아관', 'UNIVERSITY', '기숙사', TRUE),
    ('기숙사 프란치스코관', 'UNIVERSITY', '기숙사', TRUE);

INSERT INTO crawl_sources (code, organization_id, list_url, default_category, enabled)
SELECT v.code, o.id, v.list_url, v.category, TRUE FROM (VALUES
    ('dorm_stephen_notice', '기숙사 스테파노관, 안드레아관', 'https://dorm.catholic.ac.kr/dormitory/board/comm_notice.do', 'DORM_STEPHEN'),
    ('dorm_stephen_checkin', '기숙사 스테파노관, 안드레아관', 'https://dorm.catholic.ac.kr/dormitory/board/checkin-out_notice1.do', 'DORM_STEPHEN'),
    ('dorm_francis_notice', '기숙사 프란치스코관', 'https://dorm.catholic.ac.kr/dormitory/board/comm_notice3.do', 'DORM_FRANCIS'),
    ('dorm_francis_checkin', '기숙사 프란치스코관', 'https://dorm.catholic.ac.kr/dormitory/board/checkin-out_notice.do', 'DORM_FRANCIS')
) AS v(code, org_name, list_url, category) JOIN organizations o ON o.name = v.org_name;

-- 기숙사 공지 수집처. 대학 종류 기관으로 두어 학교 공지와 같이 관심 카테고리 기준으로 노출됨.
-- 게시판은 학교 공통 형식이라 기본 선택자 사용. 첫 수집은 알림 없이 저장(CrawlSource.isFirstCrawl)
INSERT INTO organizations (name, type, college, is_verified) VALUES
    ('기숙사 스테파노관, 안드레아관', 'UNIVERSITY', '기숙사', TRUE),
    ('기숙사 프란치스코관', 'UNIVERSITY', '기숙사', TRUE);

INSERT INTO crawl_sources (code, organization_id, list_url, enabled)
SELECT v.code, o.id, v.list_url, TRUE FROM (VALUES
    ('dorm_stephen_notice', '기숙사 스테파노관, 안드레아관', 'https://dorm.catholic.ac.kr/dormitory/board/comm_notice.do'),
    ('dorm_stephen_checkin', '기숙사 스테파노관, 안드레아관', 'https://dorm.catholic.ac.kr/dormitory/board/checkin-out_notice1.do'),
    ('dorm_francis_notice', '기숙사 프란치스코관', 'https://dorm.catholic.ac.kr/dormitory/board/comm_notice3.do'),
    ('dorm_francis_checkin', '기숙사 프란치스코관', 'https://dorm.catholic.ac.kr/dormitory/board/checkin-out_notice.do')
) AS v(code, org_name, list_url) JOIN organizations o ON o.name = v.org_name;

-- 카테고리 9개로 정리: 학사, 장학, 복지, 행사, 모집, 취창업, 스테파노/안드레아관, 프란치스코관, 기타
-- 간식, 제휴는 복지로, 학생회비는 기타로 합침. 기존 공지와 학생 관심 설정도 같이 옮김
CREATE TEMP TABLE category_merge (old_code VARCHAR(30), new_code VARCHAR(30)) ON COMMIT DROP;
INSERT INTO category_merge VALUES ('SNACK', 'WELFARE'), ('PARTNERSHIP', 'WELFARE'), ('STUDENT_FEE', 'ETC');

UPDATE crawled_notices n SET category = m.new_code FROM category_merge m WHERE n.category = m.old_code;

INSERT INTO notice_categories (notice_id, category_id)
SELECT nc.notice_id, nw.id
  FROM notice_categories nc
  JOIN categories o ON o.id = nc.category_id
  JOIN category_merge m ON m.old_code = o.code
  JOIN categories nw ON nw.code = m.new_code
ON CONFLICT DO NOTHING;
DELETE FROM notice_categories
 WHERE category_id IN (SELECT c.id FROM categories c JOIN category_merge m ON m.old_code = c.code);

INSERT INTO user_interests (user_id, kind, target_id)
SELECT ui.user_id, 'CATEGORY', nw.id
  FROM user_interests ui
  JOIN categories o ON o.id = ui.target_id
  JOIN category_merge m ON m.old_code = o.code
  JOIN categories nw ON nw.code = m.new_code
 WHERE ui.kind = 'CATEGORY'
ON CONFLICT DO NOTHING;
DELETE FROM user_interests
 WHERE kind = 'CATEGORY'
   AND target_id IN (SELECT c.id FROM categories c JOIN category_merge m ON m.old_code = c.code);

DELETE FROM categories WHERE code IN (SELECT old_code FROM category_merge);

UPDATE categories SET sort_order = v.sort_order
  FROM (VALUES ('ACADEMIC', 1), ('SCHOLARSHIP', 2), ('WELFARE', 3), ('EVENT', 4), ('RECRUIT', 5),
               ('CAREER', 6), ('DORM_STEPHEN', 7), ('DORM_FRANCIS', 8), ('ETC', 9)) AS v(code, sort_order)
 WHERE categories.code = v.code;

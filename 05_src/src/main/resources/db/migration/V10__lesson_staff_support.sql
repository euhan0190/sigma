-- =====================================================================
-- V10: 미리보기 화면 실제 연결 — 직원·수업·공지 보강 (03_design/04_screens/01_real-data-connection.md)
-- =====================================================================

-- 강사 담당 과목 (직원 목록·반 만들기의 강사 선택)
ALTER TABLE tenant_member ADD COLUMN subject text;

-- 반 대상 학년 (예: 중2)
ALTER TABLE class_group ADD COLUMN grade text;

-- 주간 시간표로 정규 회차를 만들 때 같은 반·같은 시각이 두 번 생기지 않도록
CREATE UNIQUE INDEX ux_lesson_regular_slot ON lesson (class_group_id, starts_at) WHERE type = 'REGULAR';

-- 공지 조회 수
ALTER TABLE notice ADD COLUMN view_count int NOT NULL DEFAULT 0;

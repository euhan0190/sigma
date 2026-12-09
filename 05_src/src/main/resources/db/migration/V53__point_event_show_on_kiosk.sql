-- =====================================================================
-- V53: 이벤트관리 '출결화면에 이벤트 현황 표시'
--  - point_event.show_on_kiosk : 출결 등록 앱 상단 'Event' 화면(기간·포인트별 선물·포인트 순위)에 이 이벤트를 보일지 (기본 N)
--    하원할 때 학생 본인 포인트를 보여 주는 show_on_checkout 과는 따로 정한다
-- =====================================================================
ALTER TABLE point_event ADD COLUMN show_on_kiosk boolean NOT NULL DEFAULT false;
COMMENT ON COLUMN point_event.show_on_kiosk IS '출결 등록 앱 Event 화면(기간·선물·포인트 순위)에 표시 (기본 N)';

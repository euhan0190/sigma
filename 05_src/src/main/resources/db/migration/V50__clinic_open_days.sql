-- =====================================================================
-- V50: 클리닉 신청 가능 시간을 날짜·시각별로 열지 않고 요일만 지정한다
--  - clinic_setting.open_days : 학부모가 신청할 수 있는 요일 (ISO 1=월 ~ 7=일)
--  - 그 요일의 시간 범위는 수업시간표(학생 개인 수업시간·반 시간표)의 그 요일 첫 시작 ~ 마지막 끝,
--    수업시간이 없으면 14:00~22:00. 학부모는 그 안에서 30분 단위로 신청한다
--  - clinic_slot(날짜·시각별 신청 가능 시간)은 더는 쓰지 않아 지운다
-- =====================================================================

ALTER TABLE clinic_setting
    ADD COLUMN open_days smallint[] NOT NULL DEFAULT '{}'
        CHECK (open_days <@ ARRAY[1,2,3,4,5,6,7]::smallint[]);
COMMENT ON COLUMN clinic_setting.open_days IS '학부모 포털에서 클리닉을 신청할 수 있는 요일 (ISO 1=월 ~ 7=일). 시간은 그 요일 수업시간표 범위에서 30분 단위';

DROP TABLE clinic_slot;

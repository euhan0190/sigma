-- =====================================================================
-- V52: 클리닉 신청 가능 시간을 요일별 시작~끝 시각으로 지정한다
--  - clinic_open_hour : 요일(ISO 1=월 ~ 7=일)마다 신청 가능 시간 from ~ to (30분 단위). 행이 있는 요일만 신청을 받는다
--  - V50 의 clinic_setting.open_days(요일만, 시간은 수업시간표 범위)를 대신한다. 지정돼 있던 요일은
--    그 요일 수업시간표의 첫 시작 ~ 마지막 끝(30분 단위로 넓힘, 수업이 없으면 14:00~22:00)으로 옮긴다
-- =====================================================================
CREATE TABLE clinic_open_hour (
    tenant_id    uuid NOT NULL REFERENCES tenant(id),
    day_of_week  smallint NOT NULL CHECK (day_of_week BETWEEN 1 AND 7),
    start_time   time NOT NULL,
    end_time     time NOT NULL,
    PRIMARY KEY (tenant_id, day_of_week),
    CHECK (end_time > start_time),
    CHECK (extract(minute FROM start_time)::int % 30 = 0 AND extract(second FROM start_time) = 0),
    CHECK (extract(minute FROM end_time)::int % 30 = 0 AND extract(second FROM end_time) = 0)
);
COMMENT ON TABLE clinic_open_hour IS '클리닉 신청 가능 시간 (요일별 from ~ to, 30분 단위). 행이 있는 요일만 학부모가 신청한다';

ALTER TABLE clinic_open_hour ENABLE ROW LEVEL SECURITY;
ALTER TABLE clinic_open_hour FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON clinic_open_hour
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

-- 옮기기 (FORCE RLS 라 잠시 푼다)
ALTER TABLE clinic_setting NO FORCE ROW LEVEL SECURITY;
ALTER TABLE student_schedule NO FORCE ROW LEVEL SECURITY;
ALTER TABLE class_schedule NO FORCE ROW LEVEL SECURITY;
ALTER TABLE student NO FORCE ROW LEVEL SECURITY;
ALTER TABLE clinic_open_hour NO FORCE ROW LEVEL SECURITY;
INSERT INTO clinic_open_hour (tenant_id, day_of_week, start_time, end_time)
SELECT d.tenant_id, d.dow,
       coalesce(make_time(w.s / 60, w.s % 60, 0), '14:00'),
       coalesce(make_time(least(w.e, 23 * 60 + 30) / 60, least(w.e, 23 * 60 + 30) % 60, 0), '22:00')
  FROM (SELECT cs.tenant_id, unnest(cs.open_days)::int AS dow FROM clinic_setting cs) d
  LEFT JOIN LATERAL (
       SELECT (min(extract(epoch FROM x.s)::int / 60) / 30) * 30 AS s,
              ((max(extract(epoch FROM x.e)::int / 60) + 29) / 30) * 30 AS e
         FROM (SELECT ss.start_time s, ss.end_time e FROM student_schedule ss
                 JOIN student st ON st.id = ss.student_id AND st.status = 'ENROLLED'
                WHERE ss.tenant_id = d.tenant_id AND ss.day_of_week = d.dow
                  AND ss.valid_from <= current_date AND (ss.valid_to IS NULL OR ss.valid_to >= current_date)
               UNION ALL
               SELECT c.start_time, c.end_time FROM class_schedule c
                WHERE c.tenant_id = d.tenant_id AND c.day_of_week = d.dow
                  AND c.valid_from <= current_date AND (c.valid_to IS NULL OR c.valid_to >= current_date)) x
       ) w ON true;
ALTER TABLE clinic_setting FORCE ROW LEVEL SECURITY;
ALTER TABLE student_schedule FORCE ROW LEVEL SECURITY;
ALTER TABLE class_schedule FORCE ROW LEVEL SECURITY;
ALTER TABLE student FORCE ROW LEVEL SECURITY;
ALTER TABLE clinic_open_hour FORCE ROW LEVEL SECURITY;

ALTER TABLE clinic_setting DROP COLUMN open_days;

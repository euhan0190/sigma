-- =====================================================================
-- V46: 수업 관리 > 클리닉 (자습·보충 클리닉 신청)
--  - clinic_setting  : 학원별 설정 (포털 신청 열기, 책상 배치 크기, 확정 메시지)
--  - clinic_desk     : 책상 배치 (격자 칸 위치 + 책상 번호)
--  - clinic_slot     : 신청 가능 일자·시간 (1시간 단위)
--  - clinic_booking  : 신청 (학부모 포털 신청 또는 선생님 대신 신청). 확정하면 메시지를 보낸다
--  참석 여부는 저장하지 않고 등하원 기록(checkin_log)이 클리닉 시간과 겹치는지로 계산한다
-- =====================================================================

CREATE TABLE clinic_setting (
    tenant_id         uuid PRIMARY KEY REFERENCES tenant(id),
    portal_open       boolean NOT NULL DEFAULT false,
    grid_rows         int NOT NULL DEFAULT 3 CHECK (grid_rows BETWEEN 1 AND 20),
    grid_cols         int NOT NULL DEFAULT 3 CHECK (grid_cols BETWEEN 1 AND 20),
    notify_on_confirm boolean NOT NULL DEFAULT true,
    notify_target     text NOT NULL DEFAULT 'GUARDIAN' CHECK (notify_target IN ('GUARDIAN','STUDENT','BOTH')),
    confirm_content   text NOT NULL DEFAULT E'[#{학원명}] #{학생명} 학생 클리닉 신청이 확정되었습니다.\n#{일정}',
    notice            text,
    updated_at        timestamptz NOT NULL DEFAULT now()
);
COMMENT ON TABLE clinic_setting IS '클리닉 설정 (학원당 1행)';
COMMENT ON COLUMN clinic_setting.portal_open IS '학부모 포털에서 클리닉 신청 받기';
COMMENT ON COLUMN clinic_setting.confirm_content IS '확정 문자 본문. #{학생명} #{학원명} #{일정} #{날짜} #{시간} #{책상}';
COMMENT ON COLUMN clinic_setting.notice IS '포털 신청 화면에 보일 안내';

CREATE TABLE clinic_desk (
    id          uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id   uuid NOT NULL REFERENCES tenant(id),
    desk_no     int NOT NULL CHECK (desk_no BETWEEN 1 AND 999),
    grid_row    int NOT NULL CHECK (grid_row >= 0),
    grid_col    int NOT NULL CHECK (grid_col >= 0),
    active      boolean NOT NULL DEFAULT true,
    created_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    -- 배치를 한꺼번에 저장할 때 책상끼리 자리·번호를 바꿀 수 있게 커밋 시점에 검사한다
    UNIQUE (tenant_id, desk_no) DEFERRABLE INITIALLY DEFERRED,
    UNIQUE (tenant_id, grid_row, grid_col) DEFERRABLE INITIALLY DEFERRED
);
COMMENT ON TABLE clinic_desk IS '클리닉 책상 배치 (격자 칸 위치, 마우스로 옮긴다)';

CREATE TABLE clinic_slot (
    id          uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id   uuid NOT NULL REFERENCES tenant(id),
    slot_date   date NOT NULL,
    start_time  time NOT NULL,
    end_time    time NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, slot_date, start_time),
    CHECK (end_time > start_time)
);
COMMENT ON TABLE clinic_slot IS '클리닉 신청 가능 일자·시간 (1시간 단위)';

CREATE TABLE clinic_booking (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id       uuid NOT NULL REFERENCES tenant(id),
    student_id      uuid NOT NULL,
    desk_id         uuid,
    booking_date    date NOT NULL,
    start_time      time NOT NULL,
    end_time        time NOT NULL,
    status          text NOT NULL DEFAULT 'REQUESTED' CHECK (status IN ('REQUESTED','CONFIRMED','CANCELED')),
    source          text NOT NULL CHECK (source IN ('PORTAL','STAFF')),
    memo            text,
    requested_by    uuid,
    confirmed_by    uuid,
    confirmed_at    timestamptz,
    message_send_id uuid,
    canceled_at     timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    CHECK (end_time > start_time),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id),
    FOREIGN KEY (tenant_id, desk_id) REFERENCES clinic_desk(tenant_id, id) ON DELETE SET NULL (desk_id)
);
CREATE INDEX ix_clinic_booking_date ON clinic_booking (tenant_id, booking_date, start_time);
CREATE INDEX ix_clinic_booking_student ON clinic_booking (tenant_id, student_id, booking_date);
COMMENT ON TABLE clinic_booking IS '클리닉 신청. REQUESTED 신청(보호자가 고쳐 다시 신청 가능) → CONFIRMED 선생님 확정 / CANCELED 취소';
COMMENT ON COLUMN clinic_booking.requested_by IS '신청한 사용자 (보호자 계정 또는 직원)';

CREATE TRIGGER trg_clinic_booking_updated_at BEFORE UPDATE ON clinic_booking
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
CREATE TRIGGER trg_clinic_setting_updated_at BEFORE UPDATE ON clinic_setting
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['clinic_setting','clinic_desk','clinic_slot','clinic_booking'] LOOP
    EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format($p$CREATE POLICY tenant_isolation ON %I
        USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
        WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)$p$, t);
  END LOOP;
END $$;

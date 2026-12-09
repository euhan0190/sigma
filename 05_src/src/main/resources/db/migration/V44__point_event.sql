-- =====================================================================
-- V44: 학습 관리 > 이벤트관리 (포인트 이벤트)
--  - point_event          : 이벤트 (이름·기간·대상·하원 시 표시 여부)
--  - point_event_student  : 대상자 지정 (target = SELECTED 일 때)
--  - point_rule           : 포인트 부여 기준 (출결·과제는 기간 내 기록으로 자동 계산, 특별은 선생님이 직접 부여)
--  - point_reward         : 포인트 구간별 선물
--  - point_grant          : 특별 포인트 부여 내역
-- =====================================================================

CREATE TABLE point_event (
    id                uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id         uuid NOT NULL REFERENCES tenant(id),
    name              text NOT NULL,
    start_date        date NOT NULL,
    end_date          date NOT NULL,
    target            text NOT NULL DEFAULT 'ALL' CHECK (target IN ('ALL','SELECTED')),
    show_on_checkout  boolean NOT NULL DEFAULT false,
    memo              text,
    created_by        uuid,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    CHECK (end_date >= start_date)
);
COMMENT ON TABLE point_event IS '포인트 이벤트 (학습 관리 > 이벤트관리)';
COMMENT ON COLUMN point_event.target IS 'ALL 재원생 전체 / SELECTED 지정한 학생';
COMMENT ON COLUMN point_event.show_on_checkout IS '출결 등록 앱에서 하원 시 현재 포인트 표시 (기본 N)';

CREATE TABLE point_event_student (
    tenant_id   uuid NOT NULL REFERENCES tenant(id),
    event_id    uuid NOT NULL,
    student_id  uuid NOT NULL,
    PRIMARY KEY (event_id, student_id),
    FOREIGN KEY (tenant_id, event_id) REFERENCES point_event(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id)
);
CREATE INDEX ix_point_event_student_student ON point_event_student (tenant_id, student_id);

CREATE TABLE point_rule (
    id          uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id   uuid NOT NULL REFERENCES tenant(id),
    event_id    uuid NOT NULL,
    kind        text NOT NULL CHECK (kind IN ('ATTENDANCE','ASSIGNMENT','SPECIAL')),
    code        text,
    label       text NOT NULL,
    points      int NOT NULL CHECK (points BETWEEN -10000 AND 10000),
    sort_order  int NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, event_id) REFERENCES point_event(tenant_id, id) ON DELETE CASCADE,
    CHECK ((kind = 'SPECIAL') = (code IS NULL)),
    CHECK (kind <> 'ATTENDANCE' OR code IN ('PRESENT','LATE','EARLY_LEAVE','ABSENT','EXCUSED')),
    CHECK (kind <> 'ASSIGNMENT' OR code IN ('ASSIGNMENT_SUBMITTED','WORKSHEET_SUBMITTED'))
);
CREATE UNIQUE INDEX ux_point_rule_code ON point_rule (event_id, kind, code) WHERE code IS NOT NULL;
COMMENT ON TABLE point_rule IS '포인트 부여 기준. ATTENDANCE: 수업 출결 상태별, ASSIGNMENT: 과제·학습지 제출 1건당, SPECIAL: 선생님 임의 부여 항목(기본 점수)';

CREATE TABLE point_reward (
    id          uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id   uuid NOT NULL REFERENCES tenant(id),
    event_id    uuid NOT NULL,
    min_points  int NOT NULL,
    max_points  int,
    gift        text NOT NULL,
    FOREIGN KEY (tenant_id, event_id) REFERENCES point_event(tenant_id, id) ON DELETE CASCADE,
    CHECK (max_points IS NULL OR max_points >= min_points)
);
COMMENT ON TABLE point_reward IS '포인트 구간별 선물 (min_points 이상 ~ max_points 이하, max 비우면 이상)';

CREATE TABLE point_grant (
    id          uuid PRIMARY KEY DEFAULT uuidv7(),
    tenant_id   uuid NOT NULL REFERENCES tenant(id),
    event_id    uuid NOT NULL,
    student_id  uuid NOT NULL,
    rule_id     uuid,
    points      int NOT NULL CHECK (points BETWEEN -10000 AND 10000),
    reason      text NOT NULL,
    granted_by  uuid,
    granted_at  timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, event_id) REFERENCES point_event(tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id),
    FOREIGN KEY (tenant_id, rule_id) REFERENCES point_rule(tenant_id, id) ON DELETE SET NULL (rule_id)
);
CREATE INDEX ix_point_grant_event ON point_grant (tenant_id, event_id, student_id);
COMMENT ON TABLE point_grant IS '특별 포인트 부여 내역 (선생님이 임의로 부여)';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['point_event','point_event_student','point_rule','point_reward','point_grant'] LOOP
    EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format($p$CREATE POLICY tenant_isolation ON %I
        USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
        WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)$p$, t);
  END LOOP;
END $$;

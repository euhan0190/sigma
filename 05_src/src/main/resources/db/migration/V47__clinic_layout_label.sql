-- =====================================================================
-- V47: 클리닉 책상 배치에 텍스트 칸 추가 (선생님 책상·칠판·출입문 등)
--  - kind = DESK  : 신청 가능한 책상 (번호 필수)
--  - kind = LABEL : 배치 안내용 텍스트 (번호 없음, 신청 불가)
-- =====================================================================
ALTER TABLE clinic_desk ALTER COLUMN desk_no DROP NOT NULL;
ALTER TABLE clinic_desk
    ADD COLUMN kind  text NOT NULL DEFAULT 'DESK' CHECK (kind IN ('DESK','LABEL')),
    ADD COLUMN label text CHECK (label IS NULL OR char_length(label) BETWEEN 1 AND 20);
ALTER TABLE clinic_desk ADD CONSTRAINT ck_clinic_desk_kind
    CHECK ((kind = 'DESK' AND desk_no IS NOT NULL) OR (kind = 'LABEL' AND desk_no IS NULL AND label IS NOT NULL));
COMMENT ON COLUMN clinic_desk.kind IS 'DESK 신청 가능한 책상 / LABEL 배치 안내 텍스트 (선생님 책상·칠판·출입문 등, 신청 불가)';

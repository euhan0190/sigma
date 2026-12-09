-- =====================================================================
-- V41: 학생 주소·사진 (학생 등록·정보 수정)
--  - 주소: 한 줄 텍스트, 개인정보이므로 암호화해 저장 (PiiCipher)
--  - 사진: 화면에서 2:3 비율로 잘라 가로 최대 500px JPEG로 줄여 올린다. 학생 행 조회(select s.*)가 무거워지지 않게 별도 표에 둔다
-- =====================================================================

ALTER TABLE student ADD COLUMN address_enc bytea;
COMMENT ON COLUMN student.address_enc IS '학생 주소 (암호화, 한 줄)';

CREATE TABLE student_photo (
    tenant_id     uuid NOT NULL REFERENCES tenant(id),
    student_id    uuid PRIMARY KEY,
    content_type  text NOT NULL DEFAULT 'image/jpeg' CHECK (content_type IN ('image/jpeg')),
    content       bytea NOT NULL CHECK (octet_length(content) <= 1048576),
    width         int NOT NULL,
    height        int NOT NULL,
    updated_by    uuid,
    updated_at    timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, student_id) REFERENCES student(tenant_id, id) ON DELETE CASCADE
);
COMMENT ON TABLE student_photo IS '학생 사진 (2:3, 가로 최대 500px JPEG)';
ALTER TABLE student_photo ENABLE ROW LEVEL SECURITY;
ALTER TABLE student_photo FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON student_photo
    USING      (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

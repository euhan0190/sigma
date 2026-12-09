-- 퇴원 학생 삭제 시 수납 기록(청구서·결제·환불)은 남기고 학생 연결만 끊는다.
-- 학생이 지워진 청구서는 student_id 가 NULL 이 된다 (복합 FK (tenant_id, student_id) 는 MATCH SIMPLE 이라 NULL 허용).
ALTER TABLE invoice ALTER COLUMN student_id DROP NOT NULL;

-- DDL 검증 스크립트: 03_design/02_data-model/02_ddl-draft.sql 적용 후 실행
-- 실행: docker exec -i <컨테이너> psql -U postgres -q < 01_ddl-verify.sql
-- 주의: 시드 데이터를 넣으므로 빈 검증용 DB에서만 실행

\set ON_ERROR_STOP 0
\pset tuples_only on
\pset format unaligned

-- 구조 점검
SELECT 'tables=' || count(*) FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind IN ('r','p') AND NOT relispartition;
SELECT 'rls_tables=' || count(*) FROM pg_class WHERE relnamespace='public'::regnamespace AND relrowsecurity AND relforcerowsecurity;
SELECT 'tenant_tables_without_rls=' || coalesce(string_agg(c.relname, ','), '(none)')
  FROM pg_class c JOIN pg_attribute a ON a.attrelid=c.oid AND a.attname='tenant_id'
 WHERE c.relnamespace='public'::regnamespace AND c.relkind='r' AND NOT c.relrowsecurity;
SELECT 'updated_at_triggers=' || count(*) FROM pg_trigger WHERE tgname LIKE 'trg_%_updated_at';

-- 시드 (플랫폼 롤로 RLS 우회)
CREATE ROLE tester LOGIN;
GRANT sigma_platform, sigma_app TO tester;
SET ROLE sigma_platform;

INSERT INTO user_account (id, login_id, name) VALUES
 ('00000000-0000-7000-8000-000000000001','ownerA','원장A'),
 ('00000000-0000-7000-8000-000000000002','ownerB','원장B');
INSERT INTO tenant (id, name, owner_user_id) VALUES
 ('00000000-0000-7000-8000-00000000000a','A학원','00000000-0000-7000-8000-000000000001'),
 ('00000000-0000-7000-8000-00000000000b','B학원','00000000-0000-7000-8000-000000000002');
INSERT INTO branch (id, tenant_id, name, is_default) VALUES
 ('00000000-0000-7000-8000-0000000000a1','00000000-0000-7000-8000-00000000000a','A본점',true),
 ('00000000-0000-7000-8000-0000000000b1','00000000-0000-7000-8000-00000000000b','B본점',true);
INSERT INTO student (id, tenant_id, branch_id, student_no, name) VALUES
 ('00000000-0000-7000-8000-0000000a0001','00000000-0000-7000-8000-00000000000a','00000000-0000-7000-8000-0000000000a1','1','김A'),
 ('00000000-0000-7000-8000-0000000a0002','00000000-0000-7000-8000-00000000000a','00000000-0000-7000-8000-0000000000a1','2','이A'),
 ('00000000-0000-7000-8000-0000000b0001','00000000-0000-7000-8000-00000000000b','00000000-0000-7000-8000-0000000000b1','1','박B');
INSERT INTO subject (id, tenant_id, name) VALUES ('00000000-0000-7000-8000-00000000c001','00000000-0000-7000-8000-00000000000a','수학');
INSERT INTO course (id, tenant_id, subject_id, name) VALUES ('00000000-0000-7000-8000-00000000c002','00000000-0000-7000-8000-00000000000a','00000000-0000-7000-8000-00000000c001','중2 수학');
INSERT INTO class_group (id, tenant_id, branch_id, course_id, name, start_date, tuition_amount) VALUES
 ('00000000-0000-7000-8000-00000000c003','00000000-0000-7000-8000-00000000000a','00000000-0000-7000-8000-0000000000a1','00000000-0000-7000-8000-00000000c002','중2A반','2026-03-01',300000);
RESET ROLE;

-- [T1] 복합 FK: B학원 학생을 A학원 지점에 넣으면 실패해야 함
\echo '--- T1 cross-tenant FK (expect ERROR)'
SET ROLE sigma_platform;
INSERT INTO student (tenant_id, branch_id, student_no, name)
VALUES ('00000000-0000-7000-8000-00000000000b','00000000-0000-7000-8000-0000000000a1','99','침입');
RESET ROLE;

-- [T2] RLS: 컨텍스트 없음 → 0건
\echo '--- T2 no tenant context (expect 0)'
SET ROLE sigma_app;
SELECT 'visible=' || count(*) FROM student;

-- [T3] RLS: A학원 컨텍스트 → A학원 2건만
\echo '--- T3 tenant A context (expect 2, B=0)'
BEGIN;
SET LOCAL app.tenant_id = '00000000-0000-7000-8000-00000000000a';
SELECT 'visible=' || count(*) || ' b_rows=' || count(*) FILTER (WHERE tenant_id='00000000-0000-7000-8000-00000000000b') FROM student;
-- [T4] RLS WITH CHECK: A 컨텍스트에서 B학원 행 INSERT → 실패
\echo '--- T4 insert other tenant row (expect ERROR)'
SAVEPOINT s;
INSERT INTO student (tenant_id, branch_id, student_no, name)
VALUES ('00000000-0000-7000-8000-00000000000b','00000000-0000-7000-8000-0000000000b1','98','침입');
ROLLBACK TO s;
-- [T5] RLS: A 컨텍스트에서 B학원 행 UPDATE → 0건
\echo '--- T5 update other tenant row (expect UPDATE 0)'
\pset tuples_only off
UPDATE student SET name='변조' WHERE id='00000000-0000-7000-8000-0000000b0001';
\pset tuples_only on
COMMIT;

-- [T6] 컨텍스트가 트랜잭션 밖으로 새지 않음 (SET LOCAL)
\echo '--- T6 context reset after commit (expect 0)'
SELECT 'visible=' || count(*) FROM student;
RESET ROLE;

-- [T7] 수강 기간 중복 배정 차단 (EXCLUDE)
\echo '--- T7 overlapping enrollment (expect ERROR on 2nd)'
SET ROLE sigma_app;
BEGIN;
SET LOCAL app.tenant_id = '00000000-0000-7000-8000-00000000000a';
INSERT INTO enrollment (tenant_id, student_id, class_group_id, start_date)
VALUES ('00000000-0000-7000-8000-00000000000a','00000000-0000-7000-8000-0000000a0001','00000000-0000-7000-8000-00000000c003','2026-03-01');
SAVEPOINT s;
INSERT INTO enrollment (tenant_id, student_id, class_group_id, start_date, end_date)
VALUES ('00000000-0000-7000-8000-00000000000a','00000000-0000-7000-8000-0000000a0001','00000000-0000-7000-8000-00000000c003','2026-05-01','2026-06-30');
ROLLBACK TO s;

-- [T8] 월 일괄 청구 중복 차단 (부분 유니크)
\echo '--- T8 duplicate monthly invoice (expect ERROR on 2nd)'
INSERT INTO invoice (tenant_id, branch_id, student_id, invoice_no, billing_month, source, title, gross_amount, discount_amount, total_amount, due_date)
VALUES ('00000000-0000-7000-8000-00000000000a','00000000-0000-7000-8000-0000000000a1','00000000-0000-7000-8000-0000000a0001','2026-03-0001','2026-03-01','MONTHLY_BATCH','3월 수강료',300000,30000,270000,'2026-03-10');
SAVEPOINT s;
INSERT INTO invoice (tenant_id, branch_id, student_id, invoice_no, billing_month, source, title, gross_amount, discount_amount, total_amount, due_date)
VALUES ('00000000-0000-7000-8000-00000000000a','00000000-0000-7000-8000-0000000000a1','00000000-0000-7000-8000-0000000a0001','2026-03-0002','2026-03-01','MONTHLY_BATCH','3월 수강료',300000,30000,270000,'2026-03-10');
ROLLBACK TO s;

-- [T9] 금액 정합성 CHECK
\echo '--- T9 invalid total (expect ERROR)'
SAVEPOINT s;
INSERT INTO invoice (tenant_id, branch_id, student_id, invoice_no, source, title, gross_amount, discount_amount, total_amount, due_date)
VALUES ('00000000-0000-7000-8000-00000000000a','00000000-0000-7000-8000-0000000000a1','00000000-0000-7000-8000-0000000a0002','M-1','MANUAL','교재비',30000,0,99999,'2026-03-10');
ROLLBACK TO s;

-- [T10] updated_at 트리거
\echo '--- T10 updated_at trigger (expect true)'
UPDATE student SET memo='x' WHERE id='00000000-0000-7000-8000-0000000a0002';
SELECT 'updated=' || (updated_at > created_at) FROM student WHERE id='00000000-0000-7000-8000-0000000a0002';
COMMIT;

-- [T11] 감사 로그는 앱 롤에서 수정 불가
\echo '--- T11 audit_log update by app (expect ERROR permission denied)'
INSERT INTO audit_log (actor_type, action) VALUES ('SYSTEM','TEST');
UPDATE audit_log SET action='X';
RESET ROLE;

-- [T12] uuidv7 시간순 생성
\echo '--- T12 uuidv7 ordering (expect true)'
SELECT 'ordered=' || (a < b) FROM (SELECT uuidv7() a) x, LATERAL (SELECT pg_sleep(0.01), uuidv7() b) y;

-- =====================================================================
-- Sigma 운영 DB 최초 준비 (PostgreSQL 18, 슈퍼유저로 한 번만 실행)
--
-- 실행 예:
--   sudo -u postgres psql -v owner_pw="'강력한비밀번호1'" -v app_pw="'강력한비밀번호2'" \
--        -v platform_pw="'강력한비밀번호3'" -f 02_db-init.sql
--
-- 테이블·권한·RLS는 애플리케이션 기동 시 Flyway(V1~)가 sigma_owner로 만든다.
-- =====================================================================

CREATE ROLE sigma_owner LOGIN PASSWORD :owner_pw;
-- 학원·포털 API: 테이블 소유자가 아니어야 RLS가 적용된다
CREATE ROLE sigma_app LOGIN PASSWORD :app_pw;
-- 운영 콘솔·발송 처리기·로그인 흐름: RLS 우회 (BYPASSRLS는 슈퍼유저만 줄 수 있음)
CREATE ROLE sigma_platform LOGIN BYPASSRLS PASSWORD :platform_pw;

CREATE DATABASE sigma OWNER sigma_owner ENCODING 'UTF8' TEMPLATE template0;

\connect sigma
-- 수강 기간 중복 방지 제약(EXCLUDE)에 필요. contrib 패키지가 설치되어 있어야 한다
CREATE EXTENSION IF NOT EXISTS btree_gist;
GRANT ALL ON SCHEMA public TO sigma_owner;
GRANT USAGE ON SCHEMA public TO sigma_app, sigma_platform;

-- 로컬·테스트 전용 DB 롤. 운영 환경은 인프라 코드에서 롤과 비밀번호를 만든다.
-- V1__init.sql은 롤이 이미 있으면 다시 만들지 않는다.
--   sigma_app      : 학원·포털 API. RLS 적용 대상 (테이블 소유자가 아님)
--   sigma_platform : 운영 콘솔·배치·로그인 흐름. RLS 우회
CREATE ROLE sigma_app LOGIN PASSWORD 'sigma_app';
CREATE ROLE sigma_platform LOGIN BYPASSRLS PASSWORD 'sigma_platform';

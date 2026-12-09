-- =====================================================================
-- V22: 메인 홈페이지 고객 문의 (메일 문의·문의게시판·실시간 채팅)
--  - 학원 데이터가 아닌 운영사(플랫폼) 데이터 → RLS 없음, sigma_app 권한 회수, PlatformDb 로만 접근
--  - 방문자 IP 는 해시로만, 게시판 비밀번호는 BCrypt, 채팅 방문자 토큰은 SHA-256 해시로만 저장한다
-- =====================================================================

CREATE TABLE site_setting (
    id                  smallint PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    notify_email        text,                                   -- 새 문의 알림을 받을 메일 (없으면 알림 안 보냄)
    chat_notice         text NOT NULL DEFAULT '평일 10:00~18:00 상담원이 바로 답변합니다.',
    chat_hours_text     text NOT NULL DEFAULT '지금은 상담원이 자리에 없습니다. 메시지를 남겨 주시면 확인 후 답변드리거나, 메일 문의를 이용해 주세요.',
    operator_seen_at    timestamptz,                            -- 운영자가 채팅 화면을 마지막으로 본 시각 (상담 가능 표시)
    updated_by          uuid REFERENCES user_account(id),
    updated_at          timestamptz NOT NULL DEFAULT now()
);
INSERT INTO site_setting (id) VALUES (1);
COMMENT ON TABLE site_setting IS '메인 홈페이지 문의 설정 (한 줄)';

CREATE TABLE site_inquiry (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    name            text NOT NULL,
    email           text NOT NULL,
    phone           text,
    academy_name    text,
    category        text NOT NULL CHECK (category IN ('SUBSCRIPTION','USAGE','BILLING','PARTNERSHIP','ETC')),
    message         text NOT NULL,
    status          text NOT NULL DEFAULT 'NEW' CHECK (status IN ('NEW','DONE')),
    memo            text,
    ip_hash         text,
    created_at      timestamptz NOT NULL DEFAULT now(),
    handled_at      timestamptz,
    handled_by      uuid REFERENCES user_account(id)
);
CREATE INDEX ix_site_inquiry_status ON site_inquiry (status, created_at DESC);
COMMENT ON TABLE site_inquiry IS '홈페이지 메일 문의';

CREATE TABLE site_board_post (
    id              uuid PRIMARY KEY DEFAULT uuidv7(),
    no              bigint GENERATED ALWAYS AS IDENTITY UNIQUE,  -- 화면에 보이는 글 번호
    title           text NOT NULL,
    category        text NOT NULL CHECK (category IN ('SUBSCRIPTION','USAGE','BILLING','BUG','ETC')),
    content         text NOT NULL,
    author_name     text NOT NULL,
    email           text,                                       -- 답변 알림용 (공개하지 않음)
    password_hash   text NOT NULL,
    is_private      boolean NOT NULL DEFAULT false,
    hidden          boolean NOT NULL DEFAULT false,             -- 운영자가 숨긴 글 (스팸 등)
    views           integer NOT NULL DEFAULT 0,
    answer          text,
    answered_at     timestamptz,
    answered_by     uuid REFERENCES user_account(id),
    ip_hash         text,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_site_board_post_list ON site_board_post (hidden, created_at DESC);
COMMENT ON TABLE site_board_post IS '홈페이지 문의게시판';

CREATE TABLE site_chat_session (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    name                text,
    email               text,
    visitor_token_hash  text NOT NULL,
    status              text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','CLOSED')),
    ip_hash             text,
    created_at          timestamptz NOT NULL DEFAULT now(),
    last_message_at     timestamptz,
    closed_at           timestamptz,
    notified            boolean NOT NULL DEFAULT false        -- 새 채팅 알림 메일을 보냈는지 (세션당 1번)
);
CREATE INDEX ix_site_chat_session_status ON site_chat_session (status, last_message_at DESC);
COMMENT ON TABLE site_chat_session IS '홈페이지 실시간 채팅 대화방';

CREATE TABLE site_chat_message (
    id                  uuid PRIMARY KEY DEFAULT uuidv7(),
    session_id          uuid NOT NULL REFERENCES site_chat_session(id) ON DELETE CASCADE,
    sender              text NOT NULL CHECK (sender IN ('VISITOR','OPERATOR','SYSTEM')),
    content             text NOT NULL,
    operator_user_id    uuid REFERENCES user_account(id),
    read_by_operator    boolean NOT NULL DEFAULT false,
    created_at          timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_site_chat_message_session ON site_chat_message (session_id, id);
COMMENT ON TABLE site_chat_message IS '홈페이지 실시간 채팅 메시지';

REVOKE ALL ON site_setting, site_inquiry, site_board_post, site_chat_session, site_chat_message FROM sigma_app;
-- 게시판 글 번호(IDENTITY) 시퀀스: 플랫폼 롤이 글을 쓸 수 있게
GRANT USAGE, SELECT ON SEQUENCE site_board_post_no_seq TO sigma_platform;

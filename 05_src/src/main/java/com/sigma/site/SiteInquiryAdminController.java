package com.sigma.site;

import static com.sigma.site.SiteSupport.blankToNull;
import static com.sigma.site.SiteSupport.instant;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.CurrentUser;
import com.sigma.site.SitePublicController.ChatMessage;
import com.sigma.site.SitePublicController.ChatMessages;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 운영 콘솔 > 고객 문의: 홈페이지 메일 문의·문의게시판·실시간 채팅 응대와 설정.
 *
 * <p>경로가 {@code /api/v1/platform/**} 라 운영자만 쓸 수 있다 (SecurityConfig). 채팅 목록·대화를 열면 '상담원 접속 중'으로
 * 표시된다(5분).
 */
@RestController
@RequestMapping("/api/v1/platform/inquiries")
class SiteInquiryAdminController {

  record Summary(int openChats, int unreadChats, int newInquiries, int unansweredPosts) {}

  record InquiryRow(
      UUID id,
      String name,
      String email,
      String phone,
      String academyName,
      String category,
      String message,
      String status,
      String memo,
      Instant createdAt,
      Instant handledAt,
      String handledBy) {}

  record UpdateInquiry(
      @NotNull @Pattern(regexp = "NEW|DONE") String status, @Size(max = 2000) String memo) {}

  record BoardRow(
      UUID id,
      long no,
      String title,
      String category,
      String authorName,
      String email,
      boolean isPrivate,
      boolean hidden,
      boolean answered,
      Instant createdAt,
      int views) {}

  record Answer(String content, Instant answeredAt, String answeredBy) {}

  record BoardDetail(
      UUID id,
      long no,
      String title,
      String category,
      String authorName,
      String email,
      boolean isPrivate,
      boolean hidden,
      String content,
      Instant createdAt,
      int views,
      boolean answered,
      Answer answer) {}

  record SaveAnswer(@NotBlank @Size(max = 5000, message = "답변은 5000자까지 쓸 수 있습니다") String content) {}

  record SetHidden(@NotNull Boolean hidden) {}

  record ChatRow(
      UUID id,
      String name,
      String email,
      String status,
      Instant createdAt,
      Instant lastMessageAt,
      String lastMessage,
      int unread) {}

  record SendChat(@NotBlank @Size(max = 1000) String content) {}

  record Settings(
      @Email(message = "메일 주소 형식이 아닙니다") @Size(max = 200) String notifyEmail,
      @NotBlank(message = "채팅 안내 문구를 입력하세요") @Size(max = 300) String chatNotice,
      @NotBlank(message = "부재 중 안내 문구를 입력하세요") @Size(max = 500) String chatHoursText) {}

  private final PlatformDb db;
  private final SiteSupport support;
  private final AuditLogger audit;

  SiteInquiryAdminController(PlatformDb db, SiteSupport support, AuditLogger audit) {
    this.db = db;
    this.support = support;
    this.audit = audit;
  }

  @GetMapping("/summary")
  Summary summary() {
    CurrentUser.require();
    return db.jdbc()
        .sql(
            """
            select (select count(*) from site_chat_session where status = 'OPEN'),
                   (select count(distinct s.id) from site_chat_session s join site_chat_message m on m.session_id = s.id
                     where s.status = 'OPEN' and m.sender = 'VISITOR' and not m.read_by_operator),
                   (select count(*) from site_inquiry where status = 'NEW'),
                   (select count(*) from site_board_post where answer is null and not hidden)
            """)
        .query((rs, i) -> new Summary(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4)))
        .single();
  }

  // ------------------------------------------------------------------ 메일 문의
  @GetMapping("/inquiries")
  List<InquiryRow> inquiries(@RequestParam(defaultValue = "ALL") String status) {
    CurrentUser.require();
    String filter = "ALL".equals(status) ? null : status;
    return db.jdbc()
        .sql(
            inquirySelect()
                + " where (?::text is null or i.status = ?) order by i.created_at desc limit 500")
        .params(filter, filter)
        .query((rs, i) -> inquiryRow(rs))
        .list();
  }

  @PutMapping("/inquiries/{id}")
  InquiryRow updateInquiry(@PathVariable UUID id, @Valid @RequestBody UpdateInquiry r) {
    CurrentUser user = CurrentUser.require();
    int n =
        db.jdbc()
            .sql(
                """
                update site_inquiry set status = ?, memo = ?,
                       handled_at = case when ? = 'DONE' then coalesce(handled_at, now()) end,
                       handled_by = case when ? = 'DONE' then coalesce(handled_by, ?) end
                 where id = ?
                """)
            .params(r.status(), blankToNull(r.memo()), r.status(), r.status(), user.userId(), id)
            .update();
    if (n == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "문의를 찾을 수 없습니다.");
    }
    return db.jdbc()
        .sql(inquirySelect() + " where i.id = ?")
        .param(id)
        .query((rs, i) -> inquiryRow(rs))
        .single();
  }

  private static String inquirySelect() {
    return """
        select i.id, i.name, i.email, i.phone, i.academy_name, i.category, i.message, i.status, i.memo,
               i.created_at, i.handled_at, u.name
          from site_inquiry i left join user_account u on u.id = i.handled_by
        """;
  }

  private static InquiryRow inquiryRow(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new InquiryRow(
        rs.getObject(1, UUID.class),
        rs.getString(2),
        rs.getString(3),
        rs.getString(4),
        rs.getString(5),
        rs.getString(6),
        rs.getString(7),
        rs.getString(8),
        rs.getString(9),
        instant(rs.getTimestamp(10)),
        instant(rs.getTimestamp(11)),
        rs.getString(12));
  }

  // ------------------------------------------------------------------ 문의게시판
  @GetMapping("/board")
  List<BoardRow> board(@RequestParam(defaultValue = "ALL") String status) {
    CurrentUser.require();
    String cond =
        switch (status) {
          case "UNANSWERED" -> " where answer is null";
          case "ANSWERED" -> " where answer is not null";
          default -> "";
        };
    return db.jdbc()
        .sql(
            "select id, no, title, category, author_name, email, is_private, hidden, answer is not null, created_at, views"
                + " from site_board_post"
                + cond
                + " order by created_at desc limit 500")
        .query(
            (rs, i) ->
                new BoardRow(
                    rs.getObject(1, UUID.class),
                    rs.getLong(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getString(5),
                    rs.getString(6),
                    rs.getBoolean(7),
                    rs.getBoolean(8),
                    rs.getBoolean(9),
                    instant(rs.getTimestamp(10)),
                    rs.getInt(11)))
        .list();
  }

  @GetMapping("/board/{id}")
  BoardDetail boardPost(@PathVariable UUID id) {
    CurrentUser.require();
    return boardDetail(id);
  }

  @PutMapping("/board/{id}/answer")
  BoardDetail answer(@PathVariable UUID id, @Valid @RequestBody SaveAnswer r) {
    CurrentUser user = CurrentUser.require();
    BoardDetail before = boardDetail(id);
    db.jdbc()
        .sql(
            "update site_board_post set answer = ?, answered_at = now(), answered_by = ?, updated_at = now() where id = ?")
        .params(r.content().strip(), user.userId(), id)
        .update();
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "SITE_BOARD_ANSWER",
        "SITE_BOARD_POST",
        id,
        Map.of("first", !before.answered()));
    if (before.email() != null) {
      support.send(
          before.email(),
          "[Sigma 학원관리] 문의하신 글에 답변이 등록되었습니다",
          """
          %s님, 문의게시판에 남기신 글에 답변이 등록되었습니다.

          제목: %s
          ---
          %s

          홈페이지 고객지원 > 문의게시판에서도 확인할 수 있습니다.
          """
              .formatted(before.authorName(), before.title(), r.content().strip()));
    }
    return boardDetail(id);
  }

  @PutMapping("/board/{id}/hidden")
  BoardDetail hide(@PathVariable UUID id, @Valid @RequestBody SetHidden r) {
    CurrentUser user = CurrentUser.require();
    boardDetail(id);
    db.jdbc()
        .sql("update site_board_post set hidden = ?, updated_at = now() where id = ?")
        .params(r.hidden(), id)
        .update();
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "SITE_BOARD_HIDDEN",
        "SITE_BOARD_POST",
        id,
        Map.of("hidden", r.hidden()));
    return boardDetail(id);
  }

  @DeleteMapping("/board/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void deletePost(@PathVariable UUID id) {
    CurrentUser user = CurrentUser.require();
    if (db.jdbc().sql("delete from site_board_post where id = ?").param(id).update() == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "글을 찾을 수 없습니다.");
    }
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "SITE_BOARD_DELETE",
        "SITE_BOARD_POST",
        id,
        Map.of());
  }

  private BoardDetail boardDetail(UUID id) {
    return db.jdbc()
        .sql(
            """
            select b.id, b.no, b.title, b.category, b.author_name, b.email, b.is_private, b.hidden, b.content,
                   b.created_at, b.views, b.answer, b.answered_at, u.name
              from site_board_post b left join user_account u on u.id = b.answered_by
             where b.id = ?
            """)
        .param(id)
        .query(
            (rs, i) -> {
              String answer = rs.getString(12);
              return new BoardDetail(
                  rs.getObject(1, UUID.class),
                  rs.getLong(2),
                  rs.getString(3),
                  rs.getString(4),
                  rs.getString(5),
                  rs.getString(6),
                  rs.getBoolean(7),
                  rs.getBoolean(8),
                  rs.getString(9),
                  instant(rs.getTimestamp(10)),
                  rs.getInt(11),
                  answer != null,
                  answer == null
                      ? null
                      : new Answer(answer, instant(rs.getTimestamp(13)), rs.getString(14)));
            })
        .optional()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "글을 찾을 수 없습니다."));
  }

  // ------------------------------------------------------------------ 실시간 채팅
  @GetMapping("/chats")
  List<ChatRow> chats(@RequestParam(defaultValue = "OPEN") String status) {
    CurrentUser.require();
    markOperatorSeen();
    String filter = "ALL".equals(status) ? null : status;
    return db.jdbc()
        .sql(
            """
            select s.id, s.name, s.email, s.status, s.created_at, s.last_message_at,
                   (select m.content from site_chat_message m where m.session_id = s.id order by m.id desc limit 1),
                   (select count(*) from site_chat_message m
                     where m.session_id = s.id and m.sender = 'VISITOR' and not m.read_by_operator)
              from site_chat_session s
             where (?::text is null or s.status = ?)
               and exists (select 1 from site_chat_message m where m.session_id = s.id)
             order by coalesce(s.last_message_at, s.created_at) desc
             limit 200
            """)
        .params(filter, filter)
        .query(
            (rs, i) ->
                new ChatRow(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    instant(rs.getTimestamp(5)),
                    instant(rs.getTimestamp(6)),
                    rs.getString(7),
                    rs.getInt(8)))
        .list();
  }

  @GetMapping("/chats/{id}/messages")
  ChatMessages chatMessages(@PathVariable UUID id, @RequestParam(required = false) UUID afterId) {
    CurrentUser.require();
    markOperatorSeen();
    String status = chatStatus(id);
    db.jdbc()
        .sql(
            "update site_chat_message set read_by_operator = true where session_id = ? and not read_by_operator")
        .param(id)
        .update();
    return new ChatMessages(status, SitePublicController.messages(db, id, afterId));
  }

  @PostMapping("/chats/{id}/messages")
  ChatMessage reply(@PathVariable UUID id, @Valid @RequestBody SendChat r) {
    CurrentUser user = CurrentUser.require();
    markOperatorSeen();
    if ("CLOSED".equals(chatStatus(id))) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "종료된 상담입니다.");
    }
    ChatMessage saved =
        db.jdbc()
            .sql(
                """
                insert into site_chat_message (session_id, sender, content, operator_user_id, read_by_operator)
                values (?, 'OPERATOR', ?, ?, true) returning id, sender, content, created_at
                """)
            .params(id, r.content().strip(), user.userId())
            .query(
                (rs, i) ->
                    new ChatMessage(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getString(3),
                        instant(rs.getTimestamp(4))))
            .single();
    db.jdbc()
        .sql("update site_chat_session set last_message_at = now() where id = ?")
        .param(id)
        .update();
    return saved;
  }

  @PostMapping("/chats/{id}/close")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void closeChat(@PathVariable UUID id) {
    CurrentUser.require();
    chatStatus(id);
    db.jdbc()
        .sql(
            "update site_chat_session set status = 'CLOSED', closed_at = coalesce(closed_at, now()) where id = ?")
        .param(id)
        .update();
  }

  private String chatStatus(UUID id) {
    return db.jdbc()
        .sql("select status from site_chat_session where id = ?")
        .param(id)
        .query(String.class)
        .optional()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "상담을 찾을 수 없습니다."));
  }

  private void markOperatorSeen() {
    db.jdbc().sql("update site_setting set operator_seen_at = now() where id = 1").update();
  }

  // ------------------------------------------------------------------ 설정
  @GetMapping("/settings")
  Settings settings() {
    CurrentUser.require();
    return db.jdbc()
        .sql("select notify_email, chat_notice, chat_hours_text from site_setting where id = 1")
        .query((rs, i) -> new Settings(rs.getString(1), rs.getString(2), rs.getString(3)))
        .single();
  }

  @PutMapping("/settings")
  Settings saveSettings(@Valid @RequestBody Settings r) {
    CurrentUser user = CurrentUser.require();
    db.jdbc()
        .sql(
            """
            update site_setting set notify_email = ?, chat_notice = ?, chat_hours_text = ?, updated_by = ?, updated_at = now()
             where id = 1
            """)
        .params(
            blankToNull(r.notifyEmail()),
            r.chatNotice().strip(),
            r.chatHoursText().strip(),
            user.userId())
        .update();
    audit.record(
        AuditLogger.ActorType.OPERATOR,
        user.userId(),
        null,
        "SITE_INQUIRY_SETTINGS",
        "SITE_SETTING",
        null,
        Map.of());
    return settings();
  }
}

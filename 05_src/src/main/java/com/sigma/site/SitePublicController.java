package com.sigma.site;

import static com.sigma.site.SiteSupport.blankToNull;
import static com.sigma.site.SiteSupport.instant;

import com.sigma.shared.db.PlatformDb;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 메인 홈페이지 공개 API (로그인 불필요): 요금제, 상담 안내, 메일 문의, 문의게시판, 실시간 채팅.
 *
 * <ul>
 *   <li>요청 제한: 메일 문의·게시글·채팅방은 IP당 10분 5건, 채팅 메시지는 대화방당 분당 20건
 *   <li>숨김 필드(website)에 값이 있으면 자동 등록으로 보고 저장하지 않은 채 성공처럼 응답한다
 *   <li>비밀글은 작성 비밀번호(헤더 X-Board-Password), 채팅은 방문자 토큰(헤더 X-Chat-Token)으로만 연다
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/public/site")
class SitePublicController {

  static final long TEN_MINUTES = 10 * 60 * 1000L;
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final String EMAIL_REGEX = "^$|^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$";

  // ------------------------------------------------------------------ 응답·요청
  record Feature(String code, boolean enabled, Integer limit) {}

  record PlanAi(
      boolean enabled, Long includedTokens, String overagePolicy, BigDecimal overagePricePer1k) {}

  record Plan(
      String code,
      String name,
      long monthlyPrice,
      long yearlyPrice,
      int sortOrder,
      List<Feature> features,
      PlanAi ai) {}

  record Info(String chatNotice, String chatHoursText, boolean operatorOnline) {}

  record CreateInquiry(
      @NotBlank(message = "이름을 입력하세요") @Size(max = 50) String name,
      @NotBlank(message = "메일 주소를 입력하세요") @Email(message = "메일 주소 형식이 아닙니다") @Size(max = 200)
          String email,
      @Pattern(regexp = "^$|^0\\d{1,2}-?\\d{3,4}-?\\d{4}$", message = "연락처 형식이 아닙니다") String phone,
      @Size(max = 100) String academyName,
      @NotNull
          @Pattern(regexp = "SUBSCRIPTION|USAGE|BILLING|PARTNERSHIP|ETC", message = "문의 종류를 고르세요")
          String category,
      @NotBlank @Size(min = 10, max = 4000, message = "문의 내용은 10~4000자로 입력하세요") String message,
      @NotNull @AssertTrue(message = "개인정보 수집·이용에 동의해야 문의할 수 있습니다") Boolean agreePrivacy,
      String website) {}

  record Received(UUID id, boolean received) {}

  record BoardRow(
      UUID id,
      long no,
      String title,
      String category,
      String authorName,
      boolean isPrivate,
      boolean answered,
      Instant createdAt,
      int views) {}

  record BoardPage(List<BoardRow> items, long total, int page, int size) {}

  record Answer(String content, Instant answeredAt) {}

  record BoardPost(
      UUID id,
      long no,
      String title,
      String category,
      String authorName,
      boolean isPrivate,
      String content,
      Instant createdAt,
      int views,
      boolean answered,
      Answer answer) {}

  record CreatePost(
      @NotBlank @Size(min = 2, max = 100, message = "제목은 2~100자로 입력하세요") String title,
      @NotNull @Pattern(regexp = "SUBSCRIPTION|USAGE|BILLING|BUG|ETC", message = "분류를 고르세요")
          String category,
      @NotBlank @Size(min = 10, max = 5000, message = "내용은 10~5000자로 입력하세요") String content,
      @NotBlank(message = "이름을 입력하세요") @Size(max = 30) String authorName,
      @Pattern(regexp = EMAIL_REGEX, message = "메일 주소 형식이 아닙니다") @Size(max = 200) String email,
      @NotBlank @Size(min = 4, max = 20, message = "비밀번호는 4~20자로 입력하세요") String password,
      Boolean isPrivate,
      String website) {}

  record Created(UUID id) {}

  record CreateChat(
      @Size(max = 30) String name,
      @Pattern(regexp = EMAIL_REGEX, message = "메일 주소 형식이 아닙니다") @Size(max = 200) String email) {}

  record ChatStarted(UUID sessionId, String visitorToken) {}

  record ChatMessage(UUID id, String sender, String content, Instant createdAt) {}

  record ChatMessages(String status, List<ChatMessage> messages) {}

  record SendChat(@NotBlank @Size(max = 1000, message = "메시지는 1000자까지 보낼 수 있습니다") String content) {}

  private final PlatformDb db;
  private final SiteSupport support;
  private final PasswordEncoder passwordEncoder;

  SitePublicController(PlatformDb db, SiteSupport support, PasswordEncoder passwordEncoder) {
    this.db = db;
    this.support = support;
    this.passwordEncoder = passwordEncoder;
  }

  // ------------------------------------------------------------------ 요금제·안내
  @GetMapping("/plans")
  List<Plan> plans() {
    record Row(UUID id, Plan plan) {}
    List<Row> rows =
        db.jdbc()
            .sql(
                """
                select p.id, p.code, p.name, p.monthly_price, p.yearly_price, p.sort_order,
                       q.plan_id is not null, q.ai_enabled, q.included_tokens, q.overage_policy, q.overage_price_per_1k
                  from plan p left join llm_plan_quota q on q.plan_id = p.id
                 where p.is_public and p.status = 'ACTIVE'
                 order by p.sort_order, p.monthly_price
                """)
            .query(
                (rs, i) ->
                    new Row(
                        rs.getObject(1, UUID.class),
                        new Plan(
                            rs.getString(2),
                            rs.getString(3),
                            rs.getLong(4),
                            rs.getLong(5),
                            rs.getInt(6),
                            new ArrayList<>(),
                            rs.getBoolean(7)
                                ? new PlanAi(
                                    rs.getBoolean(8),
                                    rs.getObject(9, Long.class),
                                    rs.getString(10),
                                    rs.getBigDecimal(11))
                                : null)))
            .list();
    Map<UUID, List<Feature>> features = new LinkedHashMap<>();
    rows.forEach(r -> features.put(r.id(), r.plan().features()));
    db.jdbc()
        .sql(
            "select plan_id, feature_code, enabled, limit_value from plan_feature order by feature_code")
        .query(
            rs -> {
              List<Feature> list = features.get(rs.getObject(1, UUID.class));
              if (list != null) {
                list.add(
                    new Feature(rs.getString(2), rs.getBoolean(3), rs.getObject(4, Integer.class)));
              }
            });
    return rows.stream().map(Row::plan).toList();
  }

  @GetMapping("/info")
  Info info() {
    return db.jdbc()
        .sql(
            """
            select chat_notice, chat_hours_text,
                   coalesce(operator_seen_at > now() - interval '5 minutes', false)
              from site_setting where id = 1
            """)
        .query((rs, i) -> new Info(rs.getString(1), rs.getString(2), rs.getBoolean(3)))
        .single();
  }

  // ------------------------------------------------------------------ 메일 문의
  @PostMapping("/inquiries")
  @ResponseStatus(HttpStatus.CREATED)
  Received inquiry(@Valid @RequestBody CreateInquiry r, HttpServletRequest http) {
    support.limit("inquiry:" + support.ip(http), 5, TEN_MINUTES);
    if (r.website() != null && !r.website().isBlank()) {
      return new Received(null, true);
    }
    UUID id =
        db.jdbc()
            .sql(
                """
                insert into site_inquiry (name, email, phone, academy_name, category, message, ip_hash)
                values (?, ?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                r.name().strip(),
                r.email().strip(),
                blankToNull(r.phone()),
                blankToNull(r.academyName()),
                r.category(),
                r.message().strip(),
                support.ipHash(http))
            .query(UUID.class)
            .single();
    support.notifyOperator(
        "[Sigma 문의] " + categoryLabel(r.category()) + " · " + r.name().strip(),
        """
        홈페이지로 메일 문의가 접수되었습니다. 운영 콘솔 > 고객 문의에서 확인하세요.

        이름: %s
        메일: %s
        연락처: %s
        학원: %s
        종류: %s

        %s
        """
            .formatted(
                r.name().strip(),
                r.email().strip(),
                nz(r.phone()),
                nz(r.academyName()),
                categoryLabel(r.category()),
                r.message().strip()));
    support.send(
        r.email().strip(),
        "[Sigma 학원관리] 문의가 접수되었습니다",
        """
        %s님, 문의해 주셔서 감사합니다.
        보내 주신 내용을 확인한 뒤 이 메일 주소로 답변드리겠습니다.

        문의 종류: %s
        ---
        %s
        """
            .formatted(r.name().strip(), categoryLabel(r.category()), r.message().strip()));
    return new Received(id, true);
  }

  // ------------------------------------------------------------------ 문의게시판
  @GetMapping("/board")
  BoardPage board(
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "15") int size,
      @RequestParam(required = false) String q,
      @RequestParam(required = false) String category) {
    int p = Math.max(0, page);
    int s = Math.min(50, Math.max(1, size));
    String keyword = blankToNull(q);
    String like =
        keyword == null ? null : "%" + keyword.replace("%", "\\%").replace("_", "\\_") + "%";
    String cat = blankToNull(category);
    String where =
        """
         where not hidden
           and (?::text is null or title ilike ? or content ilike ?)
           and (?::text is null or category = ?)
        """;
    long total =
        db.jdbc()
            .sql("select count(*) from site_board_post" + where)
            .params(like, like, like, cat, cat)
            .query(Long.class)
            .single();
    List<BoardRow> items =
        db.jdbc()
            .sql(
                "select id, no, title, category, author_name, is_private, answer is not null, created_at, views"
                    + " from site_board_post"
                    + where
                    + " order by created_at desc limit ? offset ?")
            .params(like, like, like, cat, cat, s, p * s)
            .query(
                (rs, i) ->
                    new BoardRow(
                        rs.getObject(1, UUID.class),
                        rs.getLong(2),
                        rs.getString(3),
                        rs.getString(4),
                        SiteSupport.mask(rs.getString(5)),
                        rs.getBoolean(6),
                        rs.getBoolean(7),
                        instant(rs.getTimestamp(8)),
                        rs.getInt(9)))
            .list();
    return new BoardPage(items, total, p, s);
  }

  @GetMapping("/board/{id}")
  BoardPost post(
      @PathVariable UUID id,
      @RequestHeader(name = "X-Board-Password", required = false) String password) {
    Map<String, Object> row = boardRow(id);
    if ((Boolean) row.get("is_private") && !passwordMatches(row, password)) {
      throw new BusinessException(ErrorCode.BOARD_LOCKED, "비밀글입니다. 작성할 때 정한 비밀번호를 입력하세요.");
    }
    db.jdbc().sql("update site_board_post set views = views + 1 where id = ?").param(id).update();
    String answer = (String) row.get("answer");
    return new BoardPost(
        id,
        ((Number) row.get("no")).longValue(),
        (String) row.get("title"),
        (String) row.get("category"),
        SiteSupport.mask((String) row.get("author_name")),
        (Boolean) row.get("is_private"),
        (String) row.get("content"),
        instant((java.sql.Timestamp) row.get("created_at")),
        ((Number) row.get("views")).intValue() + 1,
        answer != null,
        answer == null
            ? null
            : new Answer(answer, instant((java.sql.Timestamp) row.get("answered_at"))));
  }

  @PostMapping("/board")
  @ResponseStatus(HttpStatus.CREATED)
  Created write(@Valid @RequestBody CreatePost r, HttpServletRequest http) {
    support.limit("board:" + support.ip(http), 5, TEN_MINUTES);
    if (r.website() != null && !r.website().isBlank()) {
      return new Created(null);
    }
    boolean isPrivate = Boolean.TRUE.equals(r.isPrivate());
    UUID id =
        db.jdbc()
            .sql(
                """
                insert into site_board_post (title, category, content, author_name, email, password_hash, is_private, ip_hash)
                values (?, ?, ?, ?, ?, ?, ?, ?) returning id
                """)
            .params(
                r.title().strip(),
                r.category(),
                r.content().strip(),
                r.authorName().strip(),
                blankToNull(r.email()),
                passwordEncoder.encode(r.password()),
                isPrivate,
                support.ipHash(http))
            .query(UUID.class)
            .single();
    support.notifyOperator(
        "[Sigma 문의게시판] " + r.title().strip(),
        """
        문의게시판에 새 글이 올라왔습니다. 운영 콘솔 > 고객 문의 > 문의게시판에서 답변하세요.

        작성자: %s%s
        분류: %s

        %s
        """
            .formatted(
                r.authorName().strip(),
                isPrivate ? " (비밀글)" : "",
                r.category(),
                r.content().strip()));
    return new Created(id);
  }

  @DeleteMapping("/board/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void deletePost(
      @PathVariable UUID id,
      @RequestHeader(name = "X-Board-Password", required = false) String password) {
    Map<String, Object> row = boardRow(id);
    if (!passwordMatches(row, password)) {
      throw new BusinessException(ErrorCode.PERMISSION_DENIED, "비밀번호가 맞지 않습니다.");
    }
    db.jdbc().sql("delete from site_board_post where id = ?").param(id).update();
  }

  private Map<String, Object> boardRow(UUID id) {
    return db
        .jdbc()
        .sql("select * from site_board_post where id = ? and not hidden")
        .param(id)
        .query()
        .listOfRows()
        .stream()
        .findFirst()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "글을 찾을 수 없습니다."));
  }

  private boolean passwordMatches(Map<String, Object> row, String password) {
    return password != null
        && !password.isEmpty()
        && passwordEncoder.matches(password, (String) row.get("password_hash"));
  }

  // ------------------------------------------------------------------ 실시간 채팅
  @PostMapping("/chats")
  @ResponseStatus(HttpStatus.CREATED)
  ChatStarted startChat(
      @Valid @RequestBody(required = false) CreateChat r, HttpServletRequest http) {
    support.limit("chat:" + support.ip(http), 5, TEN_MINUTES);
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    UUID id =
        db.jdbc()
            .sql(
                "insert into site_chat_session (name, email, visitor_token_hash, ip_hash) values (?, ?, ?, ?) returning id")
            .params(
                r == null ? null : blankToNull(r.name()),
                r == null ? null : blankToNull(r.email()),
                SiteSupport.sha256(token),
                support.ipHash(http))
            .query(UUID.class)
            .single();
    return new ChatStarted(id, token);
  }

  @GetMapping("/chats/{sessionId}/messages")
  ChatMessages chatMessages(
      @PathVariable UUID sessionId,
      @RequestParam(required = false) UUID afterId,
      @RequestHeader(name = "X-Chat-Token", required = false) String token) {
    String status = session(sessionId, token).status();
    return new ChatMessages(status, messages(db, sessionId, afterId));
  }

  @PostMapping("/chats/{sessionId}/messages")
  ChatMessage sendChat(
      @PathVariable UUID sessionId,
      @RequestHeader(name = "X-Chat-Token", required = false) String token,
      @Valid @RequestBody SendChat r) {
    Session s = session(sessionId, token);
    if ("CLOSED".equals(s.status())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "종료된 상담입니다. 새 상담을 시작하세요.");
    }
    support.limit("chat-msg:" + sessionId, 20, 60_000L);
    ChatMessage saved =
        db.jdbc()
            .sql(
                """
                insert into site_chat_message (session_id, sender, content) values (?, 'VISITOR', ?)
                returning id, sender, content, created_at
                """)
            .params(sessionId, r.content().strip())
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
        .param(sessionId)
        .update();
    // 상담원이 자리에 없으면 한 번만 안내 문구를 남긴다
    Map<String, Object> setting =
        db.jdbc()
            .sql(
                """
                select chat_hours_text, coalesce(operator_seen_at > now() - interval '5 minutes', false) as online
                  from site_setting where id = 1
                """)
            .query()
            .singleRow();
    if (!(Boolean) setting.get("online")
        && !db.jdbc()
            .sql(
                "select exists (select 1 from site_chat_message where session_id = ? and sender = 'SYSTEM')")
            .param(sessionId)
            .query(Boolean.class)
            .single()) {
      db.jdbc()
          .sql(
              "insert into site_chat_message (session_id, sender, content, read_by_operator) values (?, 'SYSTEM', ?, true)")
          .params(sessionId, setting.get("chat_hours_text"))
          .update();
    }
    // 새 채팅 알림 메일 (대화방당 1번)
    int first =
        db.jdbc()
            .sql("update site_chat_session set notified = true where id = ? and not notified")
            .param(sessionId)
            .update();
    if (first > 0) {
      support.notifyOperator(
          "[Sigma 실시간 채팅] 새 상담 요청",
          """
          홈페이지 실시간 채팅으로 새 상담이 들어왔습니다. 운영 콘솔 > 고객 문의 > 실시간 채팅에서 답변하세요.

          이름: %s
          메일: %s

          %s
          """
              .formatted(nz(s.name()), nz(s.email()), r.content().strip()));
    }
    return saved;
  }

  @PostMapping("/chats/{sessionId}/close")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void closeChat(
      @PathVariable UUID sessionId,
      @RequestHeader(name = "X-Chat-Token", required = false) String token) {
    session(sessionId, token);
    db.jdbc()
        .sql(
            "update site_chat_session set status = 'CLOSED', closed_at = coalesce(closed_at, now()) where id = ?")
        .param(sessionId)
        .update();
  }

  private record Session(String status, String name, String email) {}

  private Session session(UUID sessionId, String token) {
    if (token == null || token.isBlank() || token.length() > 100) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "상담을 찾을 수 없습니다.");
    }
    return db.jdbc()
        .sql(
            "select status, name, email from site_chat_session where id = ? and visitor_token_hash = ?")
        .params(sessionId, SiteSupport.sha256(token))
        .query((rs, i) -> new Session(rs.getString(1), rs.getString(2), rs.getString(3)))
        .optional()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "상담을 찾을 수 없습니다."));
  }

  /** 대화 메시지 (afterId 이후만, 최대 200건) */
  static List<ChatMessage> messages(PlatformDb db, UUID sessionId, UUID afterId) {
    return db.jdbc()
        .sql(
            """
            select id, sender, content, created_at from site_chat_message
             where session_id = ? and (?::uuid is null or id > ?)
             order by id limit 200
            """)
        .params(sessionId, afterId, afterId)
        .query(
            (rs, i) ->
                new ChatMessage(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getString(3),
                    instant(rs.getTimestamp(4))))
        .list();
  }

  static String categoryLabel(String category) {
    return switch (category) {
      case "SUBSCRIPTION" -> "구독·도입";
      case "USAGE" -> "사용 방법";
      case "BILLING" -> "결제·요금";
      case "PARTNERSHIP" -> "제휴";
      case "BUG" -> "오류 신고";
      default -> "기타";
    };
  }

  private static String nz(String s) {
    return s == null || s.isBlank() ? "-" : s.strip();
  }
}

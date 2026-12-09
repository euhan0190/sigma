package com.sigma.consult;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 학부모 요청사항(consultation_request)과 답변 스레드(consultation_request_reply) 조회·기록. 학원 직원 화면과 학부모 포털이 함께
 * 쓴다.
 *
 * <p>앱 롤(RLS)로만 접근하므로 호출하는 쪽의 트랜잭션 안에서 부른다.
 */
@Component
class ParentRequests {

  static final List<String> CATEGORIES = List.of("CONSULT", "QUESTION", "ABSENCE", "ETC");
  static final int MAX_CONTENT = 2000;

  record Reply(UUID id, String authorType, String authorName, String content, Instant createdAt) {}

  /** 목록 한 줄. replies는 상세에서만 채운다 */
  record Request(
      UUID id,
      UUID studentId,
      String studentName,
      String grade,
      String guardianName,
      String category,
      String title,
      String content,
      Instant preferredAt,
      String status,
      Instant createdAt,
      Instant lastActivityAt,
      int replyCount,
      String lastReplyBy,
      UUID requestedByUser,
      List<Reply> replies) {}

  private static final String SELECT =
      """
      select r.id, r.student_id, s.name, s.grade, g.name, r.category, r.title, r.content, r.preferred_at, r.status,
             r.created_at, r.last_activity_at,
             (select count(*) from consultation_request_reply x where x.request_id = r.id),
             (select x.author_type from consultation_request_reply x where x.request_id = r.id
               order by x.created_at desc, x.id desc limit 1),
             r.requested_by_user
        from consultation_request r
        join student s on s.id = r.student_id
        left join guardian g on g.id = r.guardian_id
      """;

  private final JdbcClient jdbc;

  ParentRequests(DataSource dataSource) {
    this.jdbc = JdbcClient.create(dataSource);
  }

  JdbcClient jdbc() {
    return jdbc;
  }

  /**
   * @param status null이면 전체
   * @param studentId null이면 전체
   * @param q 학생 이름 일부 (null·빈 값이면 전체)
   */
  List<Request> list(String status, UUID studentId, String q) {
    StringBuilder where = new StringBuilder(" where true");
    List<Object> params = new ArrayList<>();
    if (status != null) {
      where.append(" and r.status = ?");
      params.add(status);
    }
    if (studentId != null) {
      where.append(" and r.student_id = ?");
      params.add(studentId);
    }
    if (q != null && !q.isBlank()) {
      where.append(" and s.name ilike ?");
      params.add("%" + q.strip().replace("%", "").replace("_", "") + "%");
    }
    return jdbc.sql(
            SELECT
                + where
                + " order by (r.status = 'REQUESTED') desc, r.last_activity_at desc limit 500")
        .params(params)
        .query((rs, i) -> row(rs))
        .list();
  }

  /** 학생 한 명의 요청 (최신순, 답변 스레드 포함) */
  List<Request> ofStudent(UUID studentId) {
    List<Request> rows =
        jdbc.sql(SELECT + " where r.student_id = ? order by r.created_at desc limit 200")
            .param(studentId)
            .query((rs, i) -> row(rs))
            .list();
    Map<UUID, List<Reply>> replies = replies(rows.stream().map(Request::id).toList());
    return rows.stream().map(r -> withReplies(r, replies.getOrDefault(r.id(), List.of()))).toList();
  }

  Request get(UUID id) {
    Request r =
        jdbc.sql(SELECT + " where r.id = ?")
            .param(id)
            .query((rs, i) -> row(rs))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "요청사항을 찾을 수 없습니다."));
    return withReplies(r, replies(List.of(id)).getOrDefault(id, List.of()));
  }

  Map<UUID, List<Reply>> replies(List<UUID> requestIds) {
    Map<UUID, List<Reply>> map = new LinkedHashMap<>();
    if (requestIds.isEmpty()) {
      return map;
    }
    jdbc.sql(
            """
            select x.request_id, x.id, x.author_type, x.content, x.created_at, x.author_user_id,
                   m.display_name, ro.code, ro.name,
                   (select g.name from guardian g where g.user_id = x.author_user_id order by g.created_at limit 1)
              from consultation_request_reply x
              left join tenant_member m on m.id = x.author_member_id
              left join tenant_role ro on ro.id = m.role_id
             where x.request_id = any(?)
             order by x.created_at, x.id
            """)
        .param(requestIds.toArray(UUID[]::new))
        .query(
            (rs, i) -> {
              String type = rs.getString(3);
              String name =
                  "STAFF".equals(type)
                      ? staffName(rs.getString(7), rs.getString(8), rs.getString(9))
                      : rs.getString(10) == null ? "보호자" : rs.getString(10);
              map.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>())
                  .add(
                      new Reply(
                          rs.getObject(2, UUID.class),
                          type,
                          name,
                          rs.getString(4),
                          rs.getTimestamp(5).toInstant()));
              return 0;
            })
        .list();
    return map;
  }

  /** 답변 단 직원 이름: 강사는 "○○○ 선생님", 원장은 "○○○ 원장", 그 밖에는 역할 이름 */
  static String staffName(String displayName, String roleCode, String roleName) {
    String name = displayName == null ? "학원" : displayName;
    if ("TEACHER".equals(roleCode)) {
      return name + " 선생님";
    }
    if ("OWNER".equals(roleCode)) {
      return name + " 원장";
    }
    return roleName == null ? name : name + " " + roleName;
  }

  /** 글 한 건을 남기고 요청의 마지막 활동 시각을 갱신한다 */
  void addReply(
      UUID tenantId,
      UUID requestId,
      String authorType,
      UUID authorMemberId,
      UUID authorUserId,
      String content) {
    jdbc.sql(
            """
            insert into consultation_request_reply (tenant_id, request_id, author_type, author_member_id, author_user_id, content)
            values (?, ?, ?, ?, ?, ?)
            """)
        .params(tenantId, requestId, authorType, authorMemberId, authorUserId, content)
        .update();
  }

  /** 행을 잠그고 상태를 읽는다 (없으면 404) */
  String lockStatus(UUID requestId, UUID studentId) {
    return jdbc.sql(
            "select status from consultation_request where id = ?"
                + (studentId == null ? "" : " and student_id = ?")
                + " for update")
        .params(studentId == null ? List.of(requestId) : List.of(requestId, studentId))
        .query(String.class)
        .optional()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "요청사항을 찾을 수 없습니다."));
  }

  static String content(String raw) {
    String c = raw == null ? "" : raw.strip();
    if (c.isEmpty()) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "내용을 입력하세요.");
    }
    if (c.length() > MAX_CONTENT) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "내용은 2000자까지 쓸 수 있습니다.");
    }
    return c;
  }

  private static Request withReplies(Request r, List<Reply> replies) {
    return new Request(
        r.id(),
        r.studentId(),
        r.studentName(),
        r.grade(),
        r.guardianName(),
        r.category(),
        r.title(),
        r.content(),
        r.preferredAt(),
        r.status(),
        r.createdAt(),
        r.lastActivityAt(),
        r.replyCount(),
        r.lastReplyBy(),
        r.requestedByUser(),
        replies);
  }

  private static Request row(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new Request(
        rs.getObject(1, UUID.class),
        rs.getObject(2, UUID.class),
        rs.getString(3),
        rs.getString(4),
        rs.getString(5),
        rs.getString(6),
        rs.getString(7),
        rs.getString(8),
        instant(rs.getTimestamp(9)),
        rs.getString(10),
        instant(rs.getTimestamp(11)),
        instant(rs.getTimestamp(12)),
        rs.getInt(13),
        rs.getString(14),
        rs.getObject(15, UUID.class),
        null);
  }

  static Instant instant(Timestamp ts) {
    return ts == null ? null : ts.toInstant();
  }
}

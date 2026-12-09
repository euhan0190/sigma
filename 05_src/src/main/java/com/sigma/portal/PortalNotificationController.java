package com.sigma.portal;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학부모 포털 상단 알림(종 아이콘). 직원 알림(NotificationController)과 같이 알림을 따로 쌓지 않고 조회 시점 데이터로 만들고, 사용자가 확인한 알림
 * 키만 portal_notification_read에 남긴다.
 *
 * <ul>
 *   <li>REQUEST_REPLY: 선생님 답변이 달린 요청사항 (마지막 글이 직원)
 *   <li>WORKSHEET_NEW / WORKSHEET_GRADED: 받은 학습지, 채점 완료
 *   <li>NOTICE: 최근 14일 공지 (전체 또는 자녀의 반 대상)
 *   <li>INVOICE_DUE: 미납·부분납 청구서
 * </ul>
 *
 * 보호자의 모든 자녀 기준. 학원 직원의 미리보기는 지정한 학생 기준이고 읽음을 저장하지 않는다.
 */
@RestController
@RequestMapping("/api/v1/portal/notifications")
class PortalNotificationController {

  private static final int MAX_ITEMS = 30;

  record Item(
      String key, String type, String title, String body, String link, Instant at, boolean read) {}

  record Inbox(int unread, List<Item> items) {}

  record ReadRequest(@NotNull @Size(max = 50) List<@Size(min = 1, max = 200) String> keys) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  PortalNotificationController(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  @GetMapping
  @Transactional(readOnly = true)
  Inbox list(@RequestParam(required = false) UUID studentId) {
    CurrentUser user = viewer();
    return inbox(user, children(user, studentId));
  }

  /** 읽음 표시 (모두 읽음은 받은 키를 모두 보낸다). 직원 미리보기는 저장하지 않는다 */
  @PostMapping("/read")
  @Transactional
  Inbox markRead(
      @RequestParam(required = false) UUID studentId, @Valid @RequestBody ReadRequest r) {
    CurrentUser user = viewer();
    if (staff(user) && studentId == null) {
      return new Inbox(0, List.of());
    }
    List<UUID> children = children(user, studentId);
    if (!staff(user)) {
      for (String key : r.keys()) {
        jdbc.sql(
                """
                insert into portal_notification_read (tenant_id, user_id, notification_key) values (?, ?, ?)
                on conflict (user_id, notification_key) do nothing
                """)
            .params(user.tenantId(), user.userId(), key)
            .update();
      }
      jdbc.sql(
              "delete from portal_notification_read where user_id = ? and read_at < now() - interval '90 days'")
          .param(user.userId())
          .update();
    }
    return inbox(user, children);
  }

  private Inbox inbox(CurrentUser user, List<UUID> children) {
    List<Item> items = children.isEmpty() ? List.of() : build(children);
    Set<String> read =
        staff(user)
            ? Set.of()
            : Set.copyOf(
                jdbc.sql("select notification_key from portal_notification_read where user_id = ?")
                    .param(user.userId())
                    .query(String.class)
                    .list());
    List<Item> marked =
        items.stream()
            .map(
                n ->
                    new Item(
                        n.key(),
                        n.type(),
                        n.title(),
                        n.body(),
                        n.link(),
                        n.at(),
                        read.contains(n.key())))
            .toList();
    int unread = (int) marked.stream().filter(n -> !n.read()).count();
    return new Inbox(unread, marked);
  }

  private List<Item> build(List<UUID> children) {
    UUID[] ids = children.toArray(UUID[]::new);
    List<Item> list = new ArrayList<>();

    // 선생님 답변이 달린 요청사항 (마지막 글이 직원인 것)
    jdbc.sql(
            """
            select r.id, r.student_id, s.name, x.id, x.content, x.created_at
              from consultation_request r
              join student s on s.id = r.student_id
              join lateral (select y.id, y.author_type, y.content, y.created_at from consultation_request_reply y
                             where y.request_id = r.id order by y.created_at desc, y.id desc limit 1) x on true
             where r.student_id = any(?) and x.author_type = 'STAFF' and x.created_at > now() - interval '30 days'
            """)
        .param(ids)
        .query(
            (rs, i) ->
                list.add(
                    new Item(
                        "REQUEST_REPLY:" + rs.getObject(4, UUID.class),
                        "REQUEST_REPLY",
                        rs.getString(3) + " 요청사항에 답변이 달렸습니다",
                        preview(rs.getString(5)),
                        "/portal/notices?request="
                            + rs.getObject(1, UUID.class)
                            + "&child="
                            + rs.getObject(2, UUID.class),
                        rs.getTimestamp(6).toInstant(),
                        false)))
        .list();

    // 학습지: 새로 받음(SENT), 채점 완료(GRADED)
    jdbc.sql(
            """
            select a.id, a.student_id, s.name, w.title, a.status, a.sent_at, a.graded_at, a.score, a.max_score, a.due_on
              from worksheet_assignment a join worksheet w on w.id = a.worksheet_id join student s on s.id = a.student_id
             where a.student_id = any(?)
               and ((a.status = 'SENT' and a.sent_at > now() - interval '30 days')
                    or (a.status = 'GRADED' and a.graded_at > now() - interval '30 days'))
            """)
        .param(ids)
        .query(
            (rs, i) -> {
              UUID id = rs.getObject(1, UUID.class);
              String link = "/portal/worksheets/" + id + "?child=" + rs.getObject(2, UUID.class);
              if ("SENT".equals(rs.getString(5))) {
                LocalDate due = rs.getObject(10, LocalDate.class);
                list.add(
                    new Item(
                        "WORKSHEET_NEW:" + id,
                        "WORKSHEET_NEW",
                        "새 학습지: " + rs.getString(4),
                        rs.getString(3) + (due == null ? "" : " · " + due + "까지 제출"),
                        link,
                        rs.getTimestamp(6).toInstant(),
                        false));
              } else {
                Timestamp graded = rs.getTimestamp(7);
                String score =
                    rs.getBigDecimal(8) == null
                        ? ""
                        : " · "
                            + rs.getBigDecimal(8).stripTrailingZeros().toPlainString()
                            + "/"
                            + rs.getBigDecimal(9).stripTrailingZeros().toPlainString()
                            + "점";
                list.add(
                    new Item(
                        "WORKSHEET_GRADED:" + id + ":" + graded.toInstant().getEpochSecond(),
                        "WORKSHEET_GRADED",
                        "채점 완료: " + rs.getString(4),
                        rs.getString(3) + score,
                        link,
                        graded.toInstant(),
                        false));
              }
              return 0;
            })
        .list();

    // 최근 14일 공지 (전체 또는 자녀가 수강 중인 반 대상)
    jdbc.sql(
            """
            select n.id, n.title, n.content, coalesce(n.published_at, n.created_at)
              from notice n
             where coalesce(n.published_at, n.created_at) <= now()
               and coalesce(n.published_at, n.created_at) > now() - interval '14 days'
               and (n.target_type = 'ALL' or exists (
                     select 1 from notice_target nt
                       join enrollment e on e.class_group_id = nt.class_group_id and e.end_date is null
                      where nt.notice_id = n.id and e.student_id = any(?)))
            """)
        .param(ids)
        .query(
            (rs, i) ->
                list.add(
                    new Item(
                        "NOTICE:" + rs.getObject(1, UUID.class),
                        "NOTICE",
                        "공지: " + rs.getString(2),
                        preview(rs.getString(3)),
                        "/portal/notices?notice=" + rs.getObject(1, UUID.class),
                        rs.getTimestamp(4).toInstant(),
                        false)))
        .list();

    // 미납·부분납 청구서
    jdbc.sql(
            """
            select i.id, i.student_id, s.name, i.title, i.total_amount - i.paid_amount, i.status, i.due_date, i.issued_at
              from invoice i join student s on s.id = i.student_id
             where i.student_id = any(?) and i.status in ('UNPAID','PARTIAL')
            """)
        .param(ids)
        .query(
            (rs, i) ->
                list.add(
                    new Item(
                        "INVOICE_DUE:" + rs.getObject(1, UUID.class) + ":" + rs.getString(6),
                        "INVOICE_DUE",
                        "납부할 수강료: " + rs.getString(4),
                        String.format(
                            "%s · %,d원 · %s까지",
                            rs.getString(3), rs.getLong(5), rs.getObject(7, LocalDate.class)),
                        "/portal/invoices?child=" + rs.getObject(2, UUID.class),
                        rs.getTimestamp(8).toInstant(),
                        false)))
        .list();

    return list.stream()
        .sorted(Comparator.comparing(Item::at, Comparator.nullsLast(Comparator.reverseOrder())))
        .limit(MAX_ITEMS)
        .toList();
  }

  /** 보호자는 모든 자녀(퇴원 제외), 직원 미리보기는 지정한 학생 */
  private List<UUID> children(CurrentUser user, UUID studentId) {
    if (staff(user)) {
      if (studentId == null) {
        throw new BusinessException(
            ErrorCode.VALIDATION_FAILED, "학부모 화면 미리보기는 학생을 지정해야 합니다 (studentId).");
      }
      boolean exists =
          jdbc.sql("select exists (select 1 from student where id = ?)")
              .param(studentId)
              .query(Boolean.class)
              .single();
      if (!exists) {
        throw new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다.");
      }
      return List.of(studentId);
    }
    return jdbc.sql(
            """
            select distinct s.id from student s
              join student_guardian sg on sg.student_id = s.id
              join guardian g on g.id = sg.guardian_id
             where g.user_id = ? and s.status <> 'WITHDRAWN'
            """)
        .param(user.userId())
        .query(UUID.class)
        .list();
  }

  private CurrentUser viewer() {
    return staff(CurrentUser.require())
        ? guard.read(Permission.STUDENT_READ)
        : guard.read(Permission.PORTAL_READ);
  }

  private static boolean staff(CurrentUser user) {
    return !"GUARDIAN".equals(user.roleCode()) && !"STUDENT".equals(user.roleCode());
  }

  private static String preview(String text) {
    if (text == null) {
      return "";
    }
    String t = text.strip().replaceAll("\\s+", " ");
    return t.length() <= 60 ? t : t.substring(0, 60) + "…";
  }
}

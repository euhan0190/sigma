package com.sigma.dashboard;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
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
import org.springframework.web.bind.annotation.RestController;

/**
 * 상단 알림(종 아이콘). 알림을 따로 쌓지 않고 조회 시점의 실제 데이터로 "지금 확인할 일"을 만든다.
 *
 * <ul>
 *   <li>알림 키 = 종류 + 상황(건수·날짜 등). 직원이 확인하면 그 키를 읽음으로 남기고, 상황이 바뀌면 새 알림으로 다시 보인다
 *   <li>심각도 순(CRITICAL → WARNING → INFO)으로 준다
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/academy/notifications")
class NotificationController {

  static final ZoneId KST = ZoneId.of("Asia/Seoul");
  private static final int POINTS_LOW = 300;

  record Notification(
      String key,
      String code,
      String severity,
      String title,
      String body,
      String link,
      Instant at,
      boolean read) {}

  record Inbox(int unread, List<Notification> items) {}

  record ReadRequest(@NotNull @Size(max = 50) List<@Size(min = 1, max = 200) String> keys) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  NotificationController(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  @GetMapping
  @Transactional(readOnly = true)
  Inbox list() {
    CurrentUser user = guard.read(Permission.DASHBOARD_READ);
    List<Notification> items = build(user);
    Set<String> read =
        Set.copyOf(
            jdbc.sql("select notification_key from member_notification_read where member_id = ?")
                .param(user.memberId())
                .query(String.class)
                .list());
    List<Notification> marked =
        items.stream()
            .map(
                n ->
                    new Notification(
                        n.key(),
                        n.code(),
                        n.severity(),
                        n.title(),
                        n.body(),
                        n.link(),
                        n.at(),
                        read.contains(n.key())))
            .toList();
    int unread = (int) marked.stream().filter(n -> !n.read()).count();
    return new Inbox(unread, marked);
  }

  /** 읽음 표시 (모두 읽음은 받은 키를 모두 보낸다). 90일 지난 읽음 기록은 함께 정리한다. */
  @PostMapping("/read")
  @Transactional
  Inbox markRead(@Valid @RequestBody ReadRequest r) {
    CurrentUser user = guard.read(Permission.DASHBOARD_READ);
    for (String key : r.keys()) {
      jdbc.sql(
              """
              insert into member_notification_read (tenant_id, member_id, notification_key) values (?, ?, ?)
              on conflict (member_id, notification_key) do nothing
              """)
          .params(user.tenantId(), user.memberId(), key)
          .update();
    }
    jdbc.sql(
            "delete from member_notification_read where member_id = ? and read_at < now() - interval '90 days'")
        .param(user.memberId())
        .update();
    return list();
  }

  private List<Notification> build(CurrentUser user) {
    List<Notification> list = new ArrayList<>();
    LocalDate today = LocalDate.now(KST);
    LocalDate month = today.withDayOfMonth(1);

    // 메시지 발송 실패 (최근 7일)
    record Failed(long count, UUID lastId, Instant lastAt) {}
    Failed failed =
        jdbc.sql(
                """
                select count(*), max(r.id::text)::uuid, max(s.created_at)
                  from message_recipient r join message_send s on s.id = r.message_send_id
                 where (r.status = 'FAILED' or s.status = 'FAILED') and s.created_at > now() - interval '7 days'
                """)
            .query(
                (rs, i) ->
                    new Failed(
                        rs.getLong(1),
                        rs.getObject(2, UUID.class),
                        rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toInstant()))
            .single();
    if (failed.count() > 0) {
      list.add(
          note(
              "MESSAGE_FAILED:" + failed.lastId(),
              "MESSAGE_FAILED",
              "CRITICAL",
              "메시지 발송 실패 " + failed.count() + "건",
              "최근 7일 동안 보호자에게 가지 못한 문자·알림톡이 있습니다. 번호와 발송 결과를 확인하세요.",
              "/messages/history",
              failed.lastAt()));
    }

    // 메시지 포인트 부족
    long balance =
        jdbc.sql(
                "select coalesce((select balance_after from message_point_ledger order by created_at desc, id desc limit 1), 0)")
            .query(Long.class)
            .single();
    if (balance < POINTS_LOW) {
      boolean empty = balance <= 0;
      list.add(
          note(
              "POINTS_LOW:" + (empty ? "EMPTY" : "LOW"),
              "POINTS_LOW",
              empty ? "CRITICAL" : "WARNING",
              empty ? "메시지 포인트가 없습니다" : "메시지 포인트 " + balance + "P 남음",
              "포인트가 부족하면 등하원·미납 안내 같은 자동 알림이 발송되지 않습니다. 운영사에 충전을 요청하세요.",
              "/messages/send",
              null));
    }

    // 오늘 등하원 알림 미발송: 대기열에 못 넣었거나(SKIPPED: 연락처·포인트·템플릿 없음)
    // 넣었지만 발송이 실패·취소된 경우(대행사 키·발신번호 미설정, 대행사 거부). OFF(사용 안 함)는 제외
    long skipped =
        jdbc.sql(
                """
                select count(*) from checkin_log c left join message_send m on m.id = c.message_send_id
                 where c.checked_at >= ?
                   and (c.notify_status = 'SKIPPED'
                        or (c.notify_status = 'QUEUED' and m.status in ('FAILED','CANCELED','PARTIAL')))
                """)
            .param(Timestamp.from(today.atStartOfDay(KST).toInstant()))
            .query(Long.class)
            .single();
    if (skipped > 0) {
      list.add(
          note(
              "CHECKIN_SKIPPED:" + today + ":" + skipped,
              "CHECKIN_SKIPPED",
              "WARNING",
              "오늘 등하원 알림 미발송 " + skipped + "건",
              "연락처·포인트·발송 설정 문제로 보호자에게 가지 못한 등하원 알림이 있습니다. 등하원 현황에서 사유를 확인하세요.",
              "/attendance/checkins",
              null));
    }

    // 납부기한이 지난 청구서
    record Overdue(long students, long amount) {}
    Overdue overdue =
        jdbc.sql(
                """
                select count(distinct student_id), coalesce(sum(total_amount - paid_amount), 0) from invoice
                 where status in ('UNPAID','PARTIAL') and due_date < ?
                """)
            .param(today)
            .query((rs, i) -> new Overdue(rs.getLong(1), rs.getLong(2)))
            .single();
    if (overdue.students() > 0) {
      list.add(
          note(
              "INVOICE_OVERDUE:" + today + ":" + overdue.students(),
              "INVOICE_OVERDUE",
              "WARNING",
              "미납 학생 " + overdue.students() + "명",
              String.format("납부기한이 지난 수강료가 %,d원 있습니다. 미납 관리에서 독촉 알림을 보낼 수 있습니다.", overdue.amount()),
              "/billing/overdue",
              null));
    }

    // 이번 달 수강료가 없는 재원생 (월 일괄 청구에서 빠짐)
    long noTuition =
        jdbc.sql(
                """
                select count(*) from student s
                 where s.status = 'ENROLLED'
                   and not exists (select 1 from student_tuition t where t.student_id = s.id
                                     and t.start_month <= ? and (t.end_month is null or t.end_month >= ?))
                """)
            .params(month, month)
            .query(Long.class)
            .single();
    if (noTuition > 0) {
      list.add(
          note(
              "TUITION_MISSING:" + month + ":" + noTuition,
              "TUITION_MISSING",
              "WARNING",
              "수강료 미등록 재원생 " + noTuition + "명",
              "수강료가 없는 학생은 월 일괄 청구에서 빠집니다. 학생별 수강료를 등록하세요.",
              "/billing/tuition",
              null));
    }

    // 구독: 결제 실패·체험 종료 임박
    record Sub(String status, Instant end) {}
    jdbc.sql(
            "select status, current_period_end from subscription where status <> 'CANCELED' order by created_at desc limit 1")
        .query((rs, i) -> new Sub(rs.getString(1), rs.getTimestamp(2).toInstant()))
        .optional()
        .ifPresent(
            sub -> {
              long days = ChronoUnit.DAYS.between(today, sub.end().atZone(KST).toLocalDate());
              if ("PAST_DUE".equals(sub.status())) {
                list.add(
                    note(
                        "SUBSCRIPTION_PAST_DUE:" + sub.end(),
                        "SUBSCRIPTION_PAST_DUE",
                        "CRITICAL",
                        "구독료 결제 실패",
                        "결제수단을 확인하지 않으면 서비스가 정지될 수 있습니다.",
                        "/settings/subscription",
                        null));
              } else if ("TRIAL".equals(sub.status()) && days <= 14) {
                long bucket = days <= 1 ? 1 : days <= 3 ? 3 : days <= 7 ? 7 : 14;
                list.add(
                    note(
                        "TRIAL_ENDING:" + sub.end() + ":" + bucket,
                        "TRIAL_ENDING",
                        days <= 3 ? "WARNING" : "INFO",
                        days <= 0 ? "체험 기간이 오늘 끝납니다" : "체험 기간 " + days + "일 남음",
                        "체험이 끝나기 전에 요금제와 결제수단을 등록하면 끊김 없이 이용할 수 있습니다.",
                        "/settings/subscription",
                        null));
              }
            });

    // 재원생 한도
    Integer limit = guard.limit(user.tenantId(), "STUDENT_LIMIT");
    if (limit != null) {
      long enrolled =
          jdbc.sql("select count(*) from student where status = 'ENROLLED'")
              .query(Long.class)
              .single();
      if (enrolled >= limit * 0.9) {
        boolean full = enrolled >= limit;
        list.add(
            note(
                "STUDENT_LIMIT:" + limit + ":" + (full ? "FULL" : "NEAR"),
                "STUDENT_LIMIT",
                full ? "CRITICAL" : "WARNING",
                full ? "재원생 한도에 도달했습니다" : "재원생 한도 임박 (" + enrolled + "/" + limit + "명)",
                full ? "요금제를 올리지 않으면 학생을 더 등록할 수 없습니다." : "한도에 도달하면 학생을 더 등록할 수 없습니다.",
                "/settings/subscription",
                null));
      }
    }

    // 학부모 요청사항 답변 대기 (상담 조회 권한이 있는 직원만, 최근 30일, 최대 20건)
    if (canReadConsult()) {
      jdbc.sql(
              """
              select r.id, s.name, r.category, r.content, r.last_activity_at
                from consultation_request r join student s on s.id = r.student_id
               where r.status = 'REQUESTED' and r.last_activity_at > now() - interval '30 days'
               order by r.last_activity_at desc
               limit 20
              """)
          .query(
              (rs, i) -> {
                Instant at = rs.getTimestamp(5).toInstant();
                String content = rs.getString(4).strip().replaceAll("\\s+", " ");
                list.add(
                    note(
                        "PARENT_REQUEST:" + rs.getObject(1, UUID.class) + ":" + at.getEpochSecond(),
                        "PARENT_REQUEST",
                        "WARNING",
                        rs.getString(2)
                            + " 학부모 "
                            + ("CONSULT".equals(rs.getString(3)) ? "상담 요청" : "요청사항"),
                        content.length() <= 60 ? content : content.substring(0, 60) + "…",
                        "/requests?id=" + rs.getObject(1, UUID.class),
                        at));
                return 0;
              })
          .list();
    }

    List<String> order = List.of("CRITICAL", "WARNING", "INFO");
    list.sort((a, b) -> order.indexOf(a.severity()) - order.indexOf(b.severity()));
    return list;
  }

  /** 상담 조회 권한이 없으면(사용자 정의 역할 등) 요청사항 알림을 넣지 않는다 */
  private boolean canReadConsult() {
    try {
      guard.read(Permission.CONSULT_READ);
      return true;
    } catch (BusinessException e) {
      return false;
    }
  }

  private static Notification note(
      String key,
      String code,
      String severity,
      String title,
      String body,
      String link,
      Instant at) {
    return new Notification(key, code, severity, title, body, link, at, false);
  }
}

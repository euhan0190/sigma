package com.sigma.consult;

import com.sigma.shared.audit.AuditLogger;
import com.sigma.shared.audit.AuditLogger.ActorType;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학부모 요청사항 — 학원 직원 화면 (커뮤니케이션 > 요청사항, 학생 상세).
 *
 * <ul>
 *   <li>상태: REQUESTED(답변 대기) → ANSWERED(답변함) → DONE(완료). 학부모가 추가 글을 달면 다시 REQUESTED
 *   <li>답변을 달면 ANSWERED가 되고 학부모 포털 알림에 뜬다
 *   <li>조회 CONSULT_READ, 답변·상태 변경 CONSULT_WRITE (강사·직원 기본 권한에 포함)
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/academy")
class ParentRequestController {

  record RequestRow(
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
      String lastReplyBy) {}

  record RequestDetail(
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
      List<ParentRequests.Reply> replies) {}

  record Summary(int requested, int answered, int done) {}

  record ReplyInput(
      @NotBlank(message = "답변 내용을 입력하세요") @Size(max = 2000, message = "답변은 2000자까지 쓸 수 있습니다")
          String content) {}

  record StatusInput(
      @NotNull(message = "상태를 선택하세요") @Pattern(regexp = "REQUESTED|ANSWERED|DONE") String status) {}

  private final ParentRequests requests;
  private final AccessGuard guard;
  private final AuditLogger audit;

  ParentRequestController(ParentRequests requests, AccessGuard guard, AuditLogger audit) {
    this.requests = requests;
    this.guard = guard;
    this.audit = audit;
  }

  @GetMapping("/parent-requests")
  @Transactional(readOnly = true)
  List<RequestRow> list(
      @RequestParam(required = false) String status,
      @RequestParam(required = false) UUID studentId,
      @RequestParam(required = false) String q) {
    guard.read(Permission.CONSULT_READ);
    if (status != null
        && !status.isBlank()
        && !List.of("REQUESTED", "ANSWERED", "DONE", "CANCELED").contains(status)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "알 수 없는 상태입니다: " + status);
    }
    return requests.list(status == null || status.isBlank() ? null : status, studentId, q).stream()
        .map(ParentRequestController::row)
        .toList();
  }

  @GetMapping("/parent-requests/summary")
  @Transactional(readOnly = true)
  Summary summary() {
    guard.read(Permission.CONSULT_READ);
    Map<String, Object> m =
        requests
            .jdbc()
            .sql(
                """
                select count(*) filter (where status = 'REQUESTED') as requested,
                       count(*) filter (where status = 'ANSWERED') as answered,
                       count(*) filter (where status = 'DONE') as done
                  from consultation_request
                """)
            .query()
            .singleRow();
    return new Summary(
        ((Number) m.get("requested")).intValue(),
        ((Number) m.get("answered")).intValue(),
        ((Number) m.get("done")).intValue());
  }

  @GetMapping("/parent-requests/{id}")
  @Transactional(readOnly = true)
  RequestDetail get(@PathVariable UUID id) {
    guard.read(Permission.CONSULT_READ);
    return detail(requests.get(id));
  }

  /** 답변 등록 → 답변함(ANSWERED). 완료·취소된 요청에도 답할 수 있고, 그때도 답변함으로 돌아간다 */
  @PostMapping("/parent-requests/{id}/replies")
  @Transactional
  RequestDetail reply(@PathVariable UUID id, @Valid @RequestBody ReplyInput r) {
    CurrentUser user = guard.write(Permission.CONSULT_WRITE);
    String content = ParentRequests.content(r.content());
    requests.lockStatus(id, null);
    requests.addReply(user.tenantId(), id, "STAFF", user.memberId(), user.userId(), content);
    requests
        .jdbc()
        .sql(
            """
            update consultation_request
               set status = 'ANSWERED', answered_at = now(), closed_at = null, last_activity_at = now(), updated_at = now()
             where id = ?
            """)
        .param(id)
        .update();
    audit.record(
        ActorType.USER,
        user.userId(),
        user.tenantId(),
        "PARENT_REQUEST_REPLY",
        "CONSULTATION_REQUEST",
        id,
        Map.of("length", content.length()));
    return detail(requests.get(id));
  }

  @PutMapping("/parent-requests/{id}/status")
  @Transactional
  RequestDetail status(@PathVariable UUID id, @Valid @RequestBody StatusInput r) {
    CurrentUser user = guard.write(Permission.CONSULT_WRITE);
    String before = requests.lockStatus(id, null);
    requests
        .jdbc()
        .sql(
            """
            update consultation_request
               set status = ?, closed_at = case when ? = 'DONE' then now() else null end, updated_at = now()
             where id = ?
            """)
        .params(r.status(), r.status(), id)
        .update();
    audit.record(
        ActorType.USER,
        user.userId(),
        user.tenantId(),
        "PARENT_REQUEST_STATUS",
        "CONSULTATION_REQUEST",
        id,
        Map.of("from", before, "to", r.status()));
    return detail(requests.get(id));
  }

  /** 학생 상세의 '학부모 요청사항' (답변 스레드 포함, 최신순) */
  @GetMapping("/students/{studentId}/parent-requests")
  @Transactional(readOnly = true)
  List<RequestDetail> ofStudent(@PathVariable UUID studentId) {
    guard.read(Permission.CONSULT_READ);
    return requests.ofStudent(studentId).stream().map(ParentRequestController::detail).toList();
  }

  private static RequestRow row(ParentRequests.Request r) {
    return new RequestRow(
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
        r.lastReplyBy());
  }

  private static RequestDetail detail(ParentRequests.Request r) {
    return new RequestDetail(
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
        r.replies() == null ? List.of() : r.replies());
  }
}

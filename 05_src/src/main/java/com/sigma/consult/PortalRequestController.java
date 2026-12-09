package com.sigma.consult;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학부모 포털 — 소통 > 요청사항 (FR-PT-006).
 *
 * <ul>
 *   <li>보호자(·학생 계정)는 자기 자녀의 요청만 보고 쓴다. 다른 집 자녀는 404
 *   <li>학원 직원의 '학부모 화면 미리보기'는 읽기만 한다 (작성 403)
 *   <li>추가 글을 달면 다시 답변 대기(REQUESTED)가 된다. 답변 대기 중에만 취소할 수 있다
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/portal/children/{studentId}/requests")
class PortalRequestController {

  record PortalReply(
      UUID id, String authorType, String authorName, String content, Instant createdAt) {}

  record PortalRequest(
      UUID id,
      String category,
      String title,
      String content,
      Instant preferredAt,
      String status,
      Instant createdAt,
      Instant lastActivityAt,
      List<PortalReply> replies) {}

  record CreateInput(
      String category,
      @Size(max = 100, message = "제목은 100자까지 쓸 수 있습니다") String title,
      @NotBlank(message = "내용을 입력하세요") @Size(max = 2000, message = "내용은 2000자까지 쓸 수 있습니다")
          String content,
      Instant preferredAt) {}

  record ReplyInput(
      @NotBlank(message = "내용을 입력하세요") @Size(max = 2000, message = "내용은 2000자까지 쓸 수 있습니다")
          String content) {}

  private final ParentRequests requests;
  private final AccessGuard guard;

  PortalRequestController(ParentRequests requests, AccessGuard guard) {
    this.requests = requests;
    this.guard = guard;
  }

  @GetMapping
  @Transactional(readOnly = true)
  List<PortalRequest> list(@PathVariable UUID studentId) {
    CurrentUser user = viewer();
    requireChild(user, studentId);
    return requests.ofStudent(studentId).stream().map(r -> view(user, r)).toList();
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  PortalRequest create(@PathVariable UUID studentId, @Valid @RequestBody CreateInput r) {
    CurrentUser user = writer();
    requireChild(user, studentId);
    String category = r.category() == null || r.category().isBlank() ? "CONSULT" : r.category();
    if (!ParentRequests.CATEGORIES.contains(category)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "요청 유형을 선택하세요.");
    }
    String content = ParentRequests.content(r.content());
    String title = r.title() == null || r.title().isBlank() ? null : r.title().strip();
    UUID guardianId =
        requests
            .jdbc()
            .sql(
                """
                select g.id from guardian g join student_guardian sg on sg.guardian_id = g.id
                 where g.user_id = ? and sg.student_id = ? order by sg.is_primary desc limit 1
                """)
            .params(user.userId(), studentId)
            .query(UUID.class)
            .optional()
            .orElse(null);
    UUID id =
        requests
            .jdbc()
            .sql(
                """
                insert into consultation_request (tenant_id, student_id, guardian_id, preferred_at, content, status,
                                                  category, title, requested_by_user, last_activity_at)
                values (?, ?, ?, ?, ?, 'REQUESTED', ?, ?, ?, now()) returning id
                """)
            .params(
                user.tenantId(),
                studentId,
                guardianId,
                r.preferredAt() == null
                    ? null
                    : OffsetDateTime.ofInstant(r.preferredAt(), ZoneOffset.UTC),
                content,
                category,
                title,
                user.userId())
            .query(UUID.class)
            .single();
    return view(user, requests.get(id));
  }

  /** 추가 글 → 다시 답변 대기 */
  @PostMapping("/{id}/replies")
  @Transactional
  PortalRequest reply(
      @PathVariable UUID studentId, @PathVariable UUID id, @Valid @RequestBody ReplyInput r) {
    CurrentUser user = writer();
    requireChild(user, studentId);
    String content = ParentRequests.content(r.content());
    requests.lockStatus(id, studentId);
    requests.addReply(user.tenantId(), id, "GUARDIAN", null, user.userId(), content);
    requests
        .jdbc()
        .sql(
            """
            update consultation_request
               set status = 'REQUESTED', closed_at = null, last_activity_at = now(), updated_at = now()
             where id = ?
            """)
        .param(id)
        .update();
    return view(user, requests.get(id));
  }

  /** 답변 대기 중인 요청만 취소할 수 있다 */
  @PostMapping("/{id}/cancel")
  @Transactional
  PortalRequest cancel(@PathVariable UUID studentId, @PathVariable UUID id) {
    CurrentUser user = writer();
    requireChild(user, studentId);
    String status = requests.lockStatus(id, studentId);
    if (!"REQUESTED".equals(status)) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "답변 대기 중인 요청만 취소할 수 있습니다.");
    }
    requests
        .jdbc()
        .sql(
            """
            update consultation_request
               set status = 'CANCELED', closed_at = now(), last_activity_at = now(), updated_at = now()
             where id = ?
            """)
        .param(id)
        .update();
    return view(user, requests.get(id));
  }

  private static PortalRequest view(CurrentUser user, ParentRequests.Request r) {
    List<PortalReply> replies =
        (r.replies() == null ? List.<ParentRequests.Reply>of() : r.replies())
            .stream()
                .map(
                    x ->
                        new PortalReply(
                            x.id(),
                            x.authorType(),
                            "GUARDIAN".equals(x.authorType()) ? "나" : x.authorName(),
                            x.content(),
                            x.createdAt()))
                .toList();
    return new PortalRequest(
        r.id(),
        r.category(),
        r.title(),
        r.content(),
        r.preferredAt(),
        r.status(),
        r.createdAt(),
        r.lastActivityAt(),
        replies);
  }

  // ---------------------------------------------------------------------
  // 접근 확인 (PortalController와 같은 규칙)
  // ---------------------------------------------------------------------
  private CurrentUser viewer() {
    return staff(CurrentUser.require())
        ? guard.read(Permission.STUDENT_READ)
        : guard.read(Permission.PORTAL_READ);
  }

  private CurrentUser writer() {
    if (staff(CurrentUser.require())) {
      throw new BusinessException(ErrorCode.PERMISSION_DENIED, "미리보기에서는 요청을 쓸 수 없습니다.");
    }
    return guard.write(Permission.PORTAL_REQUEST);
  }

  private static boolean staff(CurrentUser user) {
    return !"GUARDIAN".equals(user.roleCode()) && !"STUDENT".equals(user.roleCode());
  }

  /** 로그인한 보호자의 자녀인지 확인한다. 아니면(다른 집 자녀 포함) 404. 직원 미리보기는 학원 학생인지(RLS)만 본다 */
  private void requireChild(CurrentUser user, UUID studentId) {
    boolean ok =
        staff(user)
            ? requests
                .jdbc()
                .sql("select exists (select 1 from student where id = ?)")
                .param(studentId)
                .query(Boolean.class)
                .single()
            : requests
                .jdbc()
                .sql(
                    """
                    select exists (select 1 from guardian g join student_guardian sg on sg.guardian_id = g.id
                                     join student s on s.id = sg.student_id
                                    where g.user_id = ? and sg.student_id = ? and s.status <> 'WITHDRAWN')
                    """)
                .params(user.userId(), studentId)
                .query(Boolean.class)
                .single();
    if (!ok) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "자녀 정보를 찾을 수 없습니다.");
    }
  }
}

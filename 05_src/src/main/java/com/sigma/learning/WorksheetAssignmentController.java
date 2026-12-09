package com.sigma.learning;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 보낸 학습지의 제출 확인·채점 (학원). 서술형과 사진 제출은 선생님이 문항별 점수를 매긴다. */
@RestController
@RequestMapping("/api/v1/academy")
class WorksheetAssignmentController {

  private static final String FEATURE = "LEARNING";

  record QuestionResult(
      UUID id,
      int no,
      String type,
      String stem,
      List<String> choices,
      String answer,
      String explanation,
      int points,
      WorksheetStore.Response response) {}

  record AssignmentDetail(
      UUID id,
      UUID worksheetId,
      String worksheetTitle,
      UUID studentId,
      String studentName,
      String grade,
      String answerMode,
      String status,
      Instant sentAt,
      LocalDate dueOn,
      Instant submittedAt,
      Instant gradedAt,
      Double score,
      Double maxScore,
      boolean autoGraded,
      String feedback,
      List<WorksheetStore.FileRef> files,
      List<QuestionResult> questions) {}

  record ScoreInput(@NotNull UUID questionId, @NotNull @DecimalMin("0") BigDecimal score) {}

  record Grade(
      @NotNull @Size(max = 100) List<@Valid ScoreInput> scores,
      @Size(max = 2000) String feedback) {}

  private final WorksheetStore store;
  private final AccessGuard guard;

  WorksheetAssignmentController(WorksheetStore store, AccessGuard guard) {
    this.store = store;
    this.guard = guard;
  }

  private JdbcClient jdbc() {
    return store.jdbc();
  }

  @GetMapping("/worksheet-assignments")
  @Transactional(readOnly = true)
  List<WorksheetStore.AssignmentRow> list(
      @RequestParam(required = false) String status,
      @RequestParam(required = false) UUID worksheetId) {
    guard.read(Permission.LEARNING_READ);
    if (status != null && !List.of("SENT", "SUBMITTED", "GRADED").contains(status)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "상태 값이 올바르지 않습니다.");
    }
    return jdbc()
        .sql(
            WorksheetStore.ASSIGNMENT_SELECT
                + """
                 where (?::text is null or a.status = ?) and (?::uuid is null or a.worksheet_id = ?)
                 order by a.submitted_at desc nulls last, a.sent_at desc
                """)
        .params(status, status, worksheetId, worksheetId)
        .query((rs, i) -> WorksheetStore.assignmentRow(rs))
        .list();
  }

  @GetMapping("/worksheet-assignments/{id}")
  @Transactional(readOnly = true)
  AssignmentDetail get(@PathVariable UUID id) {
    guard.read(Permission.LEARNING_READ);
    return detail(id);
  }

  @PutMapping("/worksheet-assignments/{id}/grade")
  @Transactional
  AssignmentDetail grade(@PathVariable UUID id, @Valid @RequestBody Grade r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    AssignmentDetail current = detail(id);
    if ("SENT".equals(current.status())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "아직 제출하지 않은 학습지는 채점할 수 없습니다.");
    }
    Map<UUID, BigDecimal> given = new HashMap<>();
    for (ScoreInput s : r.scores()) {
      given.put(s.questionId(), s.score());
    }
    BigDecimal total = BigDecimal.ZERO;
    for (QuestionResult q : current.questions()) {
      BigDecimal score = given.get(q.id());
      if (score == null) {
        score =
            q.response() == null || q.response().score() == null
                ? null
                : BigDecimal.valueOf(q.response().score());
      }
      if (score == null) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, q.no() + "번 문항의 점수를 입력하세요.");
      }
      if (score.compareTo(BigDecimal.valueOf(q.points())) > 0) {
        throw new BusinessException(
            ErrorCode.VALIDATION_FAILED, q.no() + "번 문항은 " + q.points() + "점까지 줄 수 있습니다.");
      }
      Boolean correct =
          given.containsKey(q.id())
              ? Boolean.valueOf(
                  q.points() > 0 && score.compareTo(BigDecimal.valueOf(q.points())) >= 0)
              : q.response() == null ? null : q.response().isCorrect();
      jdbc()
          .sql(
              """
              insert into worksheet_answer (tenant_id, assignment_id, question_id, answer_text, is_correct, score)
              values (?, ?, ?, null, ?, ?)
              on conflict (assignment_id, question_id) do update set is_correct = excluded.is_correct, score = excluded.score
              """)
          .params(user.tenantId(), id, q.id(), correct, score)
          .update();
      total = total.add(score);
    }
    jdbc()
        .sql(
            """
            update worksheet_assignment set status = 'GRADED', score = ?, graded_at = now(), graded_by = ?, feedback = ?,
                   auto_graded = false
             where id = ?
            """)
        .params(
            total,
            user.memberId(),
            r.feedback() == null || r.feedback().isBlank() ? null : r.feedback().strip(),
            id)
        .update();
    return detail(id);
  }

  @DeleteMapping("/worksheet-assignments/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void cancel(@PathVariable UUID id) {
    guard.write(Permission.LEARNING_WRITE, FEATURE);
    AssignmentDetail current = detail(id);
    if (!"SENT".equals(current.status())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "이미 제출한 학습지는 보내기를 취소할 수 없습니다.");
    }
    jdbc().sql("delete from worksheet_assignment where id = ?").param(id).update();
  }

  @GetMapping("/worksheet-files/{fileId}")
  @Transactional(readOnly = true)
  ResponseEntity<byte[]> file(@PathVariable UUID fileId) {
    guard.read(Permission.LEARNING_READ);
    return download(store.file(fileId));
  }

  AssignmentDetail detail(UUID id) {
    WorksheetStore.AssignmentRow row =
        jdbc()
            .sql(WorksheetStore.ASSIGNMENT_SELECT + " where a.id = ?")
            .param(id)
            .query((rs, i) -> WorksheetStore.assignmentRow(rs))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "보낸 학습지를 찾을 수 없습니다."));
    String feedback =
        jdbc()
            .sql("select feedback from worksheet_assignment where id = ?")
            .param(id)
            .query(String.class)
            .optional()
            .orElse(null);
    Map<UUID, WorksheetStore.Response> responses = store.responses(id);
    List<QuestionResult> questions =
        store.questions(row.worksheetId()).stream()
            .map(
                q ->
                    new QuestionResult(
                        q.id(),
                        q.no(),
                        q.type(),
                        q.stem(),
                        q.choices(),
                        q.answer(),
                        q.explanation(),
                        q.points(),
                        responses.get(q.id())))
            .toList();
    return new AssignmentDetail(
        row.id(),
        row.worksheetId(),
        row.worksheetTitle(),
        row.studentId(),
        row.studentName(),
        row.grade(),
        row.answerMode(),
        row.status(),
        row.sentAt(),
        row.dueOn(),
        row.submittedAt(),
        row.gradedAt(),
        row.score(),
        row.maxScore(),
        row.autoGraded(),
        feedback,
        store.submissionFiles(id),
        questions);
  }

  /** 이미지는 바로 보기(inline), 그 밖은 내려받기. 내용 추측(sniffing)은 막는다 */
  static ResponseEntity<byte[]> download(WorksheetStore.StoredFile f) {
    boolean image = f.contentType().startsWith("image/");
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(f.contentType()))
        .header("X-Content-Type-Options", "nosniff")
        .header(HttpHeaders.CACHE_CONTROL, "private, max-age=300")
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            (image ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(f.fileName(), java.nio.charset.StandardCharsets.UTF_8)
                .build()
                .toString())
        .body(f.data());
  }
}

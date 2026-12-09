package com.sigma.learning;

import com.sigma.ai.LlmGateway;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.type.TypeReference;

/**
 * 학부모 포털 — 받은 학습지 풀기·제출.
 *
 * <ul>
 *   <li>보호자·학생 계정은 자기 자녀(자기)의 학습지만 본다(다른 집은 404). 학원 직원은 미리보기로 읽기만 한다
 *   <li>TEXT 방식: 문항별 답을 글자로 제출 → 객관식·단답형은 바로 채점. 서술형이 있으면 선생님 채점을 기다린다
 *   <li>IMAGE 방식: 풀이 사진(1장 이상)을 제출 → 선생님이 채점한다
 *   <li>정답·풀이는 제출한 뒤에만 보여준다
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/portal/children/{studentId}")
class PortalWorksheetController {

  private static final int MAX_FILES = 5;

  record WorksheetItem(
      UUID id,
      String title,
      String subjectName,
      int questionCount,
      String answerMode,
      String status,
      Instant sentAt,
      LocalDate dueOn,
      Instant submittedAt,
      Double score,
      Double maxScore) {}

  record PortalQuestion(
      UUID id,
      int no,
      String type,
      String stem,
      List<String> choices,
      int points,
      String myAnswer,
      Boolean isCorrect,
      Double score,
      String correctAnswer,
      String explanation) {}

  record PortalWorksheet(
      UUID id,
      String title,
      String subjectName,
      String answerMode,
      String status,
      LocalDate dueOn,
      Instant submittedAt,
      Double score,
      Double maxScore,
      String feedback,
      List<WorksheetStore.FileRef> files,
      List<PortalQuestion> questions) {}

  record AnswerInput(UUID questionId, String answerText) {}

  /** 포털 학습지 메뉴를 보여 줄지 (학원 AI 키가 켜져 있을 때만) */
  record Feature(boolean enabled) {}

  private final WorksheetStore store;
  private final AccessGuard guard;
  private final LlmGateway gateway;

  PortalWorksheetController(WorksheetStore store, AccessGuard guard, LlmGateway gateway) {
    this.store = store;
    this.guard = guard;
    this.gateway = gateway;
  }

  @GetMapping("/worksheet-feature")
  @Transactional(readOnly = true)
  Feature feature(@PathVariable UUID studentId) {
    CurrentUser user = viewer();
    requireChild(user, studentId);
    return new Feature(gateway.enabled(user.tenantId()));
  }

  /** 학원이 AI 키를 끄면 포털 학습지도 닫는다 (목록은 비우고, 열기·제출은 409) */
  private void requireAiEnabled(CurrentUser user) {
    if (!gateway.enabled(user.tenantId())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "학원에서 AI 학습지를 쓰지 않고 있습니다.");
    }
  }

  private JdbcClient jdbc() {
    return store.jdbc();
  }

  @GetMapping("/worksheets")
  @Transactional(readOnly = true)
  List<WorksheetItem> list(@PathVariable UUID studentId) {
    CurrentUser user = viewer();
    requireChild(user, studentId);
    if (!gateway.enabled(user.tenantId())) {
      return List.of();
    }
    return jdbc()
        .sql(
            """
            select a.id, w.title, s.name, (select count(*) from worksheet_question q where q.worksheet_id = w.id),
                   a.answer_mode, a.status, a.sent_at, a.due_on, a.submitted_at, a.score, a.max_score
              from worksheet_assignment a join worksheet w on w.id = a.worksheet_id join subject s on s.id = w.subject_id
             where a.student_id = ?
             order by (a.status = 'SENT') desc, a.sent_at desc
            """)
        .param(studentId)
        .query(
            (rs, i) ->
                new WorksheetItem(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getInt(4),
                    rs.getString(5),
                    rs.getString(6),
                    WorksheetStore.instant(rs.getTimestamp(7)),
                    rs.getObject(8, LocalDate.class),
                    WorksheetStore.instant(rs.getTimestamp(9)),
                    WorksheetStore.number(rs.getBigDecimal(10)),
                    WorksheetStore.number(rs.getBigDecimal(11))))
        .list();
  }

  @GetMapping("/worksheets/{assignmentId}")
  @Transactional(readOnly = true)
  PortalWorksheet get(@PathVariable UUID studentId, @PathVariable UUID assignmentId) {
    CurrentUser user = viewer();
    requireChild(user, studentId);
    requireAiEnabled(user);
    return view(studentId, assignmentId);
  }

  @PostMapping(value = "/worksheets/{assignmentId}/submit", consumes = "multipart/form-data")
  @Transactional
  PortalWorksheet submit(
      @PathVariable UUID studentId,
      @PathVariable UUID assignmentId,
      @RequestParam(required = false) String answers,
      @RequestPart(name = "files", required = false) List<MultipartFile> files) {
    CurrentUser user = CurrentUser.require();
    if (staff(user)) {
      throw new BusinessException(ErrorCode.PERMISSION_DENIED, "미리보기에서는 제출할 수 없습니다.");
    }
    user = guard.write(Permission.PORTAL_REQUEST);
    requireChild(user, studentId);
    requireAiEnabled(user);
    record Target(UUID worksheetId, String answerMode, String status) {}
    Target t =
        jdbc()
            .sql(
                "select worksheet_id, answer_mode, status from worksheet_assignment where id = ? and student_id = ? for update")
            .params(assignmentId, studentId)
            .query(
                (rs, i) ->
                    new Target(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학습지를 찾을 수 없습니다."));
    if (!"SENT".equals(t.status())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "이미 제출한 학습지입니다.");
    }
    List<MultipartFile> uploads =
        files == null ? List.of() : files.stream().filter(f -> f != null && !f.isEmpty()).toList();
    if (uploads.size() > MAX_FILES) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED, "사진은 " + MAX_FILES + "장까지 올릴 수 있습니다.");
    }
    boolean imageMode = "IMAGE".equals(t.answerMode());
    if (imageMode && uploads.isEmpty()) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "풀이 사진을 1장 이상 첨부하세요.");
    }
    Map<UUID, String> given = new HashMap<>();
    if (answers != null && !answers.isBlank()) {
      List<AnswerInput> parsed;
      try {
        parsed = WorksheetStore.JSON.readValue(answers, new TypeReference<List<AnswerInput>>() {});
      } catch (RuntimeException ex) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "답안 형식이 올바르지 않습니다.");
      }
      for (AnswerInput a : parsed) {
        if (a.questionId() != null && a.answerText() != null) {
          String text = a.answerText().strip();
          given.put(a.questionId(), text.length() > 4000 ? text.substring(0, 4000) : text);
        }
      }
    }
    // 파일 형식 검사를 먼저 끝낸다
    List<String> types = new ArrayList<>();
    for (MultipartFile f : uploads) {
      types.add(WorksheetStore.contentType(f, WorksheetStore.IMAGE_TYPES, "풀이 사진"));
    }

    boolean needsTeacher = imageMode;
    BigDecimal total = BigDecimal.ZERO;
    for (WorksheetStore.QuestionView q : store.questions(t.worksheetId())) {
      String answer = given.get(q.id());
      Boolean correct = imageMode ? null : AutoGrader.grade(q.type(), q.answer(), answer);
      BigDecimal score = null;
      if (correct != null) {
        score = correct ? BigDecimal.valueOf(q.points()) : BigDecimal.ZERO;
        total = total.add(score);
      } else {
        needsTeacher = true;
      }
      jdbc()
          .sql(
              """
              insert into worksheet_answer (tenant_id, assignment_id, question_id, answer_text, is_correct, score)
              values (?, ?, ?, ?, ?, ?)
              """)
          .params(user.tenantId(), assignmentId, q.id(), answer, correct, score)
          .update();
    }
    for (int i = 0; i < uploads.size(); i++) {
      MultipartFile f = uploads.get(i);
      store.saveFile(
          user.tenantId(),
          "SUBMISSION",
          assignmentId,
          f.getOriginalFilename(),
          types.get(i),
          WorksheetController.bytes(f),
          user.userId());
    }
    jdbc()
        .sql(
            """
            update worksheet_assignment
               set status = ?, submitted_at = now(), submitted_by_user = ?, score = ?, auto_graded = ?,
                   graded_at = case when ? then null else now() end
             where id = ?
            """)
        .params(
            needsTeacher ? "SUBMITTED" : "GRADED",
            user.userId(),
            needsTeacher ? null : total,
            !needsTeacher,
            needsTeacher,
            assignmentId)
        .update();
    return view(studentId, assignmentId);
  }

  @GetMapping("/worksheet-files/{fileId}")
  @Transactional(readOnly = true)
  ResponseEntity<byte[]> file(@PathVariable UUID studentId, @PathVariable UUID fileId) {
    CurrentUser user = viewer();
    requireChild(user, studentId);
    boolean mine =
        jdbc()
            .sql(
                """
                select exists (select 1 from learning_file f join worksheet_assignment a on a.id = f.owner_id
                                where f.id = ? and f.owner_type = 'SUBMISSION' and a.student_id = ?)
                """)
            .params(fileId, studentId)
            .query(Boolean.class)
            .single();
    if (!mine) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "파일을 찾을 수 없습니다.");
    }
    return WorksheetAssignmentController.download(store.file(fileId));
  }

  private PortalWorksheet view(UUID studentId, UUID assignmentId) {
    record Head(
        UUID worksheetId,
        String title,
        String subjectName,
        String answerMode,
        String status,
        LocalDate dueOn,
        Instant submittedAt,
        Double score,
        Double maxScore,
        String feedback) {}
    Head h =
        jdbc()
            .sql(
                """
                select a.worksheet_id, w.title, s.name, a.answer_mode, a.status, a.due_on, a.submitted_at, a.score,
                       a.max_score, a.feedback
                  from worksheet_assignment a join worksheet w on w.id = a.worksheet_id join subject s on s.id = w.subject_id
                 where a.id = ? and a.student_id = ?
                """)
            .params(assignmentId, studentId)
            .query(
                (rs, i) ->
                    new Head(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getObject(6, LocalDate.class),
                        WorksheetStore.instant(rs.getTimestamp(7)),
                        WorksheetStore.number(rs.getBigDecimal(8)),
                        WorksheetStore.number(rs.getBigDecimal(9)),
                        rs.getString(10)))
            .optional()
            .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학습지를 찾을 수 없습니다."));
    boolean done = !"SENT".equals(h.status());
    boolean graded = "GRADED".equals(h.status());
    Map<UUID, WorksheetStore.Response> responses = store.responses(assignmentId);
    List<PortalQuestion> questions =
        store.questions(h.worksheetId()).stream()
            .map(
                q -> {
                  WorksheetStore.Response r = responses.get(q.id());
                  return new PortalQuestion(
                      q.id(),
                      q.no(),
                      q.type(),
                      q.stem(),
                      q.choices(),
                      q.points(),
                      r == null ? null : r.answerText(),
                      done && r != null ? r.isCorrect() : null,
                      done && r != null ? r.score() : null,
                      done ? q.answer() : null,
                      done ? q.explanation() : null);
                })
            .toList();
    return new PortalWorksheet(
        assignmentId,
        h.title(),
        h.subjectName(),
        h.answerMode(),
        h.status(),
        h.dueOn(),
        h.submittedAt(),
        h.score(),
        h.maxScore(),
        graded ? h.feedback() : null,
        store.submissionFiles(assignmentId),
        questions);
  }

  // ---------------------------------------------------------------------
  // 접근 확인 (PortalController와 같은 규칙)
  // ---------------------------------------------------------------------
  private CurrentUser viewer() {
    return staff(CurrentUser.require())
        ? guard.read(Permission.STUDENT_READ)
        : guard.read(Permission.PORTAL_READ);
  }

  private static boolean staff(CurrentUser user) {
    return !"GUARDIAN".equals(user.roleCode()) && !"STUDENT".equals(user.roleCode());
  }

  /** 로그인한 보호자의 자녀인지 확인한다. 아니면(다른 집 자녀 포함) 404. 직원 미리보기는 학원 학생인지(RLS)만 본다 */
  private void requireChild(CurrentUser user, UUID studentId) {
    boolean ok =
        staff(user)
            ? jdbc()
                .sql("select exists (select 1 from student where id = ?)")
                .param(studentId)
                .query(Boolean.class)
                .single()
            : jdbc()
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

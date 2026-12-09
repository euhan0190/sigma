package com.sigma.learning;

import com.sigma.ai.LlmGateway;
import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * AI 학습지: 교과과정 단원 또는 첨부 자료로 문항을 자동 생성하고, 선생님이 다듬어 학생에게 보낸다.
 *
 * <ul>
 *   <li>생성: AI 호출(수십 초)은 DB 트랜잭션 밖에서 하고, 결과만 짧은 트랜잭션으로 저장한다
 *   <li>이미 보낸 학습지는 문항을 바꿀 수 없다(복사해서 고친다). 제출이 있는 학습지는 지울 수 없다
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/academy/worksheets")
class WorksheetController {

  private static final String FEATURE = "LEARNING";

  record WorksheetRow(
      UUID id,
      String title,
      String subjectName,
      String grade,
      String level,
      String source,
      int questionCount,
      int totalPoints,
      Instant createdAt,
      String createdBy,
      int sentCount,
      int submittedCount,
      int gradedCount) {}

  record QuestionEdit(
      String type,
      String stem,
      List<String> choices,
      String answer,
      String explanation,
      String level,
      Integer points) {}

  record UpdateWorksheet(
      @NotBlank(message = "제목을 입력하세요") @Size(max = 100) String title,
      @NotEmpty(message = "문항이 하나 이상 있어야 합니다") @Size(max = 50) List<QuestionEdit> questions) {}

  record Send(
      @NotEmpty(message = "받을 학생을 선택하세요") @Size(max = 500) List<UUID> studentIds,
      @NotNull @Pattern(regexp = "TEXT|IMAGE", message = "답 제출 방식을 선택하세요") String answerMode,
      LocalDate dueOn) {}

  record SendResult(int sent, int skipped) {}

  private final WorksheetStore store;
  private final WorksheetAi ai;
  private final LlmGateway gateway;
  private final AccessGuard guard;
  private final TransactionTemplate tx;

  WorksheetController(
      WorksheetStore store,
      WorksheetAi ai,
      LlmGateway gateway,
      AccessGuard guard,
      PlatformTransactionManager transactionManager) {
    this.store = store;
    this.ai = ai;
    this.gateway = gateway;
    this.guard = guard;
    this.tx = new TransactionTemplate(transactionManager);
  }

  private JdbcClient jdbc() {
    return store.jdbc();
  }

  /** AI 키가 꺼진 학원은 AI 학습지를 만들거나 보낼 수 없다 (이미 받은 답안 채점·조회는 그대로) */
  private void requireAiEnabled(CurrentUser user) {
    if (!gateway.enabled(user.tenantId())) {
      throw new BusinessException(ErrorCode.INVALID_STATE, AI_OFF_MESSAGE);
    }
  }

  static final String AI_OFF_MESSAGE =
      "AI 연동이 꺼져 있어 AI 학습지를 쓸 수 없습니다. 학원 설정 > AI 연동에서 API 키를 등록하세요.";

  @GetMapping("/ai-status")
  LlmGateway.AiStatus aiStatus() {
    CurrentUser user = guard.read(Permission.LEARNING_READ);
    return gateway.status(user.tenantId());
  }

  // ---------------------------------------------------------------------
  // 생성
  // ---------------------------------------------------------------------
  @PostMapping(value = "/generate", consumes = "multipart/form-data")
  @ResponseStatus(HttpStatus.CREATED)
  WorksheetStore.WorksheetDetail generate(
      @RequestParam String mode,
      @RequestParam UUID subjectId,
      @RequestParam String grade,
      @RequestParam(required = false) List<UUID> unitIds,
      @RequestParam int count,
      @RequestParam String level,
      @RequestParam List<String> types,
      @RequestParam(required = false) String instructions,
      @RequestParam(required = false) String title,
      @RequestPart(name = "file", required = false) MultipartFile file) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    if (!"CURRICULUM".equals(mode) && !"FILE".equals(mode)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "생성 방식(CURRICULUM|FILE)을 선택하세요.");
    }
    if (!WorksheetStore.GRADES.contains(grade)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "학년을 선택하세요.");
    }
    if (count < 1 || count > 30) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "문항 수는 1~30개입니다.");
    }
    if (!Set.of("EASY", "MEDIUM", "HARD", "MIXED").contains(level)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "난이도를 선택하세요.");
    }
    Set<String> typeSet = new LinkedHashSet<>(types == null ? List.of() : types);
    if (typeSet.isEmpty() || !WorksheetStore.TYPES.containsAll(typeSet)) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "문항 유형을 하나 이상 선택하세요.");
    }
    if (instructions != null && instructions.length() > 500) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "추가 요청은 500자 이내로 쓰세요.");
    }
    if (title != null && title.length() > 100) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "제목은 100자 이내로 쓰세요.");
    }
    List<UUID> units = unitIds == null ? List.of() : List.copyOf(new LinkedHashSet<>(unitIds));
    boolean fromFile = "FILE".equals(mode);
    if (!fromFile && units.isEmpty()) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "단원을 하나 이상 선택하세요.");
    }
    List<LlmGateway.Attachment> attachments = new ArrayList<>();
    String fileType = null;
    byte[] fileData = null;
    if (fromFile) {
      if (file == null || file.isEmpty()) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "분석할 파일을 첨부하세요.");
      }
      fileType = WorksheetStore.contentType(file, WorksheetStore.SOURCE_TYPES, "학습 자료");
      fileData = bytes(file);
      attachments.add(
          new LlmGateway.Attachment(
              WorksheetStore.safeName(file.getOriginalFilename()), fileType, fileData));
    }

    // 1) 과목·단원 확인 (짧은 읽기 트랜잭션)
    record Scope(String subject, List<WorksheetAi.Unit> units) {}
    Scope scope =
        tx.execute(
            status -> {
              String subject =
                  jdbc()
                      .sql("select name from subject where id = ?")
                      .param(subjectId)
                      .query(String.class)
                      .optional()
                      .orElseThrow(
                          () -> new BusinessException(ErrorCode.NOT_FOUND, "과목을 찾을 수 없습니다."));
              List<WorksheetAi.Unit> found = new ArrayList<>();
              for (UUID id : units) {
                found.add(
                    jdbc()
                        .sql(
                            "select title, description from curriculum_unit where id = ? and subject_id = ?")
                        .params(id, subjectId)
                        .query((rs, i) -> new WorksheetAi.Unit(rs.getString(1), rs.getString(2)))
                        .optional()
                        .orElseThrow(
                            () ->
                                new BusinessException(ErrorCode.NOT_FOUND, "선택한 단원을 찾을 수 없습니다.")));
              }
              return new Scope(subject, found);
            });

    // 2) AI 호출 (트랜잭션 밖)
    WorksheetAi.Generated generated =
        ai.generate(
            user.tenantId(),
            new WorksheetAi.Spec(
                scope.subject(),
                grade,
                scope.units(),
                count,
                level,
                typeSet,
                instructions,
                fromFile),
            attachments);

    // 3) 저장
    String finalTitle =
        title != null && !title.isBlank()
            ? title.strip()
            : !generated.title().isBlank()
                ? generated.title()
                : grade + " " + scope.subject() + " 학습지";
    String sourceType = fileType;
    byte[] sourceData = fileData;
    String sourceName = file == null ? null : file.getOriginalFilename();
    UUID id =
        tx.execute(
            status -> {
              UUID fileId =
                  sourceData == null
                      ? null
                      : store.saveFile(
                          user.tenantId(),
                          "WORKSHEET_SOURCE",
                          null,
                          sourceName,
                          sourceType,
                          sourceData,
                          user.userId());
              UUID worksheetId =
                  jdbc()
                      .sql(
                          """
                          insert into worksheet (tenant_id, title, subject_id, grade, level, source, source_file_id, unit_ids,
                                                 instructions, provider, model, created_by)
                          values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id
                          """)
                      .params(
                          user.tenantId(),
                          finalTitle,
                          subjectId,
                          grade,
                          level,
                          mode,
                          fileId,
                          units.toArray(UUID[]::new),
                          instructions == null || instructions.isBlank()
                              ? null
                              : instructions.strip(),
                          generated.provider(),
                          generated.model(),
                          user.memberId())
                      .query(UUID.class)
                      .single();
              if (fileId != null) {
                jdbc()
                    .sql("update learning_file set owner_id = ? where id = ?")
                    .params(worksheetId, fileId)
                    .update();
              }
              store.insertQuestions(user.tenantId(), worksheetId, generated.questions());
              return worksheetId;
            });
    return tx.execute(status -> store.detail(id));
  }

  // ---------------------------------------------------------------------
  // 조회·편집
  // ---------------------------------------------------------------------
  @GetMapping
  @Transactional(readOnly = true)
  List<WorksheetRow> list() {
    guard.read(Permission.LEARNING_READ);
    return jdbc()
        .sql(
            """
            select w.id, w.title, s.name as subject_name, w.grade, w.level, w.source, w.created_at, m.display_name,
                   (select count(*) from worksheet_question q where q.worksheet_id = w.id) as question_count,
                   (select coalesce(sum(points), 0) from worksheet_question q where q.worksheet_id = w.id) as total_points,
                   count(a.id) as sent, count(a.id) filter (where a.status in ('SUBMITTED', 'GRADED')) as submitted,
                   count(a.id) filter (where a.status = 'GRADED') as graded
              from worksheet w join subject s on s.id = w.subject_id
              left join tenant_member m on m.id = w.created_by
              left join worksheet_assignment a on a.worksheet_id = w.id
             group by w.id, s.name, m.display_name
             order by w.created_at desc
            """)
        .query(
            (rs, i) ->
                new WorksheetRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("title"),
                    rs.getString("subject_name"),
                    rs.getString("grade"),
                    rs.getString("level"),
                    rs.getString("source"),
                    rs.getInt("question_count"),
                    rs.getInt("total_points"),
                    WorksheetStore.instant(rs.getTimestamp("created_at")),
                    rs.getString("display_name") == null ? "-" : rs.getString("display_name"),
                    rs.getInt("sent"),
                    rs.getInt("submitted"),
                    rs.getInt("graded")))
        .list();
  }

  @GetMapping("/{id}")
  @Transactional(readOnly = true)
  WorksheetStore.WorksheetDetail get(@PathVariable UUID id) {
    guard.read(Permission.LEARNING_READ);
    return store.detail(id);
  }

  @PutMapping("/{id}")
  @Transactional
  WorksheetStore.WorksheetDetail update(
      @PathVariable UUID id, @Valid @RequestBody UpdateWorksheet r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    store.detail(id);
    if (sentCount(id) > 0) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "이미 보낸 학습지는 문항을 바꿀 수 없습니다. 복사해서 고치세요.");
    }
    List<WorksheetStore.QuestionInput> questions = new ArrayList<>();
    for (int i = 0; i < r.questions().size(); i++) {
      QuestionEdit q = r.questions().get(i);
      questions.add(
          WorksheetStore.validate(
              new WorksheetStore.QuestionInput(
                  q.type(),
                  q.stem(),
                  q.choices(),
                  q.answer(),
                  q.explanation(),
                  q.level(),
                  q.points() == null ? 1 : q.points()),
              i));
    }
    jdbc()
        .sql("update worksheet set title = ?, updated_at = now() where id = ?")
        .params(r.title().strip(), id)
        .update();
    jdbc().sql("delete from worksheet_question where worksheet_id = ?").param(id).update();
    store.insertQuestions(user.tenantId(), id, questions);
    return store.detail(id);
  }

  @PostMapping("/{id}/copy")
  @ResponseStatus(HttpStatus.CREATED)
  @Transactional
  WorksheetStore.WorksheetDetail copy(@PathVariable UUID id) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    requireAiEnabled(user);
    WorksheetStore.WorksheetDetail src = store.detail(id);
    String title = src.title().length() > 95 ? src.title().substring(0, 95) : src.title();
    UUID copyId =
        jdbc()
            .sql(
                """
                insert into worksheet (tenant_id, title, subject_id, grade, level, source, source_file_id, unit_ids,
                                       instructions, provider, model, created_by)
                select tenant_id, ?, subject_id, grade, level, source, source_file_id, unit_ids, instructions, provider, model, ?
                  from worksheet where id = ? returning id
                """)
            .params(title + " (복사)", user.memberId(), id)
            .query(UUID.class)
            .single();
    store.insertQuestions(
        user.tenantId(),
        copyId,
        src.questions().stream()
            .map(
                q ->
                    new WorksheetStore.QuestionInput(
                        q.type(),
                        q.stem(),
                        q.choices(),
                        q.answer(),
                        q.explanation(),
                        q.level(),
                        q.points()))
            .toList());
    return store.detail(copyId);
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void delete(@PathVariable UUID id) {
    guard.write(Permission.LEARNING_WRITE, FEATURE);
    store.detail(id);
    boolean submitted =
        jdbc()
            .sql(
                "select exists (select 1 from worksheet_assignment where worksheet_id = ? and status <> 'SENT')")
            .param(id)
            .query(Boolean.class)
            .single();
    if (submitted) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "제출된 답안이 있는 학습지는 지울 수 없습니다.");
    }
    UUID fileId =
        jdbc()
            .sql("select source_file_id from worksheet where id = ?")
            .param(id)
            .query(UUID.class)
            .optional()
            .orElse(null);
    jdbc().sql("delete from worksheet_assignment where worksheet_id = ?").param(id).update();
    jdbc().sql("delete from worksheet where id = ?").param(id).update();
    // 복사본이 같은 원본 파일을 쓰고 있으면 남긴다
    if (fileId != null) {
      jdbc()
          .sql(
              "delete from learning_file where id = ? and not exists (select 1 from worksheet where source_file_id = ?)")
          .params(fileId, fileId)
          .update();
    }
  }

  // ---------------------------------------------------------------------
  // 보내기
  // ---------------------------------------------------------------------
  @PostMapping("/{id}/send")
  @Transactional
  SendResult send(@PathVariable UUID id, @Valid @RequestBody Send r) {
    CurrentUser user = guard.write(Permission.LEARNING_WRITE, FEATURE);
    requireAiEnabled(user);
    WorksheetStore.WorksheetDetail w = store.detail(id);
    if (w.questions().isEmpty()) {
      throw new BusinessException(ErrorCode.INVALID_STATE, "문항이 없는 학습지는 보낼 수 없습니다.");
    }
    int maxScore = w.questions().stream().mapToInt(WorksheetStore.QuestionView::points).sum();
    List<UUID> students = List.copyOf(new LinkedHashSet<>(r.studentIds()));
    long found =
        jdbc()
            .sql("select count(*) from student where id = any(?)")
            .param(students.toArray(UUID[]::new))
            .query(Long.class)
            .single();
    if (found != students.size()) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "선택한 학생 중 찾을 수 없는 학생이 있습니다.");
    }
    int sent = 0;
    for (UUID studentId : students) {
      sent +=
          jdbc()
              .sql(
                  """
                  insert into worksheet_assignment (tenant_id, worksheet_id, student_id, answer_mode, sent_by, due_on, max_score)
                  values (?, ?, ?, ?, ?, ?, ?)
                  on conflict (worksheet_id, student_id) do nothing
                  """)
              .params(
                  user.tenantId(),
                  id,
                  studentId,
                  r.answerMode(),
                  user.memberId(),
                  r.dueOn(),
                  maxScore)
              .update();
    }
    return new SendResult(sent, students.size() - sent);
  }

  @GetMapping("/{id}/assignments")
  @Transactional(readOnly = true)
  List<WorksheetStore.AssignmentRow> assignments(@PathVariable UUID id) {
    guard.read(Permission.LEARNING_READ);
    store.detail(id);
    return jdbc()
        .sql(WorksheetStore.ASSIGNMENT_SELECT + " where a.worksheet_id = ? order by s.name")
        .param(id)
        .query((rs, i) -> WorksheetStore.assignmentRow(rs))
        .list();
  }

  private int sentCount(UUID id) {
    return jdbc()
        .sql("select count(*) from worksheet_assignment where worksheet_id = ?")
        .param(id)
        .query(Integer.class)
        .single();
  }

  static byte[] bytes(MultipartFile file) {
    try {
      return file.getBytes();
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
  }
}

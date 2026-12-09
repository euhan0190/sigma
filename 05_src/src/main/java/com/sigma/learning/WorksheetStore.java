package com.sigma.learning;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** AI 학습지의 조회·저장 공통 부분 (학원 API와 포털 API가 함께 쓴다). 호출하는 쪽의 트랜잭션 안에서 실행해야 RLS가 적용된다. */
@Component
class WorksheetStore {

  static final JsonMapper JSON = JsonMapper.shared();
  static final Set<String> TYPES = Set.of("MULTIPLE_CHOICE", "SHORT_ANSWER", "ESSAY");
  static final Set<String> LEVELS = Set.of("EASY", "MEDIUM", "HARD");
  static final List<String> GRADES =
      List.of("초1", "초2", "초3", "초4", "초5", "초6", "중1", "중2", "중3", "고1", "고2", "고3");
  static final long MAX_FILE_BYTES = 10L * 1024 * 1024;

  /** 학습지 원본으로 받는 파일 (확장자 → Content-Type) */
  static final Map<String, String> SOURCE_TYPES =
      Map.of(
          "pdf", "application/pdf",
          "png", "image/png",
          "jpg", "image/jpeg",
          "jpeg", "image/jpeg",
          "webp", "image/webp",
          "txt", "text/plain");

  /** 학생 제출 사진 */
  static final Map<String, String> IMAGE_TYPES =
      Map.of(
          "png", "image/png",
          "jpg", "image/jpeg",
          "jpeg", "image/jpeg",
          "webp", "image/webp",
          "heic", "image/heic",
          "heif", "image/heif");

  record UnitRef(UUID id, String title) {}

  record QuestionView(
      UUID id,
      int no,
      String type,
      String stem,
      List<String> choices,
      String answer,
      String explanation,
      String level,
      int points) {}

  /** 저장할 문항 (AI 결과 또는 선생님 편집) */
  record QuestionInput(
      String type,
      String stem,
      List<String> choices,
      String answer,
      String explanation,
      String level,
      int points) {}

  record WorksheetDetail(
      UUID id,
      String title,
      UUID subjectId,
      String subjectName,
      String grade,
      String level,
      String source,
      String sourceFileName,
      List<UnitRef> units,
      String instructions,
      String provider,
      String model,
      Instant createdAt,
      String createdBy,
      int sentCount,
      List<QuestionView> questions) {}

  record FileRef(UUID id, String fileName, String contentType, long size) {}

  record StoredFile(UUID id, String fileName, String contentType, byte[] data) {}

  record Response(String answerText, Boolean isCorrect, Double score) {}

  record AssignmentRow(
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
      boolean autoGraded) {}

  private final JdbcClient jdbc;

  WorksheetStore(DataSource dataSource) {
    this.jdbc = JdbcClient.create(dataSource);
  }

  JdbcClient jdbc() {
    return jdbc;
  }

  // ---------------------------------------------------------------------
  // 학습지
  // ---------------------------------------------------------------------
  WorksheetDetail detail(UUID id) {
    return jdbc.sql(
            """
            select w.*, s.name as subject_name, f.file_name as source_file_name, m.display_name as creator,
                   (select count(*) from worksheet_assignment a where a.worksheet_id = w.id) as sent_count
              from worksheet w join subject s on s.id = w.subject_id
              left join learning_file f on f.id = w.source_file_id
              left join tenant_member m on m.id = w.created_by
             where w.id = ?
            """)
        .param(id)
        .query(
            (rs, i) -> {
              UUID[] unitIds = uuidArray(rs, "unit_ids");
              return new WorksheetDetail(
                  rs.getObject("id", UUID.class),
                  rs.getString("title"),
                  rs.getObject("subject_id", UUID.class),
                  rs.getString("subject_name"),
                  rs.getString("grade"),
                  rs.getString("level"),
                  rs.getString("source"),
                  rs.getString("source_file_name"),
                  units(unitIds),
                  rs.getString("instructions"),
                  rs.getString("provider"),
                  rs.getString("model"),
                  instant(rs.getTimestamp("created_at")),
                  rs.getString("creator") == null ? "-" : rs.getString("creator"),
                  rs.getInt("sent_count"),
                  List.of());
            })
        .optional()
        .map(
            d ->
                new WorksheetDetail(
                    d.id(),
                    d.title(),
                    d.subjectId(),
                    d.subjectName(),
                    d.grade(),
                    d.level(),
                    d.source(),
                    d.sourceFileName(),
                    d.units(),
                    d.instructions(),
                    d.provider(),
                    d.model(),
                    d.createdAt(),
                    d.createdBy(),
                    d.sentCount(),
                    questions(id)))
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "학습지를 찾을 수 없습니다."));
  }

  private List<UnitRef> units(UUID[] ids) {
    if (ids == null || ids.length == 0) {
      return List.of();
    }
    Map<UUID, String> titles = new LinkedHashMap<>();
    jdbc.sql("select id, title from curriculum_unit where id = any(?)")
        .param(ids)
        .query((rs, i) -> titles.put(rs.getObject(1, UUID.class), rs.getString(2)))
        .list();
    return Arrays.stream(ids)
        .filter(titles::containsKey)
        .map(id -> new UnitRef(id, titles.get(id)))
        .toList();
  }

  List<QuestionView> questions(UUID worksheetId) {
    return jdbc.sql(
            """
            select id, no, type, stem, choices::text, answer, explanation, level, points
              from worksheet_question where worksheet_id = ? order by no
            """)
        .param(worksheetId)
        .query(
            (rs, i) ->
                new QuestionView(
                    rs.getObject(1, UUID.class),
                    rs.getInt(2),
                    rs.getString(3),
                    rs.getString(4),
                    choices(rs.getString(5)),
                    rs.getString(6),
                    rs.getString(7),
                    rs.getString(8),
                    rs.getInt(9)))
        .list();
  }

  void insertQuestions(UUID tenantId, UUID worksheetId, List<QuestionInput> questions) {
    int no = 1;
    for (QuestionInput q : questions) {
      jdbc.sql(
              """
              insert into worksheet_question (tenant_id, worksheet_id, no, type, stem, choices, answer, explanation, level, points)
              values (?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?)
              """)
          .params(
              tenantId,
              worksheetId,
              no++,
              q.type(),
              q.stem(),
              q.choices() == null ? null : JSON.writeValueAsString(q.choices()),
              q.answer() == null ? "" : q.answer(),
              q.explanation(),
              q.level(),
              q.points())
          .update();
    }
  }

  /** 편집·AI 결과 문항을 검사하고 다듬는다. 잘못된 문항은 사유와 함께 400 */
  static QuestionInput validate(QuestionInput q, int index) {
    String label = (index + 1) + "번 문항: ";
    if (q.type() == null || !TYPES.contains(q.type())) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "유형을 선택하세요.");
    }
    if (q.stem() == null || q.stem().isBlank()) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "문제를 입력하세요.");
    }
    if (q.stem().length() > 4000) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "문제가 너무 깁니다(4000자).");
    }
    List<String> choices = null;
    String answer = q.answer() == null ? "" : q.answer().strip();
    if ("MULTIPLE_CHOICE".equals(q.type())) {
      choices =
          q.choices() == null
              ? List.of()
              : q.choices().stream().map(c -> c == null ? "" : c.strip()).toList();
      if (choices.size() < 2 || choices.size() > 6 || choices.stream().anyMatch(String::isEmpty)) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "보기를 2~6개 입력하세요.");
      }
      Integer n = AutoGrader.choiceNumber(answer);
      if (n == null || n < 1 || n > choices.size()) {
        throw new BusinessException(
            ErrorCode.VALIDATION_FAILED, label + "정답 보기 번호(1~" + choices.size() + ")를 입력하세요.");
      }
      answer = String.valueOf(n);
    } else if ("SHORT_ANSWER".equals(q.type()) && answer.isEmpty()) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "정답을 입력하세요.");
    }
    String level = q.level() == null ? null : q.level().strip().toUpperCase(Locale.ROOT);
    if (level != null && !LEVELS.contains(level)) {
      level = null;
    }
    if (q.points() < 0 || q.points() > 100) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "배점은 0~100점입니다.");
    }
    return new QuestionInput(
        q.type(),
        q.stem().strip(),
        choices,
        answer,
        q.explanation() == null || q.explanation().isBlank() ? null : q.explanation().strip(),
        level,
        q.points());
  }

  // ---------------------------------------------------------------------
  // 배정(보낸 학습지)
  // ---------------------------------------------------------------------
  static final String ASSIGNMENT_SELECT =
      """
      select a.id, a.worksheet_id, w.title, a.student_id, s.name as student_name, s.grade, a.answer_mode, a.status,
             a.sent_at, a.due_on, a.submitted_at, a.graded_at, a.score, a.max_score, a.auto_graded, a.feedback
        from worksheet_assignment a
        join worksheet w on w.id = a.worksheet_id
        join student s on s.id = a.student_id
      """;

  static AssignmentRow assignmentRow(ResultSet rs) throws SQLException {
    return new AssignmentRow(
        rs.getObject("id", UUID.class),
        rs.getObject("worksheet_id", UUID.class),
        rs.getString("title"),
        rs.getObject("student_id", UUID.class),
        rs.getString("student_name"),
        rs.getString("grade"),
        rs.getString("answer_mode"),
        rs.getString("status"),
        instant(rs.getTimestamp("sent_at")),
        rs.getObject("due_on", LocalDate.class),
        instant(rs.getTimestamp("submitted_at")),
        instant(rs.getTimestamp("graded_at")),
        number(rs.getBigDecimal("score")),
        number(rs.getBigDecimal("max_score")),
        rs.getBoolean("auto_graded"));
  }

  Map<UUID, Response> responses(UUID assignmentId) {
    Map<UUID, Response> out = new LinkedHashMap<>();
    jdbc.sql(
            "select question_id, answer_text, is_correct, score from worksheet_answer where assignment_id = ?")
        .param(assignmentId)
        .query(
            (rs, i) ->
                out.put(
                    rs.getObject(1, UUID.class),
                    new Response(
                        rs.getString(2),
                        rs.getObject(3, Boolean.class),
                        number(rs.getBigDecimal(4)))))
        .list();
    return out;
  }

  List<FileRef> submissionFiles(UUID assignmentId) {
    return jdbc.sql(
            """
            select id, file_name, content_type, size_bytes from learning_file
             where owner_type = 'SUBMISSION' and owner_id = ? order by created_at
            """)
        .param(assignmentId)
        .query(
            (rs, i) ->
                new FileRef(
                    rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getLong(4)))
        .list();
  }

  // ---------------------------------------------------------------------
  // 파일
  // ---------------------------------------------------------------------
  /** 확장자 기준 Content-Type. 허용 목록 밖이면 400 */
  static String contentType(MultipartFile file, Map<String, String> allowed, String what) {
    String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename();
    int dot = name.lastIndexOf('.');
    String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    String type = allowed.get(ext);
    if (type == null) {
      throw new BusinessException(
          ErrorCode.VALIDATION_FAILED,
          what
              + "은(는) "
              + String.join(", ", allowed.keySet().stream().sorted().toList())
              + " 파일만 올릴 수 있습니다.");
    }
    if (file.getSize() > MAX_FILE_BYTES) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "파일은 10MB 이하만 올릴 수 있습니다.");
    }
    if (file.isEmpty()) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "빈 파일입니다.");
    }
    return type;
  }

  UUID saveFile(
      UUID tenantId,
      String ownerType,
      UUID ownerId,
      String fileName,
      String contentType,
      byte[] data,
      UUID userId) {
    return jdbc.sql(
            """
            insert into learning_file (tenant_id, owner_type, owner_id, file_name, content_type, size_bytes, data, created_by_user)
            values (?, ?, ?, ?, ?, ?, ?, ?) returning id
            """)
        .params(
            tenantId,
            ownerType,
            ownerId,
            safeName(fileName),
            contentType,
            (long) data.length,
            data,
            userId)
        .query(UUID.class)
        .single();
  }

  StoredFile file(UUID id) {
    return jdbc.sql("select id, file_name, content_type, data from learning_file where id = ?")
        .param(id)
        .query(
            (rs, i) ->
                new StoredFile(
                    rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBytes(4)))
        .optional()
        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "파일을 찾을 수 없습니다."));
  }

  static String safeName(String name) {
    if (name == null || name.isBlank()) {
      return "file";
    }
    String base = name.replace('\\', '/');
    base = base.substring(base.lastIndexOf('/') + 1).replaceAll("[\\r\\n\"]", "_");
    return base.length() > 120 ? base.substring(base.length() - 120) : base;
  }

  // ---------------------------------------------------------------------
  // 공통
  // ---------------------------------------------------------------------
  static List<String> choices(String json) {
    if (json == null || json.isBlank() || "null".equals(json)) {
      return null;
    }
    return JSON.readValue(json, new TypeReference<List<String>>() {});
  }

  static UUID[] uuidArray(ResultSet rs, String column) throws SQLException {
    java.sql.Array array = rs.getArray(column);
    if (array == null) {
      return new UUID[0];
    }
    Object[] values = (Object[]) array.getArray();
    List<UUID> out = new ArrayList<>();
    for (Object v : values) {
      out.add(v instanceof UUID u ? u : UUID.fromString(v.toString()));
    }
    return out.toArray(UUID[]::new);
  }

  static Instant instant(Timestamp ts) {
    return ts == null ? null : ts.toInstant();
  }

  static Double number(BigDecimal value) {
    return value == null ? null : value.doubleValue();
  }

  static int gradeOrder(String grade) {
    int i = GRADES.indexOf(grade);
    return i < 0 ? GRADES.size() : i;
  }
}

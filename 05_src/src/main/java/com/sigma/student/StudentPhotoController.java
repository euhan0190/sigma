package com.sigma.student;

import com.sigma.shared.error.BusinessException;
import com.sigma.shared.error.ErrorCode;
import com.sigma.shared.security.AccessGuard;
import com.sigma.shared.security.CurrentUser;
import com.sigma.shared.security.Permission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.UUID;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import javax.sql.DataSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 학생 사진. 화면에서 2:3(가로:세로)으로 잘라 가로 최대 500px JPEG로 줄인 뒤 data URL로 올린다.
 *
 * <p>서버도 다시 확인한다: JPEG·PNG만 받고, 가로가 500px보다 크면 줄이고, 2:3이 아니면 가운데를 2:3으로 잘라 JPEG로 저장한다. 화면은 인증 헤더가
 * 필요해 &lt;img src&gt;로 바로 못 부르므로 조회도 data URL(JSON)로 준다.
 */
@RestController
@RequestMapping("/api/v1/academy/students/{id}/photo")
class StudentPhotoController {

  static final int MAX_WIDTH = 500;
  private static final int MAX_UPLOAD_BYTES = 5 * 1024 * 1024;

  record Photo(String dataUrl) {}

  record Upload(@NotBlank(message = "사진을 선택하세요") String dataUrl) {}

  private final JdbcClient jdbc;
  private final AccessGuard guard;

  StudentPhotoController(DataSource dataSource, AccessGuard guard) {
    this.jdbc = JdbcClient.create(dataSource);
    this.guard = guard;
  }

  @GetMapping
  @Transactional(readOnly = true)
  Photo get(@PathVariable UUID id) {
    guard.read(Permission.STUDENT_READ);
    return jdbc.sql("select content_type, content from student_photo where student_id = ?")
        .param(id)
        .query(
            (rs, i) ->
                new Photo(
                    "data:"
                        + rs.getString(1)
                        + ";base64,"
                        + Base64.getEncoder().encodeToString(rs.getBytes(2))))
        .optional()
        .orElse(new Photo(null));
  }

  @PutMapping
  @Transactional
  Photo save(@PathVariable UUID id, @Valid @RequestBody Upload r) {
    CurrentUser user = guard.write(Permission.STUDENT_WRITE);
    boolean exists =
        jdbc.sql("select exists (select 1 from student where id = ?)")
            .param(id)
            .query(Boolean.class)
            .single();
    if (!exists) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "학생을 찾을 수 없습니다.");
    }
    BufferedImage image = normalize(decode(r.dataUrl()));
    byte[] jpeg = jpeg(image);
    jdbc.sql(
            """
            insert into student_photo (tenant_id, student_id, content_type, content, width, height, updated_by, updated_at)
            values (?, ?, 'image/jpeg', ?, ?, ?, ?, now())
            on conflict (student_id) do update set content = excluded.content, width = excluded.width, height = excluded.height,
                   updated_by = excluded.updated_by, updated_at = now()
            """)
        .params(user.tenantId(), id, jpeg, image.getWidth(), image.getHeight(), user.userId())
        .update();
    return new Photo("data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg));
  }

  @DeleteMapping
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  void delete(@PathVariable UUID id) {
    guard.write(Permission.STUDENT_WRITE);
    jdbc.sql("delete from student_photo where student_id = ?").param(id).update();
  }

  private static BufferedImage decode(String dataUrl) {
    String s = dataUrl.strip();
    if (!s.startsWith("data:image/jpeg;base64,") && !s.startsWith("data:image/png;base64,")) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "JPG 또는 PNG 사진만 올릴 수 있습니다.");
    }
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(s.substring(s.indexOf(',') + 1));
    } catch (IllegalArgumentException e) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "사진 데이터를 읽을 수 없습니다.");
    }
    if (bytes.length > MAX_UPLOAD_BYTES) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "사진이 너무 큽니다.");
    }
    try {
      BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
      if (image == null || image.getWidth() < 1 || image.getHeight() < 1) {
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "사진을 읽을 수 없습니다.");
      }
      return image;
    } catch (IOException e) {
      throw new BusinessException(ErrorCode.VALIDATION_FAILED, "사진을 읽을 수 없습니다.");
    }
  }

  /** 가운데 기준 2:3으로 자르고 가로 최대 500px로 줄인다 (화면에서 이미 맞춰 오면 그대로) */
  static BufferedImage normalize(BufferedImage src) {
    int w = src.getWidth();
    int h = src.getHeight();
    int cw = w;
    int ch = w * 3 / 2;
    if (ch > h) {
      ch = h;
      cw = h * 2 / 3;
    }
    // 1px 정도 차이는 그대로 둔다 (화면 반올림)
    if (Math.abs(cw - w) <= 1 && Math.abs(ch - h) <= 1) {
      cw = w;
      ch = h;
    }
    int tw = Math.min(cw, MAX_WIDTH);
    // 줄일 때는 세로를 가로 × 1.5로 맞춰 2:3을 정확히 지킨다
    int th = cw == tw ? ch : Math.round(tw * 1.5f);
    BufferedImage out = new BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = out.createGraphics();
    try {
      g.setRenderingHint(
          RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
      g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
      g.setColor(java.awt.Color.WHITE);
      g.fillRect(0, 0, tw, th);
      int x = (w - cw) / 2;
      int y = (h - ch) / 2;
      g.drawImage(src, 0, 0, tw, th, x, y, x + cw, y + ch, null);
    } finally {
      g.dispose();
    }
    return out;
  }

  private static byte[] jpeg(BufferedImage image) {
    ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
      writer.setOutput(ios);
      ImageWriteParam param = writer.getDefaultWriteParam();
      param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
      param.setCompressionQuality(0.85f);
      writer.write(null, new IIOImage(image, null, null), param);
    } catch (IOException e) {
      throw new IllegalStateException("사진을 저장하지 못했습니다", e);
    } finally {
      writer.dispose();
    }
    return out.toByteArray();
  }
}

package com.sigma.auth;

import com.sigma.shared.db.PlatformDb;
import java.util.List;
import java.util.Locale;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 로그인 화면용 간편 로그인 노출 여부 (로그인 전 호출). 운영 콘솔에서 간편 로그인을 끄면 버튼을 숨긴다.
 *
 * <p>제공자별로 '로그인 화면에 표시'가 켜져 있고 Client ID·Secret이 모두 등록된 것만 돌려준다. 키·비밀 값은 주지 않는다.
 */
@RestController
@RequestMapping("/api/v1/public")
class SocialLoginPublicController {

  /**
   * @param enabled 버튼을 하나라도 보일지
   * @param providers 보일 제공자 (kakao, naver, google 순)
   */
  record SocialLoginAvailability(boolean enabled, List<String> providers) {}

  private final PlatformDb db;

  SocialLoginPublicController(PlatformDb db) {
    this.db = db;
  }

  @GetMapping("/social-login")
  SocialLoginAvailability availability() {
    boolean master =
        db.jdbc()
            .sql("select social_login_enabled from platform_setting where id = 1")
            .query(Boolean.class)
            .optional()
            .orElse(true);
    if (!master) {
      return new SocialLoginAvailability(false, List.of());
    }
    List<String> providers =
        db
            .jdbc()
            .sql(
                """
                select provider from social_login_setting
                 where enabled and coalesce(client_id, '') <> '' and client_secret_enc is not null
                 order by case provider when 'KAKAO' then 1 when 'NAVER' then 2 else 3 end
                """)
            .query(String.class)
            .list()
            .stream()
            .map(p -> p.toLowerCase(Locale.ROOT))
            .toList();
    return new SocialLoginAvailability(!providers.isEmpty(), providers);
  }
}

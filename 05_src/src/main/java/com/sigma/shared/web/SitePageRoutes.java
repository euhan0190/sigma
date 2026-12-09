package com.sigma.shared.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 화면 주소 정리. 기본 주소(/)는 메인 홈페이지(static/index.html), 학원관리 앱은 /app/ (static/app/index.html), 사용자 문서는
 * /docs/.
 *
 * <p>정적 파일 처리기는 하위 폴더의 index.html 을 자동으로 열지 않으므로 /app/·/docs/ 를 직접 이어 준다.
 */
@Configuration(proxyBeanMethods = false)
class SitePageRoutes implements WebMvcConfigurer {

  @Override
  public void addViewControllers(ViewControllerRegistry registry) {
    registry.addRedirectViewController("/app", "/app/");
    registry.addViewController("/app/").setViewName("forward:/app/index.html");
    registry.addRedirectViewController("/docs", "/docs/sigma_doc.html");
    registry.addRedirectViewController("/docs/", "/docs/sigma_doc.html");
  }
}

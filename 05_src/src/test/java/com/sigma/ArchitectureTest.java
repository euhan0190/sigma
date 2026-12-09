package com.sigma;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.sigma.shared.db.PlatformDb;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

/** 모듈 경계와 DB 롤 사용 규칙 (T-001, T-005). */
class ArchitectureTest {

  private static final JavaClasses MAIN_CLASSES =
      new ClassFileImporter()
          .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
          .importPackages("com.sigma");

  @Test
  @DisplayName("Spring Modulith 모듈 의존성 규칙을 지킨다")
  void modulesAreValid() {
    ApplicationModules.of(SigmaApplication.class).verify();
  }

  @Test
  @DisplayName("RLS를 우회하는 PlatformDb는 허용된 모듈에서만 쓴다")
  void platformDbIsUsedOnlyByAllowedModules() {
    noClasses()
        .that()
        .resideOutsideOfPackages(
            "com.sigma.shared..",
            "com.sigma.platform..",
            "com.sigma.auth..",
            "com.sigma.mail..",
            "com.sigma.ai..",
            "com.sigma.site..",
            "com.sigma.subscription..",
            "com.sigma.messaging.platform..",
            "com.sigma.messaging.dispatch..")
        .should()
        .dependOnClassesThat()
        .areAssignableTo(PlatformDb.class)
        .because("학원·포털 API에서 RLS를 우회하면 테넌트 격리가 무너진다 (CL-011)")
        .check(MAIN_CLASSES);
  }
}

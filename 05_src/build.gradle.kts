import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    java
    war
    id("org.springframework.boot") version "4.1.1"
    id("com.diffplug.spotless") version "8.10.4"
}

group = "com.sigma"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(platform(SpringBootPlugin.BOM_COORDINATES))
    implementation(platform("org.springframework.modulith:spring-modulith-bom:2.1.1"))

    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-mail")
    // AI 문제 생성: Claude는 공식 SDK, DeepSeek(텍스트 전용)에 보낼 PDF 글자 추출은 PDFBox
    implementation("com.anthropic:anthropic-java:2.34.0")
    implementation("org.apache.pdfbox:pdfbox:3.0.5")
    // 외부 톰캣(WAR) 배포 시 톰캣은 서버가 제공한다. bootWar(실행형)에는 그대로 포함된다
    providedRuntime(platform(SpringBootPlugin.BOM_COORDINATES))
    providedRuntime("org.springframework.boot:spring-boot-starter-tomcat")
    implementation("org.springframework.modulith:spring-modulith-starter-core")
    implementation("org.postgresql:postgresql")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.springframework.modulith:spring-modulith-starter-test")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("com.tngtech.archunit:archunit-junit5:1.5.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 화면(05_src/frontend)은 `npm run build`로 dist를 만든 뒤 함께 패키징한다 (톰캣 한 곳에서 화면+API 제공)
tasks.processResources {
    from("frontend/dist") {
        into("static")
    }
    // 사용자 문서(07_docs)를 /docs/ 로 함께 배포한다
    from("../07_docs") {
        into("static/docs")
    }
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
}

spotless {
    java {
        target("src/**/*.java")
        googleJavaFormat()
        removeUnusedImports()
    }
}

import java.util.Properties

plugins {
    id("com.android.application")
}

// 서명 키: keystore/keystore.properties (분실하면 이미 설치한 앱을 업데이트할 수 없다 — 백업 필수)
val signing = Properties().apply {
    val f = rootProject.file("keystore/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

val appVersionCode = 5
val appVersionName = "1.0.4"

android {
    namespace = "com.sigma.sms"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sigma.sms"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
    }

    signingConfigs {
        create("release") {
            if (signing.isNotEmpty()) {
                storeFile = rootProject.file("app/" + signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

// 서버에 앱 올리기: ./gradlew publishToServer → 05_src/src/main/resources/sms-app/ (학원 설정 > 휴대폰 문자의 [앱 내려받기])
tasks.register("publishToServer") {
    dependsOn("assembleRelease")
    doLast {
        val out = rootProject.file("../src/main/resources/sms-app")
        out.mkdirs()
        layout.buildDirectory.file("outputs/apk/release/app-release.apk").get().asFile
            .copyTo(File(out, "sigma-sms.apk"), overwrite = true)
        File(out, "version.properties").writeText(
            "versionCode=$appVersionCode\nversionName=$appVersionName\n")
        println("published to $out")
    }
}

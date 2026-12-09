// Sigma 문자·출결 앱 (학원 휴대폰·태블릿용 안드로이드 앱). 백엔드(05_src)와 별도 빌드다.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "sigma-sms"
include(":app")

# Sigma 문자·출결 앱 (안드로이드)

학원 휴대폰·태블릿에 설치하는 앱. 두 가지 일을 한다.

- **문자 발송**: 학원 설정 > 휴대폰 문자에서 발송 방식을 '학원 휴대폰 앱'으로 정하면, 문자(SMS·LMS)를 이 휴대폰이 받아 직접 보낸다(휴대폰 요금제, 메시지 포인트 차감 없음). 상단 알림을 띄운 채 계속 실행되는 서비스(`SmsGatewayService`)가 15초마다(보낼 문자가 있으면 바로) 서버와 동기화한다.
- **출결 등록**: 학원 서버의 출결 등록 화면(`/app/#/checkin`)을 전체 화면·화면 꺼짐 방지로 띄운다(`CheckinActivity`).

서버 쪽: `com.sigma.messaging.dispatch.SmsDeviceQueue`·`SmsDeviceController`(`/api/v1/sms-device/**`, 기기 토큰 `X-Device-Token`), 학원 설정 API `SmsDeviceSettingsController`, 마이그레이션 `V27__sms_device.sql`.

## 연결 흐름

1. 학원 설정 > 휴대폰 문자 > [연결 키 발급] → 10분짜리 1회용 키 (서버에는 SHA-256만 저장)
2. 앱에서 서버 주소 + 연결 키 입력 → `POST /api/v1/sms-device/pair` → 기기 토큰 (앱 전용 저장소에 보관, 서버에는 해시만)
3. 앱이 `POST /api/v1/sms-device/sync`로 상태·지난 결과를 보내고 보낼 문자(최대 20건)를 받는다. 결과가 10분 안에 안 오면 다른 휴대폰이 다시 가져갈 수 있고, 24시간 동안 못 보낸 문자는 실패 처리된다.
4. 학원 설정에서 기기를 지우면 토큰이 무효(401 `DEVICE_REVOKED`) → 앱이 연결을 해제한다.

## 빌드·배포

```bash
cd 05_src/android-sms
JAVA_HOME=~/.jdks/jdk-21.0.11+10 ./gradlew publishToServer
```

- `publishToServer`는 서명된 release APK를 `05_src/src/main/resources/sms-app/sigma-sms.apk`와 `version.properties`로 복사한다. 그다음 서버(WAR)를 다시 빌드·배포하면 학원 설정 화면의 [앱 내려받기]·QR(`/api/v1/public/sms-app/sigma-sms.apk`)에 반영된다.
- 앱을 고치면 `app/build.gradle.kts`의 `appVersionCode`를 올린다. 그래야 설치된 앱 위에 업데이트로 깔린다.
- `local.properties`의 `sdk.dir`은 이 PC의 Android SDK 경로다.

## 서명 키 (중요)

`keystore/sigma-sms.jks`와 `keystore/keystore.properties`(비밀번호)로 서명한다. **이 키를 잃어버리면 이미 설치된 앱을 업데이트할 수 없고** 모든 학원 휴대폰에서 앱을 지우고 다시 설치해야 한다. 안전한 곳에 백업하고, 저장소·공유 폴더에 올리지 않는다.

## 알아 둘 점

- 안드로이드 8.0(API 26) 이상. 아이폰은 앱이 문자를 자동으로 보낼 수 없어 지원하지 않는다.
- 구글 플레이는 문자 발송 권한을 기본 문자 앱에만 허용하므로 APK로 직접 설치한다(출처를 알 수 없는 앱 허용).
- 서버는 https://edu.ptec.kr. 평문 통신은 `res/xml/network_security_config.xml`에서 개발용(10.0.2.2, localhost)만 허용한다. 1.0.4부터 예전 IP(http://138.2.114.80)로 연결해 둔 기기는 자동으로 도메인 주소로 바뀐다.
- 긴 문자는 여러 개의 SMS로 나눠 보낸다(휴대폰이 LMS로 묶어 보여 주는지는 통신사·기종에 따라 다르다).
- 통신사 무제한 요금제도 하루 약 500건 제한이 있어 하루 한도(기본 400건)를 둔다.

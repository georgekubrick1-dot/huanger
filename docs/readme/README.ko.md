<!-- translated-from: README.md @ 3b2400dda276 -->

# Huanger（晃儿）

闲晃의 Android 에이전트이며 운영사는 爱连客智能科技（上海）有限公司입니다. 앱 이름은 闲晃, 패키지 이름은 `xianhuang.mobile`입니다(0.5.0 이전은 `ai.xianhuang.agent`, 코드 네임스페이스는 계속 `ai.xianhuang.agent`).

0.7.2.11 · versionCode 135

[English](../../README.md) · [简体中文](README.zh-CN.md)

## 개요

휴대폰 앱, 내장 브라우저, 파일 작업 공간을 사용합니다. 백그라운드 조작은 권한과 대상 앱에 따라 달라지며 수동 조작이 필요할 수 있습니다.

## 시작하기

[공식 릴리스 정보](https://xianhuang.fun/huanger)에서 승인된 APK를 받아 闲晃 계정으로 로그인합니다. 설치는 Android 10+, 안전한 보조 화면 조작은 외부에서 활성화한 로컬 TCP를 사용할 때 Android 11+, 내장 무선 페어링은 여전히 Android 12+가 필요하며 14+를 권장합니다. Linux는 arm64-v8a가 필요합니다. TCP는 암호화되지 않습니다. [설정 안내](../setup-guide.en.md#two-connection-paths)를 확인하세요. Xiaomi / Redmi에서는 페어링 전에 접근성을 켭니다.

## 내장 기능

앱 조작, 웹, 파일, 예약 작업을 지원합니다. 지식 목록은 [영문 문서](../../README.md)를 참고하세요.

## 모델 연결

공식 모델은 회사 게이트웨이를 이용합니다. 개인 모델은 별도로 설정하며 사용 권한과 한도는 계정에 따릅니다. 메모리와 승인한 개인 스킬은 서버에 동기화될 수 있습니다. 대화 기록은 휴대폰에 보관하지만 모델 요청에 필요한 내용은 전송됩니다.

## 빌드와 검증

JDK 17, Android SDK 36, Gradle Wrapper를 사용합니다. `./gradlew :app:assembleDebug`와 `./gradlew :core:test :app:testDebugUnitTest`를 실행합니다. 정식 서명은 로컬에서 제공하며 perf는 디버그 서명입니다. 실제 기기 검증은 별도로 수행합니다. Linux 런타임 아카이브는 저장소에 들어 있지 않습니다. 빌드할 때 `gradle.properties`의 `huangerRuntimeUrl`에서 내려받아 SHA-256을 확인합니다. 이 소스로 빌드한 앱은 공식 앱이 아닙니다. 백엔드 기본 주소는 자리표시자이므로 로그인, 공식 모델, 동기화, 멤버십을 쓰려면 직접 백엔드를 마련해 `-PhuangerApi=`로 지정해야 합니다. 타사 SDK 자격 증명, 그룹 QR 코드, 캠페인 스크린샷은 포함되어 있지 않습니다.

## 저장소 구조

`app/`은 Android, `core/`는 엔진, `tools/`는 PC·중계·실행 환경 도구입니다.

## 문서와 유지 관리

[사용 문서](../README.en.md), [개발 문서](../dev/README.en.md), [협업 절차](../../.github/CONTRIBUTING.md)를 참고하세요. 문의는 [지원 페이지](https://xianhuang.fun/support.html)에서 접수합니다.

## 라이선스

[LICENSE](../../LICENSE), [NOTICE](../../NOTICE), [타사 고지](../../licenses/THIRD_PARTY_NOTICES.md)를 확인하세요. 필요한 출처 고지는 앱 리소스에도 포함됩니다. 闲晃·Huanger 이름, 로고, 마스코트 등 브랜드 자산에는 Apache-2.0이 적용되지 않습니다. [TRADEMARKS](../../TRADEMARKS.md)를 확인하세요.

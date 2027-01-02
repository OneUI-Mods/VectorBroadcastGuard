# Vector Broadcast Guard

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/VectorBroadcastGuard/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/VectorBroadcastGuard/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases/latest)

[日本語](../README.md) | [English](../README.en.md) | **한국어** | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | [Português (Brasil)](README.pt-BR.md) | [Bahasa Indonesia](README.id.md) | [Türkçe](README.tr.md) | [Español](README.es.md)

Vector Broadcast Guard는 공식 Vector용 헤드리스(headless) libxposed 모듈입니다. 런처 아이콘이나 앱 UI가 없으며 백그라운드에서 연결이 끊긴 브로드캐스트 수신자 등록을 정리하고, ADB 증분 설치 이후에도 Vector 데몬이 모듈 APK를 참조할 수 있게 유지합니다. Vector 본체는 수정하지 않습니다.

## 주요 기능

- **수신자 등록 정리** — Vector 수신 측 연결이 끊기면 Android에 남아 있는 등록을 해제합니다. 앱 설치나 업데이트 시 연결이 끊긴 수신자로 전달되며 시스템 프로세스에 예외가 발생하는 것을 방지합니다.
- **APK 복제 및 검증** — 시스템 측 감시기가 앱 설치·업데이트를 감지해 Guard에 알립니다. ADB 증분 설치로 Vector 데몬에서 보이지 않게 된 모듈 APK를 루트 권한으로 데몬의 마운트 네임스페이스에 복제하고 원본 APK와 대조합니다.
- **복제본 유지 및 정리** — 소프트 리부트 후에도 데몬이 살아 있으면 복제본을 유지하며, 일반 전체 업데이트나 모듈 완전 제거 시 불필요해진 복제본을 삭제합니다.
- **핫 리로드 지원** — Vector Broadcast Guard 자체를 업데이트할 때도 Vector의 핫 리로드로 안전하게 후킹을 다시 적용할 수 있습니다.

업데이트 직후 핫 리로드 가능 여부는 각 모듈의 대응 상태에도 의존합니다.

## 지원 환경

- Android 17(API 37) 이상, `arm64-v8a` (`minSdk = 37`, `targetSdk = 37`)
- 공식 Vector (libxposed API 102)
- 적용 범위: 시스템 프레임워크(`system`)
- 증분 설치 후 APK 복제를 위해 루트 권한이 필요합니다.

## 설치 방법

1. [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 또는 [Releases](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases)에서 서명된 릴리스 APK를 설치합니다.
2. Vector 모듈 목록에서 **Vector Broadcast Guard**를 활성화하고 시스템 프레임워크(`system`)에 적용합니다.
3. 소프트 리부트를 실행해 시스템 프레임워크에 모듈을 로드합니다.
4. KernelSU 등 루트 관리자에서 **Vector Broadcast Guard**에 루트 권한을 허용합니다.

헤드리스 모듈이므로 설치 후에도 홈 화면이나 앱 서랍에 설정 앱 아이콘이 표시되지 않습니다.

## 지원 언어

Vector Broadcast Guard는 앱 UI가 없는 헤드리스 모듈이지만, README 문서는 **10개 언어**로 제공됩니다.

- 일본어, 영어, 한국어, 중국어 간체, 중국어 번체, 러시아어, 포르투갈어(브라질), 인도네시아어, 튀르키예어, 스페인어

페이지 상단의 언어 전환 바에서 원하는 언어의 문서를 읽을 수 있습니다.

## 호환성 및 부트루프 보호

**기능별 DexKit 분석** — 특정 기기 모델이나 단일 빌드에 제한을 두지 않고, 각 기능의 대상 메서드 구조를 검증한 뒤 통과한 기능만 활성화합니다. 일반 부팅 시에는 영구 캐시를 재사용하며 OS·펌웨어·모듈 업데이트 등으로 캐시가 무효화될 때만 다시 분석합니다.

**부트루프 보호** — `SystemServerCrashGuard`는 `system_server` 시작 상태를 영구 저장하고 부팅 50초 후 정상 부팅으로 기록합니다. 이 기록 전에 3회 연속 종료되고 각 재시작 간격이 600초 이내라면 다음 부팅부터 후킹 등록을 자동으로 건너뜁니다. 모듈 버전, OS `Build.FINGERPRINT`, 또는 리셋 카운터(`resetEpoch`)가 변경되면 억제가 자동으로 해제됩니다.

## 빌드

릴리스 빌드는 R8으로 DEX 코드와 리소스를 축소하고 네이티브 라이브러리를 `arm64-v8a`로 한정해 APK 크기와 시스템 프로세스 상주 DEX 메모리 사용량을 줄였습니다.

단위 테스트와 Lint를 실행한 뒤 미서명 릴리스 APK를 빌드합니다.

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
```

로컬 키로 서명된 APK를 생성하려면 동일한 검증·빌드 후 서명 및 검증까지 수행하는 아래 스크립트를 실행하세요.

```sh
tools/build-release.sh
```

## 개발 후원하기

이 프로젝트가 도움이 되었다면 [GitHub Sponsors](https://github.com/sponsors/ryuya0124)를 통해 개발을 후원해 주세요.

[![개발 후원하기](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)

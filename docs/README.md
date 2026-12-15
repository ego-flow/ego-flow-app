# EgoFlow 앱 문서

Android와 iOS 앱은 Meta 안경이나 휴대폰 카메라로 촬영한 영상을 같은 EgoFlow 서버로 보낸다. 두 프로젝트는 독립적으로 빌드한다. 전체 설치 절차는 [저장소 README](../README.md), 지원 범위와 기술 스택은 [프로젝트 범위](architecture/scope.md)를 참고한다.

## Android

- [프로젝트 설정과 테스트](../apps/android/README.md)
- [Meta 안경 등록과 APK 서명](android/meta-glasses.md)
- [모듈 구조와 새 카메라 추가 방법](android/architecture.md)
- [RTMP 송출과 서버 세션 처리](android/rtmp.md)

Android 구현(`apps/android`)은 일곱 개의 Gradle 모듈로 나뉜다.

- `:app` — Compose UI, `StreamViewModel`, foreground `StreamingService`, 설정, capture provider 발견
- `:core` — capture provider 인터페이스 + `Transport` 인터페이스 + `TransportFactory` + 공유 `VideoEncoder`(MediaCodec H.264/HEVC) + YUV 변환
- `:device-meta` — Meta 안경 capture provider. Meta Wearables DAT SDK에 의존하는 유일한 모듈
- `:device-phone` — 폰 후면 카메라 capture provider
- `:transport-rtmp` — RTMP/RTMPS publish + `EgoFlowBackendClient`(공유 backend client) + auth/repo prefs
- `:transport-whip` — dormant/experimental WHIP(WebRTC-HTTP Ingestion) 구현
- `:transport-http` — fragmented-MP4 chunk 업로드 ingest

Android 앱에서 RTMP/RTMPS와 HTTP를 선택할 수 있다. WHIP 모듈은 실험용으로 유지한다. [v0.0.1 전송 방식 결정 기록](decisions/0001-v0.0.1-android-transport-scope.md)에 배경이 정리되어 있다. Clone 서버용 기능은 [별도 프로젝트](../apps/android/README.md#sibling-fork)에서 관리한다.

## iOS

- [Xcode 설정과 카메라 모듈](../apps/ios/README.md)
- [시뮬레이터 테스트, 로컬 RTMP 수신 및 실기기 확인](ios/testing.md)

iOS 앱(`apps/ios`)은 실기기 검증을 기다리는 개발 버전이다. `EgoFlow/`에 SwiftUI 화면, 서버 API, 녹화와 송출 코드가 있다. `CaptureKit/`은 카메라 공통 인터페이스와 Meta 안경 및 iPhone 카메라 구현을 제공한다.

## 프로젝트 운영과 배포

- [프로젝트 운영 원칙](governance.md)과 [기여 방법](../.github/CONTRIBUTING.md)
- [Android SBOM 생성과 검증](sbom.md)
- [라이선스와 출처 검토 기록](licensing-and-provenance.md)

# EgoFlow for iPhone

[Meta CameraAccess](https://github.com/meta/meta-wearables-dat-ios/tree/09602d1a9983a9e9635b4d582f20ca784908200f/samples/CameraAccess)의 등록, 기기 세션, 카메라와 모의 기기 테스트 코드를 바탕으로 만든 개발용 앱이다. Android와 같은 EgoFlow 서버에 연결한다. 실기기 검증은 아직 진행 전이다.

## Xcode에서 실행

1. iOS 17.2 이상과 Xcode 26.4 이상을 준비한다. 개발 중 확인한 버전은 Xcode 27.2다.
2. 이 디렉터리에서 `open EgoFlow.xcodeproj`를 실행한다. Swift Package Manager가 Meta DAT 1.1.1, HaishinKit 2.2.5와 Logboard 2.6.0을 받는다.
3. 시뮬레이터에서는 `EgoFlow` 스킴을 선택하고 ⌘R로 실행하거나 ⌘U로 테스트한다. 실제 카메라와 Meta AI 등록은 iPhone에서 확인한다.
4. 실기기에서는 이 디렉터리에 아래와 같이 `Local.xcconfig`를 만든다. 예시 값은 Apple Developer 팀 ID와 본인 팀에서 사용할 수 있는 번들 ID로 바꾼다. 이 파일은 Git에서 제외된다.

```xcconfig
DEVELOPMENT_TEAM = YOUR_TEAM_ID
PRODUCT_BUNDLE_IDENTIFIER = org.example.egoflow
```

5. Xcode의 Signing & Capabilities에서 자동 서명과 프로비저닝을 확인한다. 샘플에서 가져온 Hotspot Configuration, Access WiFi Information, Keychain 권한을 지원하는 팀이 필요하다. 개발용 iPhone에서 개발자 모드를 켜고 Mac을 신뢰한 뒤 해당 기기를 선택해 실행한다.
6. Meta AI 앱에서도 Developer Mode를 켜고 안경을 페어링한다. 이 모드에서는 Meta 앱 자격 증명을 추가할 필요가 없다. 배포 채널을 쓰는 경우 Wearables Developer Center에 iOS 번들 ID와 팀 ID를 등록하고 해당 앱의 `META_APP_ID`와 `CLIENT_TOKEN`을 `Local.xcconfig`에 넣는다. 콜백은 `egoflow://`다.

[iOS 테스트 가이드](../../docs/ios/testing.md)에서 자동 테스트, 로컬 RTMP 수신 방법과 실기기 확인 순서를 볼 수 있다.

## 구현 범위

- Android 실물 검증 조건과 같은 무음 영상이다. 앱을 백그라운드로 보내면 현재 세션을 종료한다. iOS가 부여한 종료 시간 안에 업로드가 끝나지 않으면 서버 처리를 확인해야 한다.
- 서버 주소만 로컬에 저장한다. 로그인 정보는 세션 중 메모리에 두며 401 응답 시 한 번 다시 로그인한다.
- HTTP는 분할 MP4를 순서대로 전송하고 누적 바이트와 시퀀스를 검증한다. RTMP는 연결을 닫기 전에 서버에 종료 의사를 보낸다. 네트워크 오류 후 자동 재개와 오프라인 보관은 지원하지 않는다.
- 시뮬레이터 테스트는 실물 페어링, 네트워크 품질, 실제 서버의 권한 검사와 후처리, RTMPS 인증서를 검증하지 않는다.

## 카메라 모듈 구조

[Android PR #7](https://github.com/ego-flow/ego-flow-app/pull/7)의 기기별 모듈 구조를 iOS에 적용했다. [CaptureKit](CaptureKit/Package.swift)은 세 개의 Swift 모듈로 구성된다.

| 모듈 | 담당 |
| --- | --- |
| [CaptureCore](CaptureKit/Sources/CaptureCore/CaptureProvider.swift) | `CaptureProvider`, `CaptureSession`, 기기 상태·지원 기능·이벤트와 등록 목록 |
| [MetaCapture](CaptureKit/Sources/MetaCapture/Provider.swift) | Meta AI 등록과 URL 콜백, 안경 권한, DAT 세션, 원본·HEVC 프레임과 사진 |
| [PhoneCapture](CaptureKit/Sources/PhoneCapture/Provider.swift) | iPhone 카메라 권한, AVFoundation 세션, 프레임 캡처와 사진 |

앱은 기기별 `CaptureProvider`를 계속 유지하고, 녹화할 때마다 새 `CaptureSession`을 연다. 기기 이름, 서버로 보낼 `deviceType`, 등록 필요 여부, 화질과 사진·Direct HEVC 지원 여부는 `CaptureDescriptor`에서 읽는다. 녹화와 송출에는 공통 `CMSampleBuffer`를 사용한다. Direct HEVC는 해당 기능이 있는 기기로 라이브를 켰을 때만 선택할 수 있다.

### 새 카메라 추가

1. `CaptureKit/Sources/ExampleCapture/Provider.swift`에 인자 없는 공개 생성자를 가진 `public final class Provider: CaptureProvider`를 구현한다. 모듈 이름은 `Capture`로 끝나야 한다.
2. `CaptureKit/Package.swift`의 `providers`에 `.target(name: "ExampleCapture", dependencies: ["CaptureCore"])`를 넣고 필요한 SDK 의존성은 해당 타깃에만 추가한다. 새 SDK가 요구하는 권한과 URL 스킴은 앱에 별도로 설정한다.
3. 고유 ID와 서버 기기 유형을 지정한다. 프레임은 전달받은 `output`에 넣고 종료나 오류 시 스트림을 닫는다. `stop()`을 여러 번 호출해도 안전하게 구현한다.
4. 빌드 시 [Discover capture providers](CaptureKit/generate-providers.sh) 단계가 모듈 폴더를 찾아 `DerivedSources/LinkedProviders.swift`를 생성한다. `CaptureRegistry`가 ID 중복을 검사하고 표시 순서대로 정렬한다. 앱 화면, `Recorder`, HTTP·RTMP 코드는 수정할 필요가 없다.

[라이선스 및 출처](../../THIRD_PARTY_NOTICES.md) · [의존성 고지](Acknowledgements.md)

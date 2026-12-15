# EgoFlow Android — RTMP transport

이 문서는 `apps/android`의 RTMP transport 구현을 정리한다. RTMP는 HTTP와 함께 `v0.0.1`이 지원하는 두 경로 중 하나이며, 가장 성숙한 기준 구현이다. HTTP 및 dormant WHIP 구현은 같은 `Transport` seam과 `EgoFlowBackendClient` 제어면을 공유하므로 여기서 설명하는 backend 계약 대부분이 그대로 적용된다. 모듈 개요는 [Android 아키텍처](architecture.md) 참고.

## 1. 역할

Android 앱은 다음을 담당한다.

- capture provider(현재 Meta 안경과 폰 카메라)에서 영상 수신. Meta Wearables DAT SDK 연결은 `:device-meta`가 담당한다
- live video preview 표시
- photo capture
- EgoFlow backend 로그인 및 recording session 생성
- publish 직전에 publish-ticket를 받아 RTMP 또는 RTMPS로 publish
- 정상 종료 시 close-intent 전송, 실패/네트워크 유실 시 소켓만 닫음

즉 현재 `glasses -> app -> server` 실시간 경로의 Android 진입점이다.

## 2. 전체 흐름 (RTMP)

```mermaid
flowchart LR
    Glasses["Meta Glasses"] -->|DAT video stream| App["EgoFlow Android (:device-meta → :app)"]
    App -->|POST /api/v1/auth/app/login| Backend["EgoFlow backend"]
    App -->|POST /api/v1/streams/register| Backend
    App -->|POST /api/v1/streams/{id}/publish-ticket| Backend
    Backend -->|recording_session_id| App
    Backend -->|stream_path + publish_ticket| App
    App -->|RTMP publish| MediaMTX["MediaMTX (외부)"]
    App -->|POST /api/v1/recordings/{id}/close-intent| Backend
```

핵심:

- app은 register 응답으로 바로 publish하지 않고, publish 직전에 publish-ticket(TTL 60s)를 받아 RTMP URL을 조립한다.
- app이 다루는 단위는 일반 live session이 아니라 `recording_session_id`다.
- **owner-lease heartbeat와 자동 reconnect는 없다.** mid-stream 사망은 MediaMTX read/write timeout + hook이 감지한다. 실패 시 앱은 에러를 노출하고 device selection으로 돌아가며, 사용자가 명시적으로 재시도한다.

## 3. 모듈 구성

Android 앱은 일곱 개의 Gradle 모듈로 나뉜다 (`settings.gradle.kts`). RTMP에 직접 관여하는 것은 `:app`, `:core`, `:transport-rtmp`이고, 프레임은 `:device-meta`/`:device-phone` capture provider가 만든다.

| 모듈 | 책임 |
| --- | --- |
| `:app` | UI, `StreamViewModel`, foreground service, 런타임 권한, capture provider 발견과 활성화, 일반 app 설정, transport 선택 |
| `:core` | 벤더·transport 중립 공통 — capture API, `Transport` 인터페이스, `TransportFactory`, codec/state 타입, video encoder, YUV 변환 |
| `:device-meta` | Meta 안경 capture provider (DAT 초기화, registration, 세션·스트림 lifecycle, 업데이트 배너, HEIC 사진) |
| `:device-phone` | 폰 후면 카메라 capture provider |
| `:transport-rtmp` | RTMP/RTMPS 구현 + 공유 `EgoFlowBackendClient` + auth/repo prefs |

패키지 루트는 `io.egoflow.app`이다.

### 3.1 주요 파일

#### `:app` (`io.egoflow.app`)

| 파일 | 역할 |
| --- | --- |
| `MainActivity.kt` | 권한 요청, capture provider 활성화(`activate`), root UI 진입 |
| `stream/StreamViewModel.kt` | 스트리밍 상태 관리, transport 선택/생성(`buildTransport`), capture session 열기(`startCapture(providerId)`), 프레임을 `Transport`로 전달 |
| `stream/StreamingService.kt` | foreground service, wake lock 유지 |
| `stream/PresentationQueue.kt`, `stream/YuvToBitmapConverter.kt` | preview 버퍼링/렌더링 |
| `capture/*` | `CaptureProviderRegistry`(ServiceLoader로 provider 발견), provider별 UI 상태와 화질 설정 문구 |
| `wearables/*` | provider 목록 상태, setup/teardown/attention 처리, 시작 전 권한 확인 |
| `ui/*`, `ui/repo/*` | Compose UI (아래 §3.2) |
| `settings/SettingsManager.kt` | app-wide 일반 설정 (transportMode, RTMP toggle, codec, audio source, theme 등) |
| `diagnostics/MicDiagnostics.kt`, `ui/MicDiagnosticsScreen.kt` | 마이크 진단 |

#### `:core` (`io.egoflow.app.core`)

| 파일 | 역할 |
| --- | --- |
| `transport/api/Transport.kt` | transport seam 인터페이스 (startSession / sendFrame / stopSession / state / videoFramesSent) |
| `capture/api/CaptureFrame.kt` | transport가 받는 벤더 중립 프레임 (`Raw` I420 / `Encoded` bitstream) |
| `capture/api/CaptureProvider.kt`, `CaptureSession.kt` | capture seam 인터페이스와 descriptor·capabilities·상태 타입 ([Android 아키텍처 §3.2](architecture.md)) |
| `transport/api/TransportFactory.kt` | 구현체 인스턴스화 (`TransportDeps`) |
| `transport/api/TransportTypes.kt` | `TransportId`, `VideoCodec`, `TransportState`, `EncodedFrame`, `StopReason`, `TransportFailureReason`, `TransportStartException` |
| `encoder/VideoEncoder.kt` | MediaCodec 파이프라인 (transport들이 공유) |
| `encoder/YuvFrameConverter.kt` | YUV/NV12 변환 |

#### `:transport-rtmp` (`io.egoflow.app.transport.rtmp` / `io.egoflow.app.egoflow`)

| 파일 | 역할 |
| --- | --- |
| `transport/rtmp/RtmpTransport.kt` | `Transport` 구현 — `RtmpStreamer` + `EgoFlowBackendClient` wrapper. startSession(register+publish-ticket+start), stopSession(close-intent 후 close) |
| `transport/rtmp/RtmpTransportFactory.kt` | factory 등록 |
| `stream/rtmp/RtmpStreamer.kt` | RTMP/RTMPS 시작, 인코더 lifecycle, failure 분류, teardown |
| `stream/rtmp/RtmpPublisher.kt` | 실제 RTMP/RTMPS 소켓 프로토콜 송신 |
| `stream/rtmp/RtmpTransportFailures.kt` | retryable/non-retryable 오류 분류 |
| `stream/rtmp/RtmpVideoPacketizer.kt`, `RtmpVideoCodec.kt`, `RtmpAudioRecorder.kt`, `RtmpDiagnostics.kt` | 패키타이징/오디오/진단 |
| `egoflow/EgoFlowBackendClient.kt` | RTMP/HTTP와 dormant WHIP 구현이 공유하는 backend 제어면 (login/repositories/register/publish-ticket/close-intent/http-streams) |
| `egoflow/IngestType.kt` | `MEDIAMTX` / `HTTP` — register의 `ingestType` 필드 |
| `settings/AuthPrefs.kt`, `settings/RepoPrefs.kt` | EgoFlow 인증(Android Keystore AES-GCM + app-private SharedPreferences)/repository 선택 영속화 |

### 3.2 UI 레이어

`ui/`의 주요 화면: `StreamScreen`, `MainTabScreen`, `LoginScreen`, `SettingsScreen`, `NonStreamScreen`, `MicDiagnosticsScreen`, `MockDeviceKitScreen` 등. 공유 컨트롤은 `PillButton`, `CircleButton`, `SwitchButton`, `ControlsRow`. 테마는 `ui/theme/{Theme,Color,Shape}.kt`.

`ui/repo/`는 RepoScreen을 컴포넌트 단위로 쪼갠 패키지다 (`RepoScreen`, `RepoController`, `components/*`).

아이콘은 `compose-icons-lucide`로 통일되어 있다. androidx material-icons 의존성은 사용하지 않는다.

## 4. 앱 시작 시 동작

`MainActivity`는 다음을 수행한다.

1. Android 권한 요청
2. `SettingsManager` 초기화
3. 화면 켜짐 유지
4. 권한이 허용되면 capture provider를 한 번씩 활성화(`activate`). Meta provider는 여기서 DAT SDK를 초기화하고 registration·기기·호환성 모니터링을 시작한다
5. Compose UI 표시

필요 권한: Bluetooth / Bluetooth Connect / Internet / Record Audio / Camera.

## 5. 스트리밍 제어 구조

`StreamViewModel`이 중심이다. `v0.0.1` Record UI는 RTMP/HTTP만 선택하며, `SettingsManager.transportMode`와 `buildTransport()`가 다음 세션에 해당 factory를 적용한다. 내부 WHIP factory는 남아 있지만 Record UI 진입 시 WHIP 설정은 RTMP로 정규화된다.

### 5.1 capture session

소스 종류와 관계없이 한 경로다. Record 화면의 시작 버튼이 `startCapture(providerId)`를 부른다.

- provider의 `openSession(config, sink)`으로 세션을 연다. sink는 받은 `CaptureFrame`을 그대로 `Transport.sendFrame`에 넘긴다.
- RTMP의 HEVC 패스스루가 켜져 있으면 `config.passthroughCodec = HEVC`로 기기 인코딩 프레임을 요청한다. Meta는 이를 DAT `compressVideo`로 바꾼다.
- `CaptureSession.state`가 `Ended(reason, message)`가 되면 메시지를 보여주고 세션을 멈춘다. `ENDED_BY_DEVICE`는 `GLASSES_STOP`(close-intent 전송), 나머지는 `FATAL_ERROR`로 처리한다.
- 서버 `deviceType`, foreground service type, 알림 문구는 provider descriptor에서 온다(`meta_glasses_android` / `phone_android`).

### 5.2 provider별 동작

- Meta(`:device-meta`): DAT `DeviceSession` + `Stream`을 만들고, 오래된 콜백 무시, 기기 pause 후 재개, 20초 start timeout, 에러 매핑을 세션 안에서 처리한다. 사진은 HEIC를 디코드해 EXIF 회전을 적용한다.
- 폰(`:device-phone`): `PhoneCameraManager`의 I420 프레임을 `devicePtsUs = null`로 보낸다(transport가 도착 시각으로 PTS를 찍는다). 카메라는 프로세스 lifecycle에 묶여 화면 재생성에도 유지되고 백그라운드에서 멈춘다.

### 5.3 foreground service

스트리밍 중 `StreamingService`가 올라간다. foreground notification 표시, partial wake lock 획득(10분 timeout), background/screen lock 상태에서도 스트리밍 유지 시도.

## 6. backend 연동

RTMP/HTTP와 dormant WHIP 구현이 공유하는 `EgoFlowBackendClient` 기준. 모든 호출은 동기식이며 `Dispatchers.IO`에서 실행된다. base URL은 `AuthPrefs.egoFlowApiBaseUrl`을 정규화해 `/api/v1`을 보장한다.

### 6.1 로그인

- `POST /api/v1/auth/app/login` — `AuthPrefs`의 `egoFlowUserId`/`egoFlowPassword` 전송, JWT token 획득
- 토큰은 list/register 호출 간 캐시되며 401 시 재로그인

### 6.2 repository 선택

- `GET /api/v1/repositories/maintain` — 사용자가 maintain 가능한 repository 목록 조회
- 선택된 repository id/name을 `RepoPrefs`에 저장

### 6.3 recording session 생성

- `POST /api/v1/streams/register`
- request: `repositoryId`, `deviceType`, `ingestType`(지원 RTMP는 `MEDIAMTX`, HTTP는 `HTTP`; dormant WHIP 구현도 `MEDIAMTX`)
- response: `recording_session_id` (서버가 PENDING RecordingSession 생성/재사용)
- 응답에 `X-Refreshed-Token` 헤더가 오면 이후 요청에 즉시 반영
- 결과는 `RegisteredStreamSession(authToken, userId, recordingSessionId)`로 보관

### 6.4 publish ticket 발급

- `POST /api/v1/streams/{recordingSessionId}/publish-ticket`
- response로 `stream_path`, `publish_ticket`(TTL 60s)를 받아 최종 publish URL을 조립
- 결과는 `PublishTicketGrant(authToken, streamPath, publishTicket, publishUrl)`

### 6.5 RTMP publish

- publish URL: `rtmp://{host}:1935/{stream_path}?ticket={publish_ticket}` 또는 `rtmps://...`
- `ticket` query가 publish auth를 담당한다
- `RtmpPublisher`는 `rtmp://`와 `rtmps://`를 모두 허용한다. `rtmps://`는 기본 포트 `1936`, host-bound TLS socket, SNI/endpoint identification, hostname 검증을 사용

### 6.6 stop / close-intent

정상 종료(사용자 Stop 또는 glasses 종료)일 때만:

- `POST /api/v1/recordings/{recordingSessionId}/close-intent`
- 서버가 이 세션을 `NORMAL_DISCONNECT`로 기록

실패/네트워크 유실 시에는 close-intent를 생략하고 소켓만 닫는다 → 서버가 `UNEXPECTED_DISCONNECT`로 기록한다. STREAMING에 도달하지 못한 반쯤 만들어진 세션은 close-intent 대상이 아니므로 그대로 둔다.

> 예전 문서의 `/recordings/:id/stop`(USER_STOP/GLASSES_STOP body)와 owner-lease heartbeat, `STALE_PUBLISH_CONNECTION` 기반 reconnect는 더 이상 존재하지 않는다. 앱 내부 `StopReason`(USER_STOP/GLASSES_STOP/NETWORK_LOST/FATAL_ERROR)은 UI 문구/close-intent 여부를 정하는 데만 쓰인다.

## 7. 실패 처리

- transport 오류는 `classifyRtmpTransportFailure`가 retryable/non-retryable로 분류한다. 네트워크/timeout은 retryable, TLS handshake/hostname mismatch/auth 실패는 non-retryable.
- 다만 **앱은 자동 reconnect를 하지 않는다.** 실패는 `TransportState.Failed(reason)`로 올라오고, `StreamViewModel`이 스트림을 내리고 device selection으로 돌아간다. 사용자가 새로 시작하면 register부터 다시 시작한다.
- `RtmpDiagnostics`는 최근 이벤트를 유지하며 debug overlay(`SettingsManager.rtmpDebugOverlayEnabled`)로 노출된다. `publishUrl`의 `ticket`/`token`/`pass`/`authorization` 값은 자동 마스킹된다.

## 8. 설정 구조

설정은 세 저장소로 나뉜다.

### 8.1 `:app/settings/SettingsManager.kt`

app-wide 일반 설정. SharedPreferences `"egoflow_settings"`.

- `transportMode` — 내부 enum은 `RTMP` / `WHIP` / `HTTP`를 보존하지만 `v0.0.1` Record UI는 RTMP/HTTP만 허용하고 WHIP을 RTMP로 정규화 (기본 RTMP)
- `rtmpEnabled` (기본 true), `rtmpAudioEnabled`, `audioSource`(AUTO/GLASSES/PHONE), `rtmpCompressVideo`, `rtmpVideoCodec`(H264/HEVC), `rtmpDebugOverlayEnabled`
- `videoQuality`(LOW/MEDIUM/HIGH), `themeMode`(SYSTEM/LIGHT/DARK)

### 8.2 `:transport-rtmp/settings/AuthPrefs.kt`

EgoFlow backend 인증. AES-GCM 키는 Android Keystore에 보관한다. remember-me를 선택한 경우에만 비밀번호 암호문을 app-private SharedPreferences `"egoflow_auth_keystore"`에 저장하며, 선택하지 않으면 비밀번호를 프로세스 메모리에만 유지한다.

- `egoFlowApiBaseUrl`, `egoFlowUserId`, `egoFlowPassword`, `rememberMe`, `authDisplayName`

`device_type`은 별도 저장 없이 런타임에 결정된다(현재 capture provider descriptor의 `backendDeviceType`, `deviceTypeProvider`).

### 8.3 `:transport-rtmp/settings/RepoPrefs.kt`

선택된 repository. SharedPreferences `"egoflow_repo"`.

- `egoFlowRepositoryId`, `egoFlowRepositoryName`

## 9. 빌드 및 실행

```bash
cd apps/android
./gradlew assembleDebug
```

실행 전 준비:

- JDK 17과 Android SDK를 설정한다.
- Meta DAT Android 1.1.1은 Maven Central에서 받아오므로 GitHub 토큰이 필요 없다.
- 실제 안경 등록에 필요한 Meta 설정은 [안경 등록 가이드](meta-glasses.md)를 참고한다.

런타임 backend/인증 설정은 앱 안에서 `AuthPrefs`/`RepoPrefs`에 저장한다.

실기기에서 로컬 server를 붙일 때: host의 public HTTP 포트를 유지하고 device에서 `adb reverse`로 포트를 매핑한 뒤, 앱의 backend base URL을 해당 로컬 주소로 설정한다. RTMP/RTMPS/HLS도 필요 시 각각 `adb reverse`를 건다.

## 10. 구현을 읽을 때 확인할 사항

- DAT 기반 glasses live preview가 capture provider(`:device-meta`) 뒤에서 어떻게 동작하는가
- Android가 backend가 발급한 publish-ticket로 어떻게 RTMP/RTMPS publish 하는가
- recording-session 기반 server 구조에서 app이 어떤 identifier를 보관하고, heartbeat/reconnect 없이 close-intent로 종료 의도를 전달하는가
- 같은 seam을 공유하는 지원 HTTP와 dormant WHIP 구현이 RTMP에서 어떤 지점에서 갈라지는가 ([Android 아키텍처 §4](architecture.md))

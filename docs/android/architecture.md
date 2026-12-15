# EgoFlow Android Architecture

이 문서는 `apps/android`의 캡처 및 전송 흐름을 아키텍처 관점에서 정리한다.

## 1. 전체 구조

```mermaid
flowchart TD
    Glasses["Meta AI Glasses (DAT)"]
    PhoneCam["Phone camera (CameraX)"]

    subgraph AppRepo["ego-flow-app"]
        subgraph AndroidApp["apps/android"]
            direction TB
            App[":app — UI, StreamViewModel, foreground service, CaptureProviderRegistry"]
            Core[":core — Capture / Transport interfaces, encoders"]
            Meta[":device-meta — MetaCaptureProvider (유일한 Meta SDK 의존)"]
            Phone[":device-phone — PhoneCaptureProvider"]
            Rtmp[":transport-rtmp — RtmpTransport + EgoFlowBackendClient"]
            Whip[":transport-whip — dormant experimental WhipTransport"]
            Http[":transport-http — HttpTransport"]
            App --> Core
            App --> Meta
            App --> Phone
            Meta --> Core
            Phone --> Core
            App --> Rtmp
            App -. dormant .-> Whip
            App --> Http
            Rtmp --> Core
            Whip --> Core
            Http --> Core
        end
    end

    Backend["EgoFlow backend"]
    MediaMTX["MediaMTX (외부 ref ingest)"]
    SiblingFork["Sibling fork: Clone Glasses (slab-append)"]

    Glasses -->|DAT live stream| Meta
    PhoneCam --> Phone
    Rtmp -->|register / publish-ticket / close-intent| Backend
    Whip -. experimental reference .-> Backend
    Http -->|register / publish-ticket / http-streams chunks| Backend
    Rtmp -->|RTMP publish| MediaMTX
    Whip -. WHIP SDP / WebRTC .-> MediaMTX

    Core -.->|Transport seam / shared encoders| SiblingFork
```

본 저장소는 RTMP / WHIP / HTTP 구현 모듈을 모두 포함한다. `v0.0.1` 제품 UI와 실기기 acceptance는 RTMP/RTMPS와 HTTP만 대상으로 하며, WHIP 모듈은 비활성 실험 코드다. slab-append 기반의 Clone-server 트랙만 sibling fork인 **Clone Glasses**가 담당하며, 두 저장소는 `:core`의 `Transport` 인터페이스/`VideoEncoder` 등 공유 자산을 같은 모양으로 유지하는 fork 전략으로 분리됐다. fork 위치는 [Android README](../../apps/android/README.md)의 "Sibling fork" 절 참고.

## 2. Android 모듈 구성

Android 앱은 일곱 개의 Gradle 모듈로 나뉜다 (`settings.gradle.kts`).

| 모듈 | 역할 | 핵심 타입 |
| --- | --- | --- |
| `:app` | Android entrypoint, UI, foreground service, `StreamViewModel`, settings, capture provider 발견 | `MainActivity`, `StreamViewModel`, `StreamingService`, `capture/CaptureProviderRegistry`, `ui/*`, `settings/SettingsManager` |
| `:core` | 벤더·transport 중립 공통 — capture API(`CaptureProvider`, `CaptureSession`, `CaptureFrame`), `Transport` 인터페이스, `TransportFactory`, codec/state 타입, video encoder, YUV 변환 | `core/capture/api/*`, `core/transport/api/Transport`, `TransportFactory`, `TransportTypes`, `core/encoder/VideoEncoder`, `YuvFrameConverter` |
| `:device-meta` | Meta 안경 capture provider. Meta Wearables DAT SDK에 의존하는 유일한 모듈 | `MetaCaptureProvider`, `MetaCaptureSession`, `MetaMappings` |
| `:device-phone` | 폰 후면 카메라 capture provider (CameraX) | `PhoneCaptureProvider`, `PhoneCaptureSession`, `PhoneCameraManager` |
| `:transport-rtmp` | RTMP/RTMPS 구현 + 공유 `EgoFlowBackendClient` + auth/repo prefs | `transport/rtmp/RtmpTransport`, `stream/rtmp/RtmpStreamer`, `RtmpPublisher`, `egoflow/EgoFlowBackendClient`, `settings/AuthPrefs`, `RepoPrefs` |
| `:transport-whip` | dormant/experimental WHIP(WebRTC-HTTP Ingestion) 구현; `v0.0.1` UI 선택 불가 | `transport/whip/WhipTransport`, `WhipClient`, `WhipPeerConnection`, `WhipTransportFactory` |
| `:transport-http` | fragmented-MP4 chunk 업로드 구현 | `transport/http/HttpTransport`, `HttpLiveRecorder`, `FragmentedMp4Muxer`, `HttpLiveUploader`, `HttpTransportFactory` |

`:app`은 기기별 모듈과 전송 모듈을 연결하고 `:core`의 `Transport`와 capture 인터페이스를 사용한다. 각 transport 구현과 각 capture provider는 자기 모듈 안에 봉인되어 있어, 다른 transport(예: fork의 slab-append)나 다른 안경이 같은 seam을 따라 들어올 수 있다. Meta SDK와 CameraX는 `:app`의 compile classpath에 없으므로 `:app`에서 import하면 컴파일이 깨진다.

> `EgoFlowBackendClient`(register/publish-ticket/close-intent/http-streams 제어면)는 물리적으로 `:transport-rtmp`의 `io.egoflow.app.egoflow` 패키지에 있고, WHIP/HTTP 구현 모듈이 이를 재사용한다. 이 구조 설명은 WHIP의 release support를 뜻하지 않는다.

## 3. Capture seam과 Transport seam

캡처 소스(안경, 폰 카메라)와 전송 경로(RTMP, HTTP, ...)는 각각 `:core`에 있는 인터페이스 뒤에 숨는다. `StreamViewModel`은 둘 다 인터페이스로만 다룬다: provider가 연 `CaptureSession`의 프레임을 `Transport.sendFrame`으로 넘긴다.

```mermaid
flowchart LR
    SVM["StreamViewModel<br/>(:app)"]
    Iface["Transport interface<br/>(:core)"]
    Factory["TransportFactory<br/>(:core; 구현체는 각 모듈)"]
    Rtmp["RtmpTransport"]
    Whip["WhipTransport"]
    Http["HttpTransport"]
    Backend["EgoFlowBackendClient"]

    SVM -->|Transport.state| Iface
    SVM -->|SettingsManager.transportMode 로 선택| Factory
    Factory --> Rtmp
    Factory -. dormant only .-> Whip
    Factory --> Http
    Rtmp -.implements.-> Iface
    Whip -.implements.-> Iface
    Http -.implements.-> Iface
    Rtmp --> Backend
    Whip --> Backend
    Http --> Backend
```

- `StreamViewModel`은 `Transport` 인터페이스만 참조한다.
- 내부 enum/factory는 `TransportId.RTMP` / `WHIP` / `HTTP`를 인식하지만, `v0.0.1` Record UI는 RTMP와 HTTP만 선택한다. `recordTransportMode()`와 `normalizeRecordTransportMode()`는 저장된 WHIP 값을 RTMP로 정규화한다.
- 지원되는 RTMP/HTTP 선택을 바꾸면 다음 세션 시작 시 transport 인스턴스가 교체된다(idle일 때 `maybeRebuildTransport`). WHIP factory는 향후 검증용으로만 남아 있다.
- `TransportId`에는 `SLAB`도 있지만 본 앱에는 wiring 되어 있지 않다(선택 시 RTMP로 fallback). slab 구현은 sibling fork에 있다.

### 3.1 Transport 인터페이스 표면

`core/transport/api/Transport.kt`의 실제 메서드:

- `startSession(sessionId, codec)` — 사전 handshake(publish ticket, auth 등)를 끝내고 프레임 수용 준비. 실패 시 `TransportStartException(reason)`.
- `sendFrame(frame: CaptureFrame)` — 캡처 소스에서 온 프레임 하나. `CaptureFrame`은 `:core`의 `core/capture/api`에 있는 벤더 중립 타입이다.
  - `CaptureFrame.Raw` + `devicePtsUs` — planar I420. transport가 자체 MediaCodec으로 인코딩하고, PTS는 기기 시계 기준으로 계산한다(현재 glasses 경로).
  - `CaptureFrame.Raw` + `devicePtsUs = null` — 같은 인코딩 경로에서 PTS를 도착 시각으로 찍는다(현재 phone-camera 경로).
  - `CaptureFrame.Encoded` — 기기가 이미 인코딩한 bitstream 패스스루(재인코딩 없음). RTMP는 HEVC만 싣고, HTTP/WHIP는 버린다.
  - 프레임의 byte array는 프레임이 소유한다. 생산자는 넘긴 뒤 수정하지 않으므로 transport는 복사 없이 큐에 넣을 수 있다.
- `stopSession(reason)` — flush/release. idle에서 호출해도 no-op.
- `state: StateFlow<TransportState>` / `videoFramesSent()` — UI가 소비하는 상태와 송신 프레임 카운터.

transport-specific 개념(publish ticket, byte offset, HLS URL 등)은 이 표면에 올라오지 않고 각 구현 안에 머문다.

### 3.2 Capture seam

`core/capture/api/`의 타입:

- `CaptureProvider` — SDK 하나당 하나. setup 상태(`ProviderSetupState`), 지금 캡처할 기기(`activeDevice`), 사용자가 조치할 일(`attention`, 예: 펌웨어 업데이트), 권한 확인(`ensureCapturePermission`), setup/teardown(`startSetup`/`startTeardown`), 세션 생성(`openSession`).
- `CaptureProviderDescriptor` — provider가 스스로를 설명하는 데이터: 표시 이름, 시작 버튼 라벨, 서버로 보내는 `backendDeviceType`, foreground service type, 표시 순서, `CaptureCapabilities`(기기 인코딩 코덱, 사진, 선택 가능한 화질과 해상도), setup 단계 유무(`ProviderSetup`).
- `CaptureSession` — 녹화 1회. `state`(`Starting` / `Streaming` / `Paused` / `Ended(reason, message)`), `deviceStatus`(health card의 Device 행, 없으면 `null`), `notices`(세션을 멈추지 않는 안내), `capturePhoto()`, `stop()`. SDK의 세션·스트림 lifecycle, 오래된 콜백 무시, pause 후 재개, start timeout은 세션 안에 숨는다.
- `CaptureFrameSink` — 세션이 capture 스레드에서 `CaptureFrame`을 넘기는 콜백.
- `CaptureFailureReason` — 앱이 다루는 실패 범주. 벤더 에러는 여기로 매핑하고, 맞는 것이 없으면 `INTERNAL`. `ENDED_BY_DEVICE`만 서버에 `GLASSES_STOP`으로, 나머지는 `FATAL_ERROR`로 보고된다.

규칙:

- **앱은 provider 종류로 분기하지 않는다.** 화면에 그릴 버튼, 배너, 상태 행, 화질 설정 문구, 알림 문구, foreground service type, 서버 device type은 모두 descriptor·capabilities·attention 데이터에서 온다.
- **발견은 `ServiceLoader`로 한다.** 각 `:device-*` 모듈은 `src/main/resources/META-INF/services/io.egoflow.app.core.capture.api.CaptureProviderFactory`에 factory를 등록하고, `:app`의 `CaptureProviderRegistry`가 이를 `displayOrder` 순으로 모은다.
- **provider는 앱 전체에서 하나씩**이다(`CaptureProviderRegistry.get`). SDK 초기화는 런타임 권한이 허용된 뒤 `MainActivity`가 `activate(activity)`로 한 번 호출한다.

### 3.3 새 캡처 기기 추가

1. `:device-<vendor>` Android library 모듈을 만들고 `:core`와 벤더 SDK에 의존한다.
2. `CaptureProvider`와 `CaptureSession`을 구현한다. SDK 에러는 `CaptureFailureReason`으로, SDK 상태는 `CaptureState`/`CaptureStatus`로 매핑한다. 사용자 문구는 모듈 리소스에 둔다(`resourcePrefix`로 이름 충돌 방지).
3. 인자 없는 생성자를 가진 `CaptureProviderFactory`를 `META-INF/services/io.egoflow.app.core.capture.api.CaptureProviderFactory`에 등록한다.
4. 빌드 설정 두 줄을 추가한다: `settings.gradle.kts`의 `include(":device-<vendor>")`, `app/build.gradle.kts`의 `implementation(project(":device-<vendor>"))`.
5. [SBOM 생성 절차](../sbom.md#generate)에 따라 lockfile과 SBOM을 다시 만든다.

Kotlin 코드는 `:app`에서 고치지 않는다. 다만 매니페스트 수준의 선언은 앱에 남는다: 새 기기가 지금 없는 foreground service type을 쓰면 `StreamingService`의 `android:foregroundServiceType`에 추가하고, SDK가 앱 매니페스트에 meta-data나 intent-filter를 요구하면 그것도 추가한다(Meta의 `mwdat*` meta-data와 `egoflow://` 등록 콜백이 그런 예다).

안경 위에서 앱이 직접 도는 플랫폼(Snap Lens Studio, XREAL Unity 등)은 이 seam의 대상이 아니다. Android 기반이라면 Meta 의존이 없는 `:core`와 `:transport-*`를 라이브러리로 재사용하는 별도 앱으로 만든다.

## 4. transport별 데이터 흐름

RTMP와 HTTP 지원 경로 및 dormant WHIP 구현은 `register → publish-ticket` 제어면을 공유하고, 정상 종료 시 `close-intent`(NORMAL_DISCONNECT)를 best-effort로 보낸 뒤 세션을 닫는다. **owner-lease heartbeat와 자동 reconnect는 없다.** mid-stream 세션 사망은 앱이 아니라 서버/MediaMTX의 read/write timeout + hook이 감지한다. 실패/네트워크 유실 시 앱은 close-intent를 생략하고(서버가 UNEXPECTED_DISCONNECT로 기록) 에러를 노출한 뒤 device selection으로 돌아간다.

### 4.1 RTMP 지원 경로 / WHIP dormant 참고 경로 (ingestType `MEDIAMTX`)

```mermaid
sequenceDiagram
    participant Glasses
    participant App as :app (StreamViewModel)
    participant T as :transport-rtmp / dormant :transport-whip
    participant Backend as EgoFlow backend
    participant Server as MediaMTX (외부)

    Glasses->>App: DAT live camera stream
    App->>App: preview / YUV → bitmap
    App->>T: startSession / sendXxxFrame
    T->>Backend: register (ingestType=MEDIAMTX)
    Backend-->>T: recording_session_id
    T->>Backend: publish-ticket (TTL 60s)
    Backend-->>T: stream_path + publish_ticket
    alt RTMP
        T->>Server: rtmp://host:1935/{stream_path}?ticket=...
    else WHIP
        T->>Server: POST SDP offer (WebRTC), apply answer
    end
    App->>T: stopSession(USER_STOP/GLASSES_STOP)
    T->>Backend: close-intent (정상 종료 시)
```

- RTMP: `publishUrl = rtmp(s)://{host}:1935/{stream_path}?ticket={publish_ticket}`. 인코더는 H.264/HEVC. 오디오는 옵션(mic source auto/glasses/phone).
- WHIP dormant 구현: register/publish-ticket는 RTMP와 동일하다. 이후 WHIP URL을 만들고 WebRTC offer/ICE → SDP POST → answer 적용 → CONNECTED되면 Streaming하는 코드가 남아 있다. 협상 결과 코덱은 H.264, 오디오 없음(video-only)이며 glasses HEVC 패스스루는 drop한다. 이 경로는 `v0.0.1` UI에서 선택되지 않고 실기기 acceptance에도 포함되지 않는다.

### 4.2 HTTP-chunk (ingestType `HTTP`)

```mermaid
sequenceDiagram
    participant App as :app
    participant T as :transport-http
    participant Backend as EgoFlow backend

    App->>T: startSession
    T->>Backend: register (ingestType=HTTP)
    T->>Backend: publish-ticket
    T->>Backend: POST /http-streams/:id/start { publish_ticket }
    loop 캡처 중 (overlapped)
        T->>T: fMP4 fragment 인코딩 (HttpLiveRecorder + FragmentedMp4Muxer)
        T->>Backend: POST /http-streams/:id/chunks (octet-stream, 라이브)
    end
    App->>T: stopSession(graceful)
    T->>Backend: 마지막 fragment flush → POST /http-streams/:id/finish { total_bytes }
```

- 캡처와 업로드가 겹쳐서(overlapped) 진행된다. 예전의 "record 후 stop 시 통째 업로드" 방식이 아니다.
- 업로더는 서버의 10초 idle timeout이 발동하지 않도록 최소 간격으로 flush(heartbeat 성격)한다. video-only.
- foreground `StreamingService`가 세션과 마지막 drain 동안 프로세스를 살려둔다.

## 5. 왜 슬랩 트랙은 fork로 분리했는가

slab-append → Clone server 트랙을 동일 저장소의 별도 모듈(`:transport-slab`)로 두는 안을 한 번 시도했다가 revert 했다 (커밋 `a6f3a89`). RTMP/WHIP/HTTP 구현 모듈은 Android UI/glasses 연결 자산과 backend 제어면(register/publish-ticket/close-intent)을 공유하지만, slab-append는 서버 프로토콜·세션 모델·실패 모드가 크게 달라 한 저장소에서 유지할 때 모듈 경계가 자주 깨졌다. 대신 `:core`의 `Transport` 인터페이스와 encoder 자산만 동일하게 유지한 채 Clone Glasses를 **fork**로 분리했다.

## 6. 구현 읽기 순서

1. [Android README](../../apps/android/README.md) (Module layout, Sibling fork 절)
2. `core/src/main/java/io/egoflow/app/core/capture/api/`, `core/src/main/java/io/egoflow/app/core/transport/api/` — seam 타입
3. `app/src/main/java/io/egoflow/app/stream/StreamViewModel.kt` — capture session과 Transport의 소비자 + `buildTransport()`
4. `device-meta/src/main/java/io/egoflow/app/device/meta/MetaCaptureSession.kt` — DAT 세션 lifecycle을 숨기는 예
5. `transport-rtmp/src/main/java/io/egoflow/app/egoflow/EgoFlowBackendClient.kt` — 세 구현 모듈이 공유하는 backend 제어면
6. `transport-rtmp/.../transport/rtmp/RtmpTransport.kt`, `transport-whip/.../WhipTransport.kt`, `transport-http/.../HttpTransport.kt` — 세 구현 (WHIP은 dormant/experimental)
7. RTMP 세부는 [RTMP 가이드](rtmp.md)

# EgoFlow iOS 테스트

[iOS 설정](../../apps/ios/README.md)에 따라 [EgoFlow.xcodeproj](../../apps/ios/EgoFlow.xcodeproj)를 열고 `EgoFlow` 스킴을 선택한다. 시뮬레이터에서 ⌘U로 자동 테스트를 실행한 뒤 실기기에서 카메라와 안경 연결을 확인한다.

## 자동 테스트

⌘U는 가상 HTTP 응답, 토큰 갱신, 잘못된 청크 응답, H.264와 H.265 녹화물의 길이와 디코딩, Meta MockDeviceKit의 Ray-Ban Meta 원본 및 HEVC 프레임을 검사한다. 모의 기기 모듈은 테스트 타깃에만 연결된다. 추가로 등록 순서와 ID 중복, 권한 거부 시 서버 요청 차단, 테스트용 카메라의 녹화·일시 정지·사진 이벤트와 종료 후 콜백 처리를 확인한다.

### 로컬 RTMP 테스트

터미널에서 저장소 루트 기준으로 `cd apps/ios`를 실행한다. 이 디렉터리의 `capture.flv`는 Git에서 제외된다.

선택 테스트 `testLocalRTMP`는 시뮬레이터와 같은 Mac에서 로컬 수신기를 실행한 뒤 사용한다. Xcode의 스킴 환경 변수 `EGOFLOW_RTMP_TEST`에 `1`(H.264), `hevc`(H.265), `direct`(모의 안경 HEVC) 중 하나를 설정하고 해당 테스트를 실행한다. 매번 수신기를 다시 시작한다. 테스트는 로컬용 가짜 티켓을 사용한다.

```sh
ffmpeg -listen 1 -timeout 45 -rtmp_app live \
  -rtmp_playpath 'repo/df41986c-b466-4ee8-ad87-cac2568b65a8?ticket=demo' \
  -i rtmp://127.0.0.1:1935/live -c copy capture.flv
ffprobe -v error -count_frames -show_entries stream=codec_name,nb_read_frames capture.flv
```

H.264와 H.265는 각각 75프레임, Direct HEVC는 45프레임을 보낸다. 송출 종료 뒤 수신 파일을 확인한다. 테스트를 마치면 환경 변수를 해제한다.

## 실물 확인 순서

동의한 대상만 촬영하고 테스트 전용 저장소를 사용한다. iPhone에서 접속할 수 있는 서버와 쓰기 권한이 있는 계정이 필요하다.

1. 서버 주소에 `https://호스트[:포트]`를 입력한다. 앱이 `/api/v1`을 붙인다. 실기기에서 `localhost`는 iPhone 자신이다. 개발 서버는 같은 LAN의 접근 가능한 호스트 이름을 사용하고 로컬 네트워크 권한을 허용한다. HTTP와 RTMP는 암호화되지 않으므로 신뢰할 수 있는 테스트망에서만 사용한다.
2. **Sign in → iPhone → Save to**에서 저장소를 선택한다. 라이브를 끄고 H.264로 15초 녹화한 뒤 **Stop**을 누른다. 대시보드에서 처리가 끝나면 길이, 방향, 재생을 확인한다. 이 단계로 서버 문제와 안경 연결 문제를 구분할 수 있다.
3. **Glasses → Connect my glasses**에서 Meta AI에 등록한다. Bluetooth와 카메라 접근을 허용하고 안경을 착용한다. **Glasses connected**가 되면 같은 녹화를 반복한다. 녹화 중 사진 버튼에서 공유도 확인한다.
4. **Enable Live Streaming**을 켠 뒤 다른 기기의 대시보드에서 라이브 영상을 확인한다. 중지 후 라이브가 사라지고 저장 영상이 재생되는지 확인한다. 서버와 같은 호스트의 TCP 1935를 사용한다. **Use RTMPS**는 신뢰되는 인증서와 TCP 1936 리스너가 필요하다.
5. H.265도 녹화와 라이브를 반복한다. **Direct HEVC**는 안경 라이브에서만 표시되며 재인코딩 없이 송출한다. HEVC와 Enhanced RTMP를 지원하는 수신기가 필요하다.
6. 안경을 접었다 펴고, 연결을 끊고, 앱을 백그라운드로 보내 본다. 일시 정지·종료 상태와 다음 녹화 시작이 정상인지 확인한다.

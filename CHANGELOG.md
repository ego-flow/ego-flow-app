# Changelog

All notable changes to EgoFlow App are documented in this file.

## v0.0.2 (unreleased)

- Move the Android and iOS clients to `apps/android` and `apps/ios`. Open the new project
  directories and move any local build or signing configuration there after pulling.
- Retire the standalone Gemini Live and OpenClaw iOS experiment. Its last snapshot is
  [available in Git history](https://github.com/ego-flow/ego-flow-app/tree/7816f2613063483cc54d6a590def10ea35fad4a8/samples/CameraAccess).
- Upgrade Meta Wearables DAT for Android from 0.8.0 to 1.1.1. Gradle now uses Maven
  Central without a GitHub token. The app targets JVM 11 bytecode with the same Android minimum.
- Attach the camera through the device session and release it on teardown. Keep the stream
  attached during recoverable glasses pauses and handle session stops after unregistration.
- Report registration failures and prompt for an EgoFlow update when the SDK is too old.

## v0.0.1

### Added

- Supported Android streaming over RTMP/RTMPS and HTTP chunk upload.
- A dormant, experimental WHIP module retained for future qualification; it is not selectable in
  the `v0.0.1` UI or included in release acceptance.
- Meta Wearables DAT camera integration with a phone-camera fallback.
- EgoFlow backend login, repository selection, and recording-session lifecycle support.
- Local release signing configuration through ignored property files.

### Changed

- Release documentation and repository layout were prepared for the first public release.
- Clarified that Android is the only supported client and that the retained iOS Gemini/OpenClaw
  source is excluded from release builds and the contest demonstration.
- Clarified that the app repository is mixed, source-available material rather than part of
  EgoFlow's MIT/OSI claim.

### Fixed

- Preserved RTMP playback across glasses-stream resolution changes by refreshing codec state and
  maintaining a monotonic output timeline.
- Increased only the HTTP chunk-response read timeout from 10 to 20 seconds for slower remote
  uploads. Resumable reconciliation and terminal-failure UI remain post-v0.0.1 work.

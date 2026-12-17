# EgoFlow

EgoFlow records and streams video from Meta glasses or a phone camera. The Android and
iPhone apps use the same EgoFlow backend. Each has its own build and tests.

| App | Open in your IDE | Status |
| --- | --- | --- |
| [Android](apps/android/README.md) | [`apps/android/`](apps/android/) in Android Studio | Supported client |
| [iOS](apps/ios/README.md) | [`apps/ios/EgoFlow.xcodeproj`](apps/ios/EgoFlow.xcodeproj) in Xcode | Development build awaiting hardware validation |

Both apps support HTTP recording and RTMP/RTMPS live publishing. Android also includes
a dormant WHIP module that the recording UI does not expose.

**Updating an existing checkout** — Git moves the tracked projects. If you have local
configuration in the old directories, move `local.properties` and `keystore.properties`
to `apps/android/` and `Local.xcconfig` to `apps/ios/`. Check any relative signing paths
and reopen the projects from the locations above. Keep local configuration out of Git.

## Android

The development build is `0.0.2`. Use JDK 17 and Android SDK 35. Set `ANDROID_HOME` or
configure `sdk.dir` in `apps/android/local.properties`. Gradle resolves Meta Wearables
DAT 1.1.1 from Maven Central.

```bash
cd apps/android
./gradlew testDebugUnitTest assembleDebug
./gradlew installDebug  # optional, with a connected device
```

See the [Android setup and module guide](apps/android/README.md) for credentials,
release signing and tests. Follow the [Meta glasses guide](docs/android/meta-glasses.md)
for pairing, permissions, and APK registration. For the previous APK and its original
instructions, see the [v0.0.1 release](https://github.com/ego-flow/ego-flow-app/releases/tag/v0.0.1)
and [v0.0.1 README](https://github.com/ego-flow/ego-flow-app/blob/v0.0.1/README.md).

## iOS

On macOS, open the project from the repository root.

```bash
open apps/ios/EgoFlow.xcodeproj
```

Select the `EgoFlow` scheme and an iPhone simulator. Press ⌘R to run or ⌘U to test.
See [iOS setup](apps/ios/README.md) for signing and camera providers and
[the test guide](docs/ios/testing.md) for simulator and hardware checks.

## Repository guide

- [Project overview](docs/README.md), [scope](docs/architecture/scope.md) and [decisions](docs/decisions/)
- [Android architecture](docs/android/architecture.md) and [RTMP implementation](docs/android/rtmp.md)
- [Release notes](CHANGELOG.md), [Android SBOM](docs/sbom.md) and [reporting tools](tools/)
- [Licensing and provenance](docs/licensing-and-provenance.md) and [v0.0.1 inventory](docs/provenance-inventory.csv)
- [Contributing](.github/CONTRIBUTING.md), [code of conduct](.github/CODE_OF_CONDUCT.md) and [governance](docs/governance.md)
- [Security](.github/SECURITY.md) and [support](.github/SUPPORT.md)

## Attribution and license

This repository contains code derived from Meta Wearables DAT sample apps ([iOS](https://github.com/meta/meta-wearables-dat-ios/tree/main/samples), [Android](https://github.com/meta/meta-wearables-dat-android/tree/main/samples)) and from the [VisionClaw](https://github.com/Intent-Lab/VisionClaw)
project. The reviewed Meta terms do not authorize MIT or OSI relicensing of that derived source.
This app repository is therefore published as mixed, source-available material under the applicable
upstream terms and is excluded from EgoFlow's MIT/OSI claim. The MIT components are
`ego-flow-server` and `ego-flow-py`. Do not treat this entire tree as open source until the derived
code is replaced or separate written permission is obtained. See the [license](LICENSE),
[upstream notice](NOTICE) and [third-party notices](THIRD_PARTY_NOTICES.md).

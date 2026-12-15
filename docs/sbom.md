# Android software bill of materials

The [Android SBOM](../sbom.cdx.json) lists the dependencies Gradle resolves for
`releaseRuntimeClasspath` in CycloneDX 1.6 JSON format.

## Generate

Run the following commands from the repository root with JDK 17 and the Android SDK.
The [generator](../tools/generate-sbom.sh) uses the checked-in Gradle wrapper.
Gradle resolves the DAT artifacts from Maven Central without a GitHub token.

```bash
./tools/generate-sbom.sh
```

The [Gradle init script](../tools/cyclonedx.init.gradle.kts) loads the CycloneDX Gradle
plugin 3.3.0 only during SBOM generation.

The Android project tracks Gradle dependency locks for every module. When changing
dependencies, use the following commands to refresh the lockfiles and then the SBOM.

```bash
cd apps/android
./gradlew --write-locks \
  :app:dependencies \
  :core:dependencies \
  :device-meta:dependencies \
  :device-phone:dependencies \
  :transport-http:dependencies \
  :transport-rtmp:dependencies \
  :transport-whip:dependencies
cd ../..
./tools/generate-sbom.sh
```

## Included scope

- the Android `:app` release-runtime component and its direct and transitive Gradle dependencies;
- the local `:core`, `:device-meta`, `:device-phone`, `:transport-http`, `:transport-rtmp`, and `:transport-whip` modules;
- Meta Wearables Device Access Toolkit artifacts, including `mwdat-core` and `mwdat-camera`;
- package versions, package URLs, available license metadata, external references, and the dependency graph reported by Gradle and upstream package metadata.

## Native libraries in the 0.0.2 build

Run [the inventory generator](../tools/generate-android-binary-inventory.sh) after building the
release APK. It writes `docs/android-native-binary-inventory-v0.0.2.csv`. DAT 1.1.1 ships
native libraries in `mwdat-core` only. The generator checks 116 entries across four ABIs.
To check a debug build separately, pass both the APK path and a temporary CSV path.

## Signed APK native-binary reconciliation for v0.0.1

The [v0.0.1 inventory](android-native-binary-inventory.csv) was generated from the signed
release APK with the [v0.0.1 inventory script](https://github.com/ego-flow/ego-flow-app/blob/v0.0.1/tools/generate-android-binary-inventory.sh).
It records each APK entry, binary SHA-256, Maven coordinate, matching AAR entry and AAR SHA-256.

- The reconciled release APK SHA-256 is `4f48f8f07d0b77210ed48b150e04c66864d653885b3a12cd184c9e16d75a850b`.
- 308 of 308 APK `.so` entries matched an AAR entry by both ABI-relative path and SHA-256.
- The APK contains 77 native library names for each of four ABIs: `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`.
- The matched binaries came from seven resolved coordinates: AndroidX Camera Core 1.4.1 (8 entries), AndroidX DataStore Core Android 1.2.1 (4), AndroidX Graphics Path 1.0.1 (4), fbjni 0.7.0 (8), Meta `mwdat-core` 0.8.0 (88), Meta `mwdat-camera` 0.8.0 (192), and WebRTC SDK Android 125.6422.07 (4).
- The inventory SHA-256 is `bc5f7666d870de80f379c487fad3e6eb6d35084659375f5e7678367b34a5daf3`.

This reconciliation identifies which resolved AAR supplied each packaged native entry. It does not independently assign a license to embedded subcomponents or override the publisher's license and notice files. The applicable package-level evidence and remaining Meta redistribution limitation are recorded in [the third-party notices](../THIRD_PARTY_NOTICES.md).

The local Android modules intentionally have no standard license identifier in the generated
SBOM. The [licensing and provenance review](licensing-and-provenance.md) explains why
EgoFlow's MIT/OSI claim excludes the app.

## Excluded scope and known gaps

- The [iOS client](../apps/ios/README.md) builds separately with Swift Package Manager. Its [dependency notices](../apps/ios/Acknowledgements.md) are outside the Android SBOM.
- Server, Python package, and container components have separate SBOMs and are not merged into this app document.
- The [source inventory](provenance-inventory.csv) records provenance at the time of the v0.0.1 review and retains the original paths.
- Native libraries embedded inside third-party AARs may not appear as independently named components when their publisher metadata does not expose them. The supplementary inventory attributes every signed-APK native entry to its exact AAR, but transitive native subcomponents remain governed by publisher metadata and notices rather than inferred relicensing.
- The SBOM records the release-runtime graph, while the committed lockfiles cover additional debug, test, Android tooling, and plugin configurations. Those build-time-only entries are intentionally absent from the runtime SBOM.
- A component with missing license metadata is unresolved, not license-free. Review its upstream terms before redistribution.

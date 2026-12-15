# Getting Started With Meta AI Glasses on Android

Start with the [Android build instructions](../../apps/android/README.md). Run the shell commands below from the repository root in a single session.

EgoFlow uses Meta's Wearables Device Access Toolkit (DAT) to register the Android app with the
Meta AI app and request access to a supported pair of glasses. Complete the following preparation
on the Android phone before starting a glasses-based recording:

1. Install the Meta AI app on an Android 12 (API 31) or newer phone supported by EgoFlow.
2. For a registered Integration or release-channel build, sign in with a Meta account that can
   access that Integration or release channel. Local Developer Mode builds use the separate `0`/`0`
   path documented below.
3. Pair the supported glasses in the Meta AI app, confirm that they are connected, and keep
   Bluetooth and Internet access enabled.
4. If the Integration is distributed through a release channel, accept the tester invitation and
   select that channel in the Meta AI app before opening EgoFlow.

Meta's registration and device-permission flows are separate. In EgoFlow, start registration and
complete the Meta registration dialog presented by the installed DAT version. After registration
succeeds, the first `Start streaming` attempt checks and, when needed, requests DAT Camera
permission for the glasses camera. Do not start a stream until EgoFlow reports that the glasses are
registered and available. See Meta's
[Wearables developer documentation](https://wearables.developer.meta.com/docs/develop/)
for the upstream model.

On first launch, EgoFlow also requests Android runtime permissions:

- Camera, Microphone, and Bluetooth are required by the current app permission gate.
- Notifications are recommended but optional when Android 13 or newer requests that runtime
  permission.
- The `v0.0.1` proof-of-concept and hardware acceptance keep the `Stream audio` setting off.
  Granting the Android Microphone permission does not enable capture or change that test scope.

## Register a source-built APK

A source-built APK used with a registered Integration or release channel must use Android identity
values that match the same Meta Wearables Developer Center Integration:

- Android package name: `io.egoflow.app` (the Developer Center `Package` field)
- the APK signing certificate represented by the Developer Center `App signature` field
- `mwdat_application_id` / `MWDAT_APPLICATION_ID`
- `mwdat_client_token` / `MWDAT_CLIENT_TOKEN`

Build the exact release artifact that will be installed. The signing check also requires `xxd` and
OpenSSL plus the Android SDK's
[`apksigner`](https://developer.android.com/tools/apksigner#options-verify); fresh SDK installations
do not always add `apksigner` to `PATH`. Point `APKSIGNER` at the executable under the installed
Build Tools version, then inspect the embedded signer certificate:

```bash
cd apps/android
if ! ./gradlew assembleRelease; then
  printf 'Release APK build failed.\n' >&2
  exit 1
fi
APK_PATH="app/build/outputs/apk/release/app-release.apk"
APKSIGNER="<path-to-android-sdk>/build-tools/<version>/apksigner"
if [ ! -x "$APKSIGNER" ] || ! command -v xxd >/dev/null || \
   ! command -v openssl >/dev/null; then
  printf 'apksigner, xxd, and OpenSSL are required.\n' >&2
  exit 1
fi
"$APKSIGNER" verify --print-certs "$APK_PATH"
```

The current Developer Center `App signature` value is the signer certificate's SHA-256 digest,
encoded as unpadded Base64URL. For the single-signer `v0.0.1` APK, derive it from the
`Signer #1 certificate SHA-256 digest` line without exposing a keystore or password:

```bash
CERT_SHA256_HEX="$(
  "$APKSIGNER" verify --print-certs "$APK_PATH" |
    sed -n 's/^Signer #[0-9][0-9]* certificate SHA-256 digest: //p'
)"
if [[ ! "$CERT_SHA256_HEX" =~ ^[[:xdigit:]]{64}$ ]]; then
  printf 'Expected exactly one SHA-256 signer digest.\n' >&2
  exit 1
fi
APP_SIGNATURE="$(
  printf '%s' "$CERT_SHA256_HEX" |
    xxd -r -p |
    openssl base64 -A |
    tr '+/' '-_' |
    tr -d '='
)"
if [[ ! "$APP_SIGNATURE" =~ ^[A-Za-z0-9_-]{43}$ ]]; then
  printf 'App signature conversion failed.\n' >&2
  exit 1
fi
printf '%s\n' "$APP_SIGNATURE"
```

Register that value in the Android Integration's `App signature` field before installing the APK.
If `apksigner` reports multiple signers, do not guess which digest to register; follow the current
Developer Center guidance for that artifact. Verify that `Package`, `App signature`,
`Application ID`, and the client token all belong to the same Integration. A debug keystore, a
release keystore, and a lab-specific keystore produce different app signatures; building with a
different keystore requires the new signing certificate to be registered before that APK can use
the Integration.

For a cold installation, remove any existing `io.egoflow.app` package before installing the
verified release artifact. Uninstalling deletes that app's local settings and login data:

```bash
if adb shell pm path io.egoflow.app >/dev/null 2>&1; then
  adb uninstall io.egoflow.app || exit 1
fi
adb install "$APK_PATH"
```

Use `adb install -r "$APK_PATH"` only when the installed app and the new APK are known to use the
same signing certificate and preserving local app data is intentional. Otherwise Android rejects
the update with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`.

When using a release channel, the Meta AI login account must also be an approved tester for the
selected channel. Follow Meta's
[Android Integration](https://wearables.developer.meta.com/docs/develop/dat/build-integration-android/),
[project registration](https://wearables.developer.meta.com/docs/develop/dat/manage-projects/), and
[release-channel](https://wearables.developer.meta.com/docs/develop/dat/set-up-release-channels)
guides for the current Developer Center workflow.

Developer Mode builds that intentionally use Meta's placeholder DAT credentials follow the
development registration path instead. For that local development path, set both placeholder
credentials to `0` in the gitignored local properties or equivalent environment variables:

```properties
mwdat_application_id=0
mwdat_client_token=0
```

Developer Mode is not a substitute for verifying the registered certificate and release-channel
configuration of a release APK.

Do not commit real application IDs, client tokens, certificate digests, keystore paths, or keystore
passwords. Keep them in the gitignored local files or environment variables described above.

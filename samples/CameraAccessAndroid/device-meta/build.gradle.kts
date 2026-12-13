/*
 * :device-meta — capture provider for Meta glasses (Meta Wearables Device Access Toolkit).
 *
 * The only module that depends on the Meta SDK. It implements the vendor-neutral capture API
 * from :core (CaptureProvider / CaptureSession) and registers MetaCaptureProviderFactory under
 * META-INF/services, so :app discovers it with ServiceLoader and never imports com.meta.wearable.
 */

plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.jetbrains.kotlin.android)
}

android {
  namespace = "io.egoflow.app.device.meta"
  compileSdk = 35
  resourcePrefix = "meta_"

  defaultConfig {
    minSdk = 31
  }

  // JVM 11 like :app: the DAT SDK's inline functions (DatResult.onSuccess/onFailure) are built
  // for JVM 11 and cannot be inlined into 1.8 bytecode.
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  kotlinOptions { jvmTarget = "11" }
}

dependencies {
  implementation(project(":core"))
  implementation(libs.mwdat.core)
  implementation(libs.mwdat.camera)
  // ActivityResultRegistryOwner, for the DAT camera-permission request.
  implementation(libs.androidx.activity)
  // EXIF orientation of HEIC photos from the glasses.
  implementation(libs.androidx.exifinterface)

  testImplementation("junit:junit:4.13.2")
}

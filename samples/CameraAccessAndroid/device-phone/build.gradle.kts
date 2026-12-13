/*
 * :device-phone — capture provider for the phone's own back camera (CameraX).
 *
 * Implements the vendor-neutral capture API from :core and registers
 * PhoneCaptureProviderFactory under META-INF/services, so :app discovers it with ServiceLoader.
 */

plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.jetbrains.kotlin.android)
}

android {
  namespace = "io.egoflow.app.device.phone"
  compileSdk = 35
  resourcePrefix = "phone_"

  defaultConfig {
    minSdk = 31
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
  }
  kotlinOptions { jvmTarget = "1.8" }
}

dependencies {
  implementation(project(":core"))
  implementation(libs.camerax.core)
  implementation(libs.camerax.camera2)
  implementation(libs.camerax.lifecycle)
  // The camera is bound to the process lifecycle, not to a screen, so it survives Activity
  // recreation and stops when the app leaves the foreground, as before.
  implementation(libs.lifecycle.process)

  testImplementation("junit:junit:4.13.2")
}

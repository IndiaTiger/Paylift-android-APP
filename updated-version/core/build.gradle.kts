plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
}

// Code shared by the passenger app (:app) and the driver app (:driver): API client, session
// storage, map renderers and push messaging. It holds no configuration; each app passes its own.
android {
  namespace = "com.example.shared"
  compileSdk { version = release(36) { minorApiLevel = 1 } }
  defaultConfig {
    minSdk = 24
    consumerProguardFiles("consumer-rules.pro")
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures { compose = true }
}

dependencies {
  api(libs.converter.moshi)
  api(libs.moshi.kotlin)
  api(libs.okhttp)
  api(libs.retrofit)
  api(libs.kotlinx.coroutines.android)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.firebase.messaging)
  implementation(libs.maplibre)
  implementation(libs.play.services.maps)
  "ksp"(libs.moshi.kotlin.codegen)
  testImplementation(libs.junit)
  testImplementation(libs.mockwebserver)
}

tasks.withType<Test>().configureEach { maxHeapSize = "768m" }

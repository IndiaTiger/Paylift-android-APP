import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
}

// Same rules as :app. Only the keys read below reach the APK, so they must be PUBLIC values.
fun loadProps(name: String) = Properties().apply {
  val f = rootProject.file(name)
  if (f.exists()) f.inputStream().use { load(it) }
}

val sources = listOf("local.properties", ".env", ".env.example").map { loadProps(it) }

fun configValue(key: String): String =
  (System.getenv(key) ?: sources.firstNotNullOfOrNull { it.getProperty(key) } ?: "").trim()

fun String.quoted(): String = "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
  namespace = "com.example.driver"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.paylift.rhwe.driver"
    minSdk = 24
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"
    manifestPlaceholders["MAPS_API_KEY"] = configValue("MAPS_API_KEY")
    listOf(
      "BACKEND_BASE_URL", "MAPS_API_KEY", "MAP_PROVIDER", "MAP_STYLE_URL",
      "DRIVER_FIREBASE_APP_ID", "FIREBASE_API_KEY", "FIREBASE_PROJECT_ID", "FIREBASE_SENDER_ID",
    ).forEach { buildConfigField("String", it, configValue(it).quoted()) }
  }

  signingConfigs {
    val keystorePath = System.getenv("KEYSTORE_PATH")
    if (!keystorePath.isNullOrBlank()) {
      create("release") {
        storeFile = file(keystorePath)
        storePassword = System.getenv("STORE_PASSWORD")
        keyAlias = System.getenv("KEY_ALIAS") ?: "upload"
        keyPassword = System.getenv("KEY_PASSWORD")
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
      signingConfigs.findByName("release")?.let { signingConfig = it }
      buildConfigField("String", "DEV_BACKEND_BASE_URL", "\"\"")
    }
    debug {
      buildConfigField("String", "DEV_BACKEND_BASE_URL", configValue("DEV_BACKEND_BASE_URL").ifEmpty { "http://10.0.2.2:8080/" }.quoted())
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  lint { abortOnError = true }
}

val verifyReleaseConfig by tasks.registering {
  val backend = configValue("BACKEND_BASE_URL")
  val style = configValue("MAP_STYLE_URL")
  doLast {
    require(backend.isEmpty() || backend.startsWith("https://")) { "BACKEND_BASE_URL must use https:// for release builds." }
    require(style.isEmpty() || style.startsWith("https://")) { "MAP_STYLE_URL must use https://." }
  }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(verifyReleaseConfig) }

dependencies {
  implementation(project(":core"))
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.kotlinx.coroutines.android)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.mockwebserver)
  testImplementation(libs.robolectric)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

tasks.withType<Test>().configureEach {
  maxParallelForks = 1
  maxHeapSize = "1536m"
}

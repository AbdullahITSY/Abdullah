import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

android {
  namespace = "com.misterdownloadmanager.android"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "idm.internet.download.manager"
    minSdk = 26
    targetSdk = 36
    versionCode = 14
    versionName = "0.9.9"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    ndk {
      abiFilters.clear()
      abiFilters += listOf("arm64-v8a")
    }

    val sdkDirPath = System.getenv("ANDROID_SDK_ROOT") ?: System.getenv("ANDROID_HOME")
    val hasNdkAndCmake = sdkDirPath != null &&
      file("$sdkDirPath/ndk").let { it.exists() && !it.listFiles().isNullOrEmpty() } &&
      file("$sdkDirPath/cmake").let { it.exists() && !it.listFiles().isNullOrEmpty() }
    if (hasNdkAndCmake) {
      externalNativeBuild {
        cmake {
          cppFlags += listOf("-std=c++17", "-O3")
          abiFilters += listOf("arm64-v8a")
        }
      }
    }

    buildConfigField("String", "GOOGLE_OAUTH_CLIENT_ID", "\"\"")
    buildConfigField("String", "FACEBOOK_APP_ID", "\"\"")
    buildConfigField("String", "INSTAGRAM_APP_ID", "\"\"")
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isDebuggable = false
      isCrunchPngs = true
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  val rootSdkDir = System.getenv("ANDROID_SDK_ROOT") ?: System.getenv("ANDROID_HOME")
  val nativeToolchainReady = rootSdkDir != null &&
    file("$rootSdkDir/ndk").let { it.exists() && !it.listFiles().isNullOrEmpty() } &&
    file("$rootSdkDir/cmake").let { it.exists() && !it.listFiles().isNullOrEmpty() }
  if (nativeToolchainReady) {
    externalNativeBuild {
      cmake {
        path = file("src/main/cpp/CMakeLists.txt")
        version = "3.22.1"
      }
    }
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
  androidResources {
    localeFilters += listOf("en", "ar")
  }
  packaging {
    jniLibs {
      useLegacyPackaging = true
      keepDebugSymbols += "**/*.zip.so"
    }
    resources {
      excludes += setOf(
        "META-INF/LICENSE*",
        "META-INF/NOTICE*",
        "META-INF/AL2.0",
        "META-INF/LGPL2.1",
        "META-INF/*.version",
        "META-INF/*.kotlin_module",
        "META-INF/androidx/**/LICENSE.txt",
        "META-INF/com/android/build/gradle/app-metadata.properties",
        "DebugProbesKt.bin",
        "kotlin/**/*.kotlin_builtins",
        "**/*.proto",
      )
    }
  }
}

// Strip proven non-runtime dev/test files (static .a archives, CPython _test*.so, C headers, docs)
// inside youtubedl-android's arm64 zip.so bundles while keeping all runtime binaries and codecs intact.
// Safe for YoutubeDL.initPython() and FFmpeg.initFFmpeg(), which key off archive byte length only.
tasks.matching { it.name == "mergeReleaseNativeLibs" }.configureEach {
  doLast {
    val dropExact = setOf(
      "usr/lib/quickjs/libquickjs.a",
      "usr/lib/libOpenCL.a",
      "usr/lib/python3.12/email/architecture.rst",
    )
    outputs.files.files.forEach { outDir ->
      listOf("lib/arm64-v8a/libpython.zip.so", "lib/arm64-v8a/libffmpeg.zip.so").forEach { rel ->
        val archive = File(outDir, rel)
        if (!archive.isFile) return@forEach
        val tmp = File(archive.parentFile, "${archive.name}.slim")
        var dropped = 0
        ZipFile(archive).use { zf ->
          ZipOutputStream(BufferedOutputStream(FileOutputStream(tmp))).use { zos ->
            zos.setLevel(Deflater.BEST_COMPRESSION)
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
              val entry = entries.nextElement()
              val name = entry.name
              val isTestDyn = name.startsWith("usr/lib/python3.12/lib-dynload/_test") ||
                name == "usr/lib/python3.12/lib-dynload/_ctypes_test.cpython-312.so"
              val isHeader = name.startsWith("usr/lib/glib-2.0/include/")
              if (name in dropExact || isTestDyn || isHeader) {
                dropped++
                continue
              }
              val outEntry = ZipEntry(name).apply {
                time = entry.time
              }
              zos.putNextEntry(outEntry)
              if (!entry.isDirectory) {
                zf.getInputStream(entry).use { it.copyTo(zos) }
              }
              zos.closeEntry()
            }
          }
        }
        if (dropped > 0 && tmp.isFile && tmp.length() in 1 until archive.length()) {
          val oldBytes = archive.length()
          if (archive.delete() && tmp.renameTo(archive)) {
            logger.lifecycle("Slimmed ${archive.name}: removed $dropped non-runtime entries ($oldBytes -> ${archive.length()} bytes)")
          } else {
            tmp.delete()
          }
        } else {
          tmp.delete()
        }
      }
    }
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  // implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.appcompat)
  implementation(libs.androidx.webkit)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  // implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  // implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  // implementation(libs.coil.compose)
  // implementation(libs.converter.moshi)
  // implementation(libs.firebase.ai)
  // implementation(libs.firebase.appcheck.recaptcha)
  // implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  // implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation(libs.youtubedl.android.library)
  implementation(libs.youtubedl.android.ffmpeg)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.exoplayer.hls)
  implementation(libs.androidx.media3.ui)
  implementation(libs.androidx.media3.session)
  implementation(libs.androidx.media3.common)
  implementation(libs.zxing.core)
  implementation(libs.libtorrent4j)
  implementation(libs.libtorrent4j.arm64)
  implementation(libs.androidx.browser)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
}

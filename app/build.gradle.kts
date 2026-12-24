import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// ---------------------------------------------------------------------------
// Kredensial lisensi ADAS (milik kamera F-Vision user) dibaca dari
// <root>/license.properties — file ini TIDAK boleh di-commit / dibagikan.
// Lihat license.properties.example untuk format.
// ---------------------------------------------------------------------------
val licenseProps = Properties().apply {
    val f = rootProject.file("license.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun licenseValue(key: String): String {
    val raw = licenseProps.getProperty(key, "").trim()
    // Escape untuk literal Java di BuildConfig
    return "\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

// ---------------------------------------------------------------------------
// Kunci tanda tangan rilis (v1.8.1). Dibaca dari file properti di LUAR repo:
// env LAJUR_KEYSTORE_PROPERTIES, atau <root>/keystore.properties (gitignored).
// Isi: storeFile, storePassword, keyAlias, keyPassword. Tanpa file ini build
// rilis memakai kunci debug (repo publik & CI tetap bisa build).
// ---------------------------------------------------------------------------
val signingProps: Properties? = run {
    val path = System.getenv("LAJUR_KEYSTORE_PROPERTIES")
    val f = if (!path.isNullOrBlank()) file(path) else rootProject.file("keystore.properties")
    if (f.exists()) Properties().apply { f.inputStream().use { load(it) } } else null
}

android {
    namespace = "com.customadas"
    compileSdk = 34
    // NDK untuk native-bridge (NEON YUV->RGB, Fase 2). Versi = default AGP 8.2.
    ndkVersion = "25.1.8937393"

    defaultConfig {
        applicationId = "com.customadas.teslakw"
        minSdk = 26
        // targetSdk 29 = sengaja: perlu akses file mentah ke USB-storage
        // (VSFILE kamera F-Vision) lewat legacy external storage, sama seperti
        // F-Vision asli (targetSdk 26). APK ini sideload, bukan Play Store.
        targetSdk = 29
        versionCode = 26
        versionName = "1.10.0"
        // Uji instrumentasi (flavor phone: layar Android Auto di emulator, workflow aa-test.yml)
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"


        externalNativeBuild {
            cmake {
                // STL none: native-bridge murni C-style, tidak bergantung libc++_shared
                // (yang juga dibawa OpenCV) dan tidak bentrok dengan libstdc++ vendor.
                arguments += listOf("-DANDROID_STL=none", "-DANDROID_ARM_NEON=TRUE")
            }
        }

        buildConfigField("String", "ADAS_DEVICE_CODE", licenseValue("adas.deviceCode"))
        buildConfigField("String", "ADAS_SECRET_KEY", licenseValue("adas.secretKey"))
        buildConfigField("String", "ADAS_UUID", licenseValue("adas.uuid"))
    }

    signingConfigs {
        if (signingProps != null) {
            create("release") {
                storeFile = file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    // ADAS Mobile: dua target dari satu kode.
    //  - headunit: Lajur asli untuk head unit + dashcam F-Vision (32-bit saja, ID paket lama, aturan AGENTS.md §2.1).
    //  - phone   : HP Android di dasbor + Android Auto. Tanpa pustaka vendor (lajur dari LaneDetector sendiri),
    //              arm64-v8a + armeabi-v7a, ID paket sendiri sehingga bisa terpasang berdampingan dengan Lajur.
    flavorDimensions += "target"
    productFlavors {
        create("headunit") {
            dimension = "target"
            isDefault = true
            ndk {
                // HANYA 32-bit! TS10s = Unisoc UIS7862 + library F-Vision hanya armeabi-v7a
                abiFilters += listOf("armeabi-v7a")
            }
            buildConfigField("boolean", "PHONE", "false")
            // Nama yang dilihat pengemudi (sama dengan @string/app_name flavor ini)
            buildConfigField("String", "APP_NAME", "\"Lajur\"")
            buildConfigField("int", "UPDATE_BUILD", "0")
            buildConfigField("String", "UPDATE_REPO", "\"\"")
        }
        create("phone") {
            dimension = "target"
            applicationId = "com.adasmobile.app"
            versionNameSuffix = "-phone"
            // Tiap build CI naik (ADAS_BUILD_NUMBER = nomor run) → APK baru selalu bisa dipasang di atas yang lama.
            versionCode = 1000 + (System.getenv("ADAS_BUILD_NUMBER")?.toIntOrNull() ?: 0)
            // Sumber tombol "Cek update" (rilis GitHub publik, tag phone-N)
            buildConfigField("String", "UPDATE_REPO", "\"pangageng/adas-mobile-releases\"")
            buildConfigField("int", "UPDATE_BUILD", (System.getenv("ADAS_BUILD_NUMBER")?.toIntOrNull() ?: 0).toString())
            ndk {
                // HP modern banyak yang hanya 64-bit; v7a untuk HP lama
                abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            }
            buildConfigField("boolean", "PHONE", "true")
            buildConfigField("String", "APP_NAME", "\"ADAS Mobile\"")
        }
    }

    lint {
        // targetSdk 29 wajib (akses USB-storage mentah dashcam, lihat defaultConfig); APK sideload,
        // bukan Google Play. Hanya aturan Play ini yang dimatikan; pemeriksaan lint lain tetap jalan.
        disable += "ExpiredTargetSdkVersion"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Kunci rilis bila tersedia (lihat signingProps), selain itu kunci debug.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = false
            // ADAS Mobile: CI menandatangani APK debug dengan kunci tetap (secret) → update tanpa uninstall.
            // Tanpa kunci itu (build lokal) tetap kunci debug biasa.
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.10"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    androidResources {
        // Model TFLite & file .dat ADAS tidak boleh dikompres (dibaca via mmap/stream)
        noCompress += listOf("tflite", "dat")
    }

    packaging {
        jniLibs {
            // Library vendor lama (NDK r16/r20) — ekstrak ke disk agar dlopen aman
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")

    implementation(platform("androidx.compose:compose-bom:2024.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    // TensorFlow Lite (armeabi-v7a tersedia di AAR resmi)
    implementation("org.tensorflow:tensorflow-lite:2.14.0")
    implementation("org.tensorflow:tensorflow-lite-gpu:2.14.0")
    implementation("org.tensorflow:tensorflow-lite-gpu-api:2.14.0")

    // OpenCV (Fase 2): kalibrasi papan catur. AAR resmi Maven Central; abiFilters menyaring ke armeabi-v7a.
    implementation("org.opencv:opencv:4.9.0")

    // v0.9: panel peta OSM (Java murni, tanpa native -> aman untuk armeabi-v7a)
    implementation("org.osmdroid:osmdroid-android:6.1.18")

    // Android Auto (Car App Library, kategori navigasi) — hanya build HP
    "phoneImplementation"("androidx.car.app:app:1.7.0")
    "phoneImplementation"("androidx.car.app:app-projected:1.7.0")

    testImplementation("junit:junit:4.13.2")
    // Uji layar Android Auto di emulator (src/androidTestPhone, workflow aa-test.yml)
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test:rules:1.5.0")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.2.0")
    "androidTestPhoneImplementation"("androidx.car.app:app-testing:1.7.0")
    // org.json asli untuk unit test (android.jar hanya berisi stub)
    testImplementation("org.json:json:20231013")
}

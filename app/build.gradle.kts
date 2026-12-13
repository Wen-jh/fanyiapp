import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val subtitlePreview = providers.gradleProperty("subtitlePreview").map(String::toBoolean).orElse(false)

android {
    namespace = "com.wenjh.fanyiapp"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.wenjh.fanyiapp"
        minSdk = 29
        targetSdk = 36
        versionCode = 5
        versionName = "2.0.0"
        manifestPlaceholders["appLabel"] = "@string/app_name"

        vectorDrawables {
            useSupportLibrary = true
        }
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            if (subtitlePreview.get()) {
                applicationIdSuffix = ".subtitlepreview"
                versionNameSuffix = "-subtitle"
                manifestPlaceholders["appLabel"] = "灵译·字幕测试"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    androidResources {
        noCompress += listOf("gguf", "bin", "model", "txt", "fst")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
    implementation("com.google.mlkit:text-recognition-korean:16.0.1")
    implementation("com.google.mlkit:text-recognition-devanagari:16.0.1")
    implementation("com.alphacephei:vosk-android:0.3.75")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("net.sf.kxml:kxml2:2.3.0")
    testImplementation("org.json:json:20240303")
}

// A debug APK missing the model can install successfully but never translate.
val verifyOfflineAssets by tasks.registering {
    val assets = layout.projectDirectory.dir("src/main/assets")
    val model = assets.file("hy_mt/Hy-MT1.5-1.8B-1.25bit.gguf").asFile
    val checksum = assets.file("hy_mt.sha256").asFile
    inputs.files(model, checksum)
    doLast {
        check(model.isFile) { "Missing Hy-MT model. Run bash scripts/prepare-model.sh first." }
        val digest = MessageDigest.getInstance("SHA-256")
        model.inputStream().buffered().use { input ->
            val buf = ByteArray(262144)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        check(digest.digest().joinToString("") { "%02x".format(it) } == checksum.readText().trim()) {
            "Hy-MT checksum mismatch. Run bash scripts/prepare-model.sh again."
        }
        check(assets.file("model-ja-small/am/final.mdl").asFile.length() > 0) { "Missing Japanese ASR model" }
    }
}
tasks.matching { it.name == "packageDebug" || it.name == "packageRelease" }.configureEach {
    dependsOn(verifyOfflineAssets)
}

// Robolectric 4.14.1 runs UI tests on API 34 and reads API 35 framework resources.
// Resolve each version separately so Gradle won't evict the older one. Keep the
// jars in the Gradle cache instead of hitting repo1.maven.org inside every test.
val robolectricSdkDir = layout.buildDirectory.dir("robolectric-sdks")
val robolectricSdks = listOf("14-robolectric-10818077-i7", "15-robolectric-12650502-i7").map { version ->
    configurations.detachedConfiguration(
        dependencies.create("org.robolectric:android-all-instrumented:$version")
    ).apply { isTransitive = false }
}
val prepareRobolectricSdks by tasks.registering(Sync::class) {
    from(robolectricSdks)
    into(robolectricSdkDir)
}
tasks.withType<Test>().configureEach {
    dependsOn(prepareRobolectricSdks)
    systemProperty("robolectric.dependency.dir", robolectricSdkDir.get().asFile.absolutePath)
}

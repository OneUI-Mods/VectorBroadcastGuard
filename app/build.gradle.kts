plugins {
    id("com.android.application")
}

android {
    namespace = "net.ryuya_dev.vectorbroadcastguard"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "net.ryuya_dev.vectorbroadcastguard"
        minSdk = 37
        targetSdk = 37
        versionCode = 24
        versionName = "0.2.19"
        ndk {
            // 実機 Galaxy (64bit arm64-v8a) 専用のため libdexkit.so 等の不要 ABI を除外
            abiFilters += "arm64-v8a"
        }
    }

    buildFeatures { buildConfig = true }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            vcsInfo { include = false }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            // Xposed/Vector ロードおよび 16KiB アライメント維持のため非圧縮 STORED 配置を維持
            useLegacyPackaging = false
        }
        resources {
            // libxposed メタデータ (META-INF/xposed/**) と assets/** 以外の不要メタデータを除外
            excludes += listOf(
                "DebugProbesKt.bin",
                "kotlin/**",
                "META-INF/*.version",
                "META-INF/androidx/**",
                "META-INF/services/kotlinx.*",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/DEPENDENCIES",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/*.kotlin_module",
                "kotlin-tooling-metadata.json",
                "META-INF/com/android/build/gradle/app-metadata.properties",
            )
        }
    }
}

tasks.withType<Test>().configureEach {
    // ライセンス本文や一覧だけを変更した場合も、収録内容を再検証する。
    inputs.dir("src/main/assets/legal")
    inputs.files(rootProject.file("LICENSE"), rootProject.file("THIRD_PARTY_NOTICES.md"))
}

dependencies {
    compileOnly(project(":hidden-api"))
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")
    implementation("dev.ryuya.xposedkit:xposed-runtime-kit:0.2.2")
    implementation("org.luckypray:dexkit:2.3.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("io.github.libxposed:api:102.0.0")
}

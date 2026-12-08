plugins {
    id("com.android.application") version "9.5.1"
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
        versionCode = 17
        versionName = "0.2.12"
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    compileOnly(project(":hidden-api"))
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")
    implementation("org.luckypray:dexkit:2.3.0")
    testImplementation("junit:junit:4.13.2")
}

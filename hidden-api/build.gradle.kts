import java.io.File

plugins { id("java-library") }

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

val sdk = providers.environmentVariable("ANDROID_HOME")
    .orElse(providers.environmentVariable("ANDROID_SDK_ROOT"))
    .orElse(layout.file(providers.provider {
        File(System.getProperty("user.home"), "Library/Android/sdk")
    }).map { it.asFile.path })

dependencies {
    compileOnly(files(sdk.map { "$it/platforms/android-37.0/android.jar" }))
}

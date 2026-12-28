buildscript { dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.10") } }
plugins {
    id("com.android.application") version "9.3.1"
}

android {
    namespace = "cn.fuxi"
    compileSdk = 36
    buildToolsVersion = "36.1.0"
    ndkVersion = "28.0.13004108"
    defaultConfig {
        applicationId = "cn.fuxi"
        minSdk = 23
        targetSdk = 36
        versionCode = 148
        versionName = "0.2.0-alpha.34-glass.4"
        ndk { abiFilters += providers.gradleProperty("buildABI").orElse("arm64-v8a").get().split(",") }
        externalNativeBuild.cmake { arguments += "-DANDROID_STL=c++_shared" }
    }
    externalNativeBuild.cmake {
        path = file("src/main/cpp/CMakeLists.txt")
        version = "3.31.6"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging.jniLibs.useLegacyPackaging = true
}

dependencies {
    implementation("androidx.javascriptengine:javascriptengine:1.0.0")
    implementation("androidx.collection:collection:1.5.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.11.0")
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
}
configurations.configureEach { exclude(group = "androidx.profileinstaller", module = "profileinstaller") }

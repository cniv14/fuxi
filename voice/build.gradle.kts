buildscript { dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.10") } }
plugins { id("com.android.application") version "9.3.1" }
val assetsDir=file(providers.gradleProperty("voiceDir").get())
android {
    namespace="cn.fuxi.voice"
    compileSdk=36
    buildToolsVersion="36.1.0"
    defaultConfig {
        applicationId="cn.fuxi.voice"
        minSdk=23
        targetSdk=36
        versionCode=2
        versionName="1.1"
        ndk { abiFilters += "arm64-v8a" }
    }
    sourceSets.getByName("main").assets.srcDir(assetsDir.resolve("assets"))
    packaging.jniLibs.useLegacyPackaging=true
}
dependencies {
    implementation(files(assetsDir.resolve("vosk-android-0.3.75.aar"),assetsDir.resolve("jna-5.18.1.aar")))
}

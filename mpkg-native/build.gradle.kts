buildscript { dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.10") } }
plugins { id("com.android.application") version "9.3.1" }
android {
    namespace = "cn.fuxi.mpkg"
    compileSdk = 36
    buildToolsVersion = "36.1.0"
    defaultConfig {
        applicationId = "cn.fuxi.mpkg"
        minSdk = 26
        targetSdk = 36
        versionCode = 5
        versionName = "1.4-native"
    }
}


dependencies {
    implementation("androidx.collection:collection:1.5.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.11.0")
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
}
configurations.configureEach { exclude(group = "androidx.profileinstaller", module = "profileinstaller") }

android.buildTypes.getByName("debug") { applicationIdSuffix = ".qa" }
android.packaging.jniLibs.useLegacyPackaging = true
android.packaging.jniLibs.keepDebugSymbols.add("**/libscenejni.so")
val engineInputs = tasks.register<Sync>("prepareSceneEngine") {
    val source = rootProject.file(providers.gradleProperty("sceneApk").get())
    from(zipTree(source)) {
        include("lib/arm64-v8a/libscenejni.so", "assets/shaders/**", "assets/fonts/**",
            "assets/scripts/**", "assets/materials/**", "assets/locale/**", "assets/models/**")
    }
    into(layout.buildDirectory.dir("sceneInputs"))
}
android.sourceSets.getByName("main") {
    assets.srcDir(layout.buildDirectory.dir("sceneInputs/assets").get().asFile)
    jniLibs.srcDir(layout.buildDirectory.dir("sceneInputs/lib").get().asFile)
}
tasks.named("preBuild") { dependsOn(engineInputs) }

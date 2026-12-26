buildscript { dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.10") } }
plugins { id("com.android.application") version "9.3.1" }
android {
    namespace = "cn.fuxi.mpkg"
    compileSdk = 36
    buildToolsVersion = "36.1.0"
    defaultConfig {
        applicationId = "cn.fuxi.mpkg"
        minSdk = 23
        targetSdk = 36
        versionCode = 2
        versionName = "1.1"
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

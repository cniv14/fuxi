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
        versionCode = 177
        versionName = "0.2.0beta9.13"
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

// Keep the existing release task and signing workflow. -Plite builds an update-only APK.
val updateOnly = providers.gradleProperty("lite").isPresent
android.buildFeatures.buildConfig = true
android.defaultConfig.buildConfigField("boolean", "UPDATE_ONLY", updateOnly.toString())
if (!updateOnly) {
    // Keep the original training fixtures in source control, outside the APK.
    val noWeights = layout.buildDirectory.dir("dictionary-resources")
    val prepareDictionaries by tasks.registering(Sync::class) {
        from(layout.projectDirectory.dir("src/main/res"))
        exclude("raw/fuxi_student.bin","raw/fuxi_rank.bin","raw/fuxi_next.bin","raw/fuxi_next_large.bin")
        into(noWeights)
    }
    android.sourceSets["main"].res.setSrcDirs(listOf(noWeights))
    tasks.named("preBuild").configure { dependsOn(prepareDictionaries) }
}
if (updateOnly) {
    val base = layout.projectDirectory.dir("src/main")
    val tree = layout.buildDirectory.dir("lite-resources")
    val prepareLite by tasks.registering(Sync::class) {
        into(tree)
        from(base.dir("res")) {
            into("res")
            exclude("raw/*.bin","raw/*.tsv","raw/*.fxd")
        }
        from(base.dir("assets/palette")) { into("assets/palette") }
        from(base.dir("assets/defaultpack")) { into("assets/defaultpack") }
        val ids = base.dir("res/raw").asFile.listFiles()!!.filter { it.extension in listOf("tsv","fxd") }.map { it.name }
        inputs.property("rawNames",ids.sorted())
        doLast {
            // Preserve R.raw symbols, but never duplicate a model or dictionary.
            val raw = destinationDir.resolve("res/raw").apply { mkdirs() }
            ids.forEach { raw.resolve(it).writeText("Lite") }
        }
    }
    android.sourceSets["main"].apply {
        res.setSrcDirs(listOf(tree.map { it.dir("res") }))
        assets.setSrcDirs(listOf(tree.map { it.dir("assets") }))
    }
    tasks.named("preBuild").configure { dependsOn(prepareLite) }
}

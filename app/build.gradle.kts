plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
val currentInfo = groovy.json.JsonSlurper().parse(rootProject.file("new/version.json")) as Map<*, *>
val previousInfo = groovy.json.JsonSlurper().parse(rootProject.file("old/version.json")) as Map<*, *>
val previousSources = layout.buildDirectory.dir("generated/previous/java")
val previousManifest = layout.buildDirectory.file("generated/previous/AndroidManifest.xml")
val generatePreviousVersion by tasks.registering {
    inputs.dir(rootProject.file("old"))
    inputs.file("src/main/AndroidManifest.xml")
    outputs.dir(previousSources)
    outputs.file(previousManifest)
    doLast {
        val target = previousSources.get().asFile
        target.deleteRecursively()
        target.mkdirs()
        rootProject.file("old").walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { source ->
            var text = source.readText().replace("package jp.muya.xsaver", "package jp.muya.xsaver.legacy")
            if (source.name == "MainActivity.kt") {
                text = text.replace("package jp.muya.xsaver.legacy", "package jp.muya.xsaver.legacy\n\nimport jp.muya.xsaver.VersionSwitcher\nimport jp.muya.xsaver.BuildConfig", true)
                    .replace("VersionSwitcher.CURRENT", "VersionSwitcher.PREVIOUS")
                    .replace("startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(remote.url)))", "jp.muya.xsaver.UpdateActivity.open(this)")
                    .replace("更新ページを開く", "更新する")
                    .replace("text(\"v\${BuildConfig.VERSION_NAME}\", 12f)", "text(\"v\${VersionSwitcher.PREVIOUS}\", 12f)")
                // Apply the same private-account entry policy to the previous screen.
                text = text.replace("MediaLink.sites.forEach { site ->", "MediaLink.sites.filterNot { it.id == \"pornhub\" }.forEach { site ->")
                if (!text.contains("AdvancedSettingsActivity.addEntry")) {
                    text = text.replace("        body.addView(text(\"アプリ本体：", "        jp.muya.xsaver.AdvancedSettingsActivity.addEntry(body, this)\n        body.addView(text(\"アプリ本体：")
                } else {
                    text = text.replace("        AdvancedSettingsActivity.addEntry", "        jp.muya.xsaver.AdvancedSettingsActivity.addEntry")
                }
                if (!text.contains("VersionSwitcher.addTo")) {
                    text = text.replace("        root.addView(text(\"X保存\", 30f)",
                        "        VersionSwitcher.addTo(root, this, VersionSwitcher.PREVIOUS)\n        root.addView(text(\"X保存\", 30f)")
                }
            }
            // The legacy screen shares the encrypted store, but manages X accounts only.
            if (source.name == "AccountStore.kt" && !text.contains("val service: String")) {
                text = """
                    package jp.muya.xsaver.legacy
                    import android.content.Context
                    data class SavedAccount(val id: String, val label: String, val cookies: String)
                    class AccountStore(context: Context) {
                        private val store = jp.muya.xsaver.AccountStore(context)
                        fun list() = store.list().filter { it.service == "x" }.map { SavedAccount(it.id, it.label, it.cookies) }
                        fun save(label: String, cookies: String, existingId: String? = null) = store.save(label, cookies, existingId, "x")
                        fun remove(id: String) { if (list().any { it.id == id }) store.remove(id) }
                    }
                """.trimIndent()
            }
            text = text.replace(" · 仲間六夜 feat. ChatGPT", "")
                .replace("EngineGate.lock", "jp.muya.xsaver.EngineGate.lock")
            target.resolve(source.name).writeText(text)
        }
        var manifest = file("src/main/AndroidManifest.xml").readText()
        if (rootProject.file("old/LoginActivity.kt").exists()) {
            manifest = manifest.replace("        <service android:name=\".DownloadService\"",
                "        <activity android:name=\".legacy.LoginActivity\" android:exported=\"false\" android:process=\":login\" android:windowSoftInputMode=\"adjustResize\" />\n        <service android:name=\".DownloadService\"")
        }
        previousManifest.get().asFile.apply { parentFile.mkdirs(); writeText(manifest) }
    }
}
val prepareSpankBangRuntime by tasks.registering(Exec::class) {
    commandLine("python3", rootProject.file("scripts/prepare_spankbang_runtime.py").absolutePath)
}
tasks.named("preBuild").configure { dependsOn(generatePreviousVersion, prepareSpankBangRuntime) }
android {
    namespace = "jp.muya.xsaver"
    compileSdk = 35
    defaultConfig {
        applicationId = "jp.muya.xsaver"
        minSdk = 29
        targetSdk = 35
        versionCode = (currentInfo["versionCode"] as Number).toInt()
        versionName = currentInfo["version"].toString()
        buildConfigField("String", "PREVIOUS_VERSION", "\"${previousInfo["version"]}\"")
        ndk { abiFilters += (System.getenv("APP_RUNTIME_ABI") ?: "arm64-v8a") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        create("persistent") {
            val signingPath = System.getenv("APP_SIGNING_STORE")
            if (!signingPath.isNullOrBlank()) {
                storeFile = file(signingPath)
                storePassword = System.getenv("APP_SIGNING_PASSWORD")
                keyAlias = "app"
                keyPassword = System.getenv("APP_SIGNING_PASSWORD")
            }
        }
    }
    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("persistent")
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    sourceSets["main"].java.setSrcDirs(listOf("../shell", "../new", previousSources))
    sourceSets["main"].manifest.srcFile(previousManifest)
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("generated/spankbang/jniLibs"))
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/spankbang/assets"))
    packaging { jniLibs.useLegacyPackaging = true }
}
dependencies {
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-transformer:1.5.1")
    implementation("androidx.media3:media3-effect:1.5.1")
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

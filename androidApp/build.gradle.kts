import java.util.Properties

plugins {
    id("com.android.application") version "9.5.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
}

val androidClientId = providers.gradleProperty("LYNK_GOOGLE_CLIENT_ID").orNull
    ?: rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { stream ->
        Properties().apply { load(stream) }.getProperty("LYNK_GOOGLE_CLIENT_ID")
    }
val googleEnabled = !androidClientId.isNullOrBlank()
require(!googleEnabled || androidClientId!!.trim().matches(Regex("[a-zA-Z0-9-]+[.]apps[.]googleusercontent[.]com"))) {
    "LYNK_GOOGLE_CLIENT_ID must be an Android OAuth client ID"
}
val googleClientId = androidClientId.orEmpty().trim()
val googleRedirectScheme = if (googleEnabled) googleClientId.split('.').asReversed().joinToString(".")
    else "vn.lynk.music.oauth-disabled"

android {
    namespace = "vn.lynk.music"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "vn.lynk.music"
        minSdk = 28
        targetSdk = 35
        versionCode = 2
        versionName = "2.8.0-lynk.2"
        buildConfigField("String", "GOOGLE_CLIENT_ID", "\"$googleClientId\"")
        manifestPlaceholders["googleRedirectScheme"] = googleRedirectScheme
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets["main"].kotlin.srcDirs(
        "../core/service/kotlinYtmusicScraper/src/commonMain/kotlin",
        "../core/service/kotlinYtmusicScraper/src/androidMain/kotlin",
        "../core/service/lyricsService/src/main/kotlin",
        "../core/media/media3/src/main/java",
        "../composeApp/src/commonMain/kotlin",
    )
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    packaging.resources.excludes += setOf("META-INF/INDEX.LIST", "META-INF/DEPENDENCIES", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
}

kotlin.compilerOptions {
    optIn.add("kotlin.time.ExperimentalTime")
}

configurations.named("implementation") {
    exclude(group = "com.google.protobuf", module = "protobuf-java")
}

dependencies {
    implementation("com.github.TeamNewPipe:nanojson") {
        version { strictly("c7a6c1c08d16b6d5ecded34758e6415e07be2166") }
    }
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.media3:media3-session:1.6.1")
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.6.1")
    implementation("io.coil-kt.coil3:coil-compose:3.1.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:5.4.0")
    implementation("com.google.code.gson:gson:2.13.1")
    implementation("com.github.maxrave-dev:PipePipeExtractor:78e6f0d162")
    implementation("com.github.maxrave-dev:BravePipeExtractor:405cae1209")
    implementation("io.github.dokar3:quickjs-kt:1.1.3")
    implementation("io.ktor:ktor-client-okhttp:3.2.3")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}

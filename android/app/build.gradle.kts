import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing from the gitignored keystore.properties (storeFile, storePassword, keyAlias, keyPassword).
// Without it the release APK is unsigned.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
// Optional defaults for the setup screen from the gitignored server.properties (home_url, away_url, key, cf_client_id, cf_client_secret), so a
// personal build needs no typing. They are used ONLY when the build is started with -Pfeeds.personal=true, so an
// ordinary build (CI, a public release) never carries an address or the key, even if the file is lying around.
val personalBuild = providers.gradleProperty("feeds.personal").orNull == "true"
val serverProps = Properties().apply {
    val f = rootProject.file("server.properties")
    if (personalBuild && f.isFile) f.inputStream().use { load(it) }
}
fun serverValue(name: String): String =
    "\"" + (serverProps.getProperty(name) ?: "").trim().replace("\\", "\\\\").replace("\"", "\\\"") + "\""
val baseVersion = providers.gradleProperty("feeds.version").get()

android {
    namespace = "com.muthuraj.feeds"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.muthuraj.feeds"
        minSdk = 26
        targetSdk = 37
        versionCode = baseVersion.split('.').map { it.toInt() }
            .also { require(it.size == 3 && it[1] < 100 && it[2] < 1000) { "feeds.version must be a.b.c" } }
            .let { (a, b, c) -> a * 100000 + b * 1000 + c }
        versionName = baseVersion
        buildConfigField("String", "DEFAULT_HOME_URL", serverValue("home_url"))
        buildConfigField("String", "DEFAULT_AWAY_URL", serverValue("away_url"))
        buildConfigField("String", "DEFAULT_KEY", serverValue("key"))
        buildConfigField("String", "DEFAULT_CF_ID", serverValue("cf_client_id"))
        buildConfigField("String", "DEFAULT_CF_SECRET", serverValue("cf_client_secret"))
    }
    signingConfigs {
        if (keystoreProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            signingConfigs.findByName("release")?.let { signingConfig = it }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.compose.ui:ui:1.12.1")
    implementation("androidx.compose.foundation:foundation:1.12.1")
    implementation("androidx.compose.material3:material3:1.5.0-alpha15")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.browser:browser:1.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
}

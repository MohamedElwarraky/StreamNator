import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val omitDefaultXtream = providers.gradleProperty("omitDefaultXtream").orNull == "true"
val updateSigning = listOf(
    "NOVAIPTV_SIGNING_STORE", "NOVAIPTV_SIGNING_STORE_PASSWORD",
    "NOVAIPTV_SIGNING_KEY_ALIAS", "NOVAIPTV_SIGNING_KEY_PASSWORD"
).associateWith { providers.environmentVariable(it).orNull }
if (updateSigning.values.any { !it.isNullOrBlank() } && updateSigning.values.any { it.isNullOrBlank() }) {
    throw GradleException("Provide all four NOVAIPTV_SIGNING_* environment variables, or none.")
}

fun localString(key: String): String {
    val value = if (omitDefaultXtream && key.startsWith("default.xtream.")) ""
                else localProperties.getProperty(key, "").trim()
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

android {
    namespace = "com.streamnator.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.streamnator.app"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"

        buildConfigField("String", "DEFAULT_XTREAM_NAME", localString("default.xtream.name"))
        buildConfigField("String", "DEFAULT_XTREAM_HOST", localString("default.xtream.host"))
        buildConfigField("String", "DEFAULT_XTREAM_USER", localString("default.xtream.user"))
        buildConfigField("String", "DEFAULT_XTREAM_PASS", localString("default.xtream.pass"))
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        if (updateSigning.values.all { !it.isNullOrBlank() }) {
            create("externalUpdate") {
                storeFile = file(updateSigning.getValue("NOVAIPTV_SIGNING_STORE")!!)
                storePassword = updateSigning.getValue("NOVAIPTV_SIGNING_STORE_PASSWORD")
                keyAlias = updateSigning.getValue("NOVAIPTV_SIGNING_KEY_ALIAS")
                keyPassword = updateSigning.getValue("NOVAIPTV_SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("externalUpdate")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

}

dependencies {
    val media3Version = "1.3.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-exoplayer-hls:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-session:$media3Version")

    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-livedata-ktx:2.7.0")

    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.retrofit2:retrofit:2.9.0")
    implementation("com.squareup.retrofit2:converter-gson:2.9.0")
    implementation("com.google.code.gson:gson:2.10.1")

    implementation("io.coil-kt:coil:2.5.0")

    implementation("androidx.work:work-runtime-ktx:2.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.media:media:1.7.0")

    testImplementation("junit:junit:4.13.2")
}

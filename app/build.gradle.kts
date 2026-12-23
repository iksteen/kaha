plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

/** Increases with each version: 1.2.3-rc.1 is 1020301, rc.2 is 1020302, and 1.2.3 itself 1020399. */
fun code(version: String): Int {
    val parts = Regex("""(\d{1,3})\.(\d{1,2})\.(\d{1,2})(?:-rc\.([1-9]\d?))?""").matchEntire(version)?.groupValues
    requireNotNull(parts) { "version in gradle.properties: \"$version\" is not like 1.2.3 or 1.2.3-rc.1" }
    require(parts[4] != "99") { "99 is the release itself" }
    return ((parts[1].toInt() * 100 + parts[2].toInt()) * 100 + parts[3].toInt()) * 100 + (parts[4].toIntOrNull() ?: 99)
}

android {
    namespace = "org.thegraveyard.kaha"
    compileSdk = 37
    defaultConfig {
        applicationId = "org.thegraveyard.kaha"
        // The first that has to come with a FLAC decoder. Without one, originals play as silence.
        minSdk = 27
        targetSdk = 36
        versionName = project.version.toString()
        versionCode = code(project.version.toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    lint {
        // Most of ExoPlayer is "unstable" API. The version is pinned for it.
        disable += "UnsafeOptInUsageError"
        // It wants the launcher icon in mipmap-anydpi, where the resource compiler does not find it.
        disable += "ObsoleteSdkInt"
        warningsAsErrors = true
        // These answer differently from one day to the next, and a build must not.
        disable += listOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable", "OldTargetApi")
    }
}

kotlin { compilerOptions { allWarningsAsErrors = true } }

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    implementation(libs.room.paging)
    implementation(libs.paging.compose)
    ksp(libs.room.compiler)
    implementation(libs.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)
    implementation(libs.coroutines.guava)
    implementation(libs.coil.compose)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.okhttp.mockwebserver)
}

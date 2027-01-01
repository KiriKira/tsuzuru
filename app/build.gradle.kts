plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/** The next release. A tag v0.1.0 builds exactly this; anything else is a preview of it. */
val version = "0.1.0"
val ci = System.getenv("GITHUB_RUN_NUMBER")?.toInt() ?: 1

android {
    namespace = "moe.kirikira.tsuzuru"
    compileSdk = 36

    defaultConfig {
        applicationId = "moe.kirikira.tsuzuru"
        minSdk = 30
        targetSdk = 36
        versionCode = ci
        versionName = if (System.getenv("GITHUB_REF") == "refs/tags/v$version") version else "$version-preview.$ci"
        // -Pdevice=Together types on the keyboard app instead, see .github/keyboard.sh.
        testInstrumentationRunner = "moe.kirikira.tsuzuru." + (findProperty("device") ?: "Shots")
    }

    signingConfigs {
        // A shared preview key, so builds from any machine can update one another. scripts/sign.sh puts the private one on releases.
        create("preview") {
            storeFile = file("preview.keystore")
            storePassword = "tsuzuru"
            keyAlias = "preview"
            keyPassword = "tsuzuru"
        }
    }

    testBuildType = "bench"

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("preview")
        }
        // What the device tests measure: the speed of a release, without shrinking away what they call.
        create("bench") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            isShrinkResources = false
            matchingFallbacks += "release"
        }
        debug { signingConfig = signingConfigs.getByName("preview") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    androidResources { localeFilters += listOf("zh-rCN", "en") }
    packaging { resources.excludes += listOf("META-INF/*.version", "META-INF/*.kotlin_module", "DebugProbesKt.bin", "kotlin/**") }
}

dependencies {
    implementation(project(":core"))
    implementation("ru.noties:jlatexmath-android:0.2.0") { exclude(group = "androidx.annotation") }
}

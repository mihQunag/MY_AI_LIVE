plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun computeVersionCode(versionName: String): Int {
    val parts = versionName.removePrefix("v").substringBefore("-").split(".")
    val major = parts.getOrNull(0)?.toIntOrNull() ?: 1
    val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
    val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
    return major * 10_000 + minor * 100 + patch
}

val resolvedVersionName = (project.findProperty("appVersionName") as String?)
    ?.trim()
    ?.removePrefix("v")
    ?.takeIf { it.isNotEmpty() }
    ?: "1.2.2"

val resolvedVersionCode = (project.findProperty("appVersionCode") as String?)
    ?.toIntOrNull()
    ?: computeVersionCode(resolvedVersionName)

val keystorePath = (project.findProperty("keystorePath") as String?)
    ?: System.getenv("KEYSTORE_PATH")
val keystorePassword = (project.findProperty("keystorePassword") as String?)
    ?: System.getenv("KEYSTORE_PASSWORD")
val keyAliasProp = (project.findProperty("keyAlias") as String?)
    ?: System.getenv("KEY_ALIAS")
val keyPasswordProp = (project.findProperty("keyPassword") as String?)
    ?: System.getenv("KEY_PASSWORD")
val hasReleaseSigning = !keystorePath.isNullOrBlank() &&
    !keystorePassword.isNullOrBlank() &&
    !keyAliasProp.isNullOrBlank() &&
    !keyPasswordProp.isNullOrBlank() &&
    file(keystorePath).exists()

android {
    namespace = "com.myailive.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.myailive.app"
        minSdk = 30
        targetSdk = 35
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName
    }

    signingConfigs {
        if (hasReleaseSigning) {
            getByName("debug") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = keyAliasProp
                keyPassword = keyPasswordProp
            }
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = keyAliasProp
                keyPassword = keyPasswordProp
            }
        }
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

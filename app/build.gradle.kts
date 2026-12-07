plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.gms.google-services")
}

val backendBaseUrl = providers.environmentVariable("FREELANCE_HUB_API_URL")
    .orElse(providers.gradleProperty("backendBaseUrl"))
    .orElse("")
    .get()

val backendProjectId = providers.environmentVariable("FREELANCE_HUB_PROJECT_ID")
    .orElse(providers.gradleProperty("backendProjectId"))
    .orElse("")
    .get()

val supabaseAnonKey = providers.environmentVariable("FREELANCE_HUB_SUPABASE_ANON_KEY")
    .orElse(providers.gradleProperty("supabaseAnonKey"))
    .orElse("")
    .get()

// CI debug signing is enabled only when GitHub Actions supplies the protected keystore.
// Local builds and PR validation retain the normal Android debug signing behavior.
val ciDebugKeystorePath = providers.environmentVariable("FREELANCE_HUB_DEBUG_KEYSTORE_PATH").orElse("").get()
val ciDebugKeystorePassword = providers.environmentVariable("FREELANCE_HUB_DEBUG_KEYSTORE_PASSWORD").orElse("").get()
val ciDebugKeystoreAlias = providers.environmentVariable("FREELANCE_HUB_DEBUG_KEYSTORE_ALIAS").orElse("freelance-hub-ci-debug").get()

android {
    namespace = "com.freelancehub.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.freelancehub.app"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        buildConfigField(
            "String",
            "BACKEND_BASE_URL",
            "\"${backendBaseUrl.replace("\\", "\\\\").replace("\"", "\\\"")}\""
        )

        buildConfigField(
            "String",
            "BACKEND_PROJECT_ID",
            "\"${backendProjectId.replace("\\", "\\\\").replace("\"", "\\\"")}\""
        )

        buildConfigField(
            "String",
            "SUPABASE_ANON_KEY",
            "\"${supabaseAnonKey.replace("\\", "\\\\").replace("\"", "\\\"")}\""
        )
    }

    signingConfigs {
        if (ciDebugKeystorePath.isNotBlank()) {
            create("ciDebug") {
                storeFile = file(ciDebugKeystorePath)
                storePassword = ciDebugKeystorePassword
                keyAlias = ciDebugKeystoreAlias
                keyPassword = ciDebugKeystorePassword
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            // Enable R8 shrinking/optimization for the distributable debug APK.
            // This removes unreachable bytecode/resources without removing app features.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (ciDebugKeystorePath.isNotBlank()) {
                signingConfig = signingConfigs.getByName("ciDebug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Package native ML Kit libraries only for the target device ABI.
    // All supported ABIs remain available as separate APKs; no app features are removed.
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = false
        }
    }
}

dependencies {
    implementation(platform("com.google.firebase:firebase-bom:35.2.0"))
    implementation("com.google.firebase:firebase-messaging")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:language-id:17.0.6")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui:1.7.6")
    implementation("androidx.compose.ui:ui-tooling-preview:1.7.6")
    implementation("androidx.compose.material3:material3:1.3.1")
    implementation("androidx.compose.material:material-icons-extended:1.7.6")
    implementation("com.google.android.play:app-update:2.1.0")

    debugImplementation("androidx.compose.ui:ui-tooling:1.7.6")
}

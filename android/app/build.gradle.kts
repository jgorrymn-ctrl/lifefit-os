plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}


android {
    namespace = "com.lifefit.os"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.lifefit.os.v2"
        minSdk = 26
        targetSdk = 35
        versionCode = 20
        versionName = "2.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    // Personal-device builds are signed separately with the persistent LifeFit key.
    buildTypes {
        getByName("debug") {
            isDebuggable = false
        }
    }

    buildFeatures {
        compose = true
    }


}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    // Hevy API networking
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.security:security-crypto:1.1.0")
    implementation("androidx.activity:activity-ktx:1.10.0")

    // LifeFit Health Connect data layer
    implementation("androidx.health.connect:connect-client:1.1.0")

    // Jetpack Compose UI
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
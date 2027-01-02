plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}


android {
    namespace = "com.lifefit.os"
    compileSdk = 36

    defaultConfig {
        applicationId = providers.gradleProperty("bridgeApplicationId").orElse("com.lifefit.os.bridge.test2").get()
        require(applicationId in setOf("com.lifefit.os", "com.lifefit.os.v2", "com.lifefit.os.bridge.test", "com.lifefit.os.bridge.test2"))
        minSdk = 26
        targetSdk = 35
        versionCode = 22
        versionName = "2.2-bridge-test"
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




}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    // Hevy API networking
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.security:security-crypto:1.1.0")
    implementation("androidx.activity:activity-ktx:1.10.0")

    // LifeFit Health Connect data layer
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    testImplementation("junit:junit:4.13.2")

}

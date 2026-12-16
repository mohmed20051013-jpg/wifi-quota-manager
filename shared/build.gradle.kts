plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "dev.wifiquota.shared"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig { minSdk = 33 }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }
dependencies {
    api(platform("androidx.compose:compose-bom:2026.05.01"))
    api("androidx.compose.ui:ui")
    api("androidx.compose.foundation:foundation")
    api("androidx.compose.material3:material3")
    api("androidx.compose.material:material-icons-core:1.7.8")
    api("androidx.activity:activity-compose:1.10.1")
    api("androidx.security:security-crypto:1.1.0")
    api("com.journeyapps:zxing-android-embedded:4.3.0")
    api("androidx.core:core-ktx:1.16.0")
    testImplementation("junit:junit:4.13.2")
}

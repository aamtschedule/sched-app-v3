plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
if (file("src/public/google-services.json").exists() && file("src/admin/google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}
android {
    namespace = "com.aamt.schedule"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.aamt.schedule"
        minSdk = 24
        targetSdk = 34
        versionCode = 12
        versionName = "4.8"
    }
    buildFeatures { buildConfig = true }
    // One fixed key for every build, so new APKs update the installed app instead of conflicting.
    val aamtKeystore = file("aamt.jks")
    if (aamtKeystore.exists()) {
        signingConfigs {
            create("aamt") {
                storeFile = aamtKeystore
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS") ?: "aamt"
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
        buildTypes {
            getByName("debug") { signingConfig = signingConfigs.getByName("aamt") }
        }
    }
    flavorDimensions += "edition"
    productFlavors {
        create("public") {
            dimension = "edition"
            buildConfigField("boolean", "ADMIN", "false")
        }
        create("admin") {
            dimension = "edition"
            applicationIdSuffix = ".admin"
            versionNameSuffix = "-admin"
            buildConfigField("boolean", "ADMIN", "true")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.work:work-runtime:2.9.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-messaging-ktx")
}

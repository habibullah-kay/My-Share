
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.habibitservice.myshare"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.habibitservice.myshare"
        minSdk = 24
        targetSdk = 35

        versionCode =
            System.getenv("GITHUB_RUN_NUMBER")?.toInt() ?: 1

        versionName = "1.0.$versionCode"
    }

    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("myshare.jks")
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = "myshare"
            keyPassword = System.getenv("KEYSTORE_PASSWORD")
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
    implementation("com.google.android.gms:play-services-nearby:19.3.0")
    implementation("com.google.zxing:core:3.5.3")
}

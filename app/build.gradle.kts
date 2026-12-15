plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.habibitservice.myshare"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.habibitservice.myshare"
        minSdk = 24
        targetSdk = 36

        versionCode =
            System.getenv("GITHUB_RUN_NUMBER")?.toInt() ?: 1

        versionName = "1.0.$versionCode"
    }

    val keystoreFile = rootProject.file("myshare.jks")
    val keystorePassword: String? = System.getenv("KEYSTORE_PASSWORD")
    val useCustomKey =
        keystoreFile.exists() &&
            keystoreFile.length() > 0 &&
            !keystorePassword.isNullOrEmpty()

    signingConfigs {
        if (useCustomKey) {
            getByName("debug") {
                storeFile = keystoreFile
                storePassword = keystorePassword
                keyAlias = "myshare"
                keyPassword = keystorePassword
            }
            create("release") {
                storeFile = keystoreFile
                storePassword = keystorePassword
                keyAlias = "myshare"
                keyPassword = keystorePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (useCustomKey) {
                signingConfig = signingConfigs.getByName("release")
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
}

dependencies {
    implementation("com.google.android.gms:play-services-nearby:19.3.0")
    implementation("com.google.zxing:core:3.5.3")
}

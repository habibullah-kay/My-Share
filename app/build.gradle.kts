plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/** Monotonic version code for builds made outside CI. */
fun localVersionCode(): Int {
    val days = (System.currentTimeMillis() / 86_400_000L - 18_262L).toInt()
    val minuteOfDay = ((System.currentTimeMillis() / 60_000L) % 1_440L).toInt()
    return days * 1_000 + minuteOfDay
}

android {
    namespace = "com.habibitservice.myshare"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.habibitservice.myshare"
        minSdk = 24
        targetSdk = 36

        // Local builds (no CI run number) still need a version code that
        // grows, otherwise a freshly built APK cannot be installed over an
        // older one. Use days-since-2020 * 1000 + minute-of-day, which stays
        // well below Play's limit and increases roughly every minute.
        versionCode =
            System.getenv("GITHUB_RUN_NUMBER")?.toInt() ?: localVersionCode()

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

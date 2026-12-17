import java.util.Properties

plugins {
    id("com.android.application")
}

// The signing key lives outside the project. Without it, release builds come out unsigned.
val signing = Properties().apply {
    val file = File(System.getProperty("user.home"), ".george/android/signing.properties")
    if (file.exists()) file.inputStream().use(::load)
}

android {
    namespace = "app.george.phone"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "app.george.phone"
        minSdk = 31
        targetSdk = 36
        versionCode = 6
        versionName = "0.5.0"
    }

    signingConfigs {
        if (signing.containsKey("storeFile")) {
            create("release") {
                storeFile = file(signing.getProperty("storeFile"))
                storePassword = File(signing.getProperty("passwordFile")).readText().trim()
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = storePassword
            }
        }
    }

    buildFeatures { buildConfig = true }

    buildTypes {
        release {
            // Only private addresses and the tailnet.
            buildConfigField("boolean", "LOOPBACK", "false")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("boolean", "LOOPBACK", "true")
        }
        // The release as it's shrunk for shipping, but able to reach tools/fake_mac.py.
        create("trial") {
            initWith(getByName("release"))
            applicationIdSuffix = ".trial"
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("boolean", "LOOPBACK", "true")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = true
        // Versions are chosen to fit the tools installed here.
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable")
    }

    testOptions.unitTests.all {
        it.systemProperty("george.fakeMac", rootProject.file("tools/fake_mac.py").path)
        it.testLogging { events("passed", "failed", "skipped") }
        it.outputs.upToDateWhen { false }
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Reads the pairing code. Only its QR part is used, and only that is shipped.
    implementation("com.google.zxing:core:3.5.4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}

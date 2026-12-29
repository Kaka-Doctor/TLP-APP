import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.gms.google-services")
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "teachers.lessonplan"
    compileSdk = 36

    defaultConfig {
        applicationId = "teachers.lessonplan"
        minSdk = 24
        targetSdk = 36
        versionCode = 10
        versionName = "10"

        // Remote, easy-to-edit content file. The whole android-app folder is
        // pushed to the GitHub repo Kaka-Doctor/TLP-APP. The raw GitHub URL is
        // the primary source so edits made on GitHub are always picked up,
        // even if the Netlify mirror (CONFIG_URL) has not redeployed yet.
        // Netlify is only a fallback when raw GitHub is unreachable.
        buildConfigField(
            "String",
            "CONFIG_URL",
            "\"https://tlp-app.netlify.app/config/app_config.json\""
        )
        buildConfigField(
            "String",
            "CONFIG_URL_GITHUB",
            "\"https://raw.githubusercontent.com/Kaka-Doctor/TLP-APP/main/config/app_config.json\""
        )
    }

    signingConfigs {
        create("release") {
            val storePath = keystoreProps.getProperty("storeFile", "keystore1.keystore")
            storeFile = rootProject.file(storePath)
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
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
            if (keystoreProps.isNotEmpty()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            // Keep the same applicationId so both build types behave alike.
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
        viewBinding = true
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf(
            "META-INF/DEPENDENCIES",
            "META-INF/LICENSE",
            "META-INF/LICENSE.txt",
            "META-INF/NOTICE",
            "META-INF/NOTICE.txt"
        )
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

// ---------------------------------------------------------------------------
// Content pipeline
// ---------------------------------------------------------------------------
// The single source of truth for remote-editable content lives at the repo
// root: ./config/app_config.json and ./images/. Netlify serves the repo root,
// so the same files are available at:
//   https://tlp-app.netlify.app/config/app_config.json
//   https://tlp-app.netlify.app/images/<name>.(webp|png|jpg)
// These tasks copy them into the APK assets so the bundled offline defaults
// always match the latest committed content.
val syncContent by tasks.registering(Copy::class) {
    from(rootProject.file("config/app_config.json")) {
        into("config")
    }
    from(rootProject.file("images")) {
        into("images")
    }
    into(layout.projectDirectory.dir("src/main/assets"))
}

tasks.matching { it.name == "preBuild" || (it.name.startsWith("merge") && it.name.endsWith("Assets")) }
    .configureEach { dependsOn(syncContent) }

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.browser:browser:1.8.0")

    implementation("com.google.android.gms:play-services-ads:23.6.0")

    // Firebase Analytics: required so the app's Firebase project actually
    // receives Analytics data (google-services.json + the Gradle plugin alone
    // only generate resource IDs; without this SDK nothing is sent and the
    // Firebase console stays empty).
    implementation("com.google.firebase:firebase-analytics:22.1.2")
}

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "com.uta.wave"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.uta.wave"
        minSdk = 26
        targetSdk = 36
        versionCode = 17
        versionName = "1.2.3"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/CONTRIBUTORS.md"
            excludes += "META-INF/LICENSE.md"
            excludes += "META-INF/NOTICE.md"
            excludes += "META-INF/INDEX.LIST"
            excludes += "META-INF/DEPENDENCIES"
        }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)

    // Android Core & Lifecycle
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.work.runtime.ktx)

    // Jetpack Compose UI & Material 3
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // Media3 (ExoPlayer + MediaSession)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.okhttp)
    implementation(libs.media3.cronet)
    implementation(libs.media3.session)
    implementation(libs.media3.ui)

    // Room SQLite
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)

    // OkHttp & Coil & Palette
    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.androidx.palette)
    implementation(libs.play.services.cronet)
    implementation(libs.androidx.mediarouter)
    implementation(libs.play.services.cast.framework)
    implementation(libs.newpipeextractor) {
        exclude(group = "com.google.protobuf", module = "protobuf-java")
    }
    implementation(libs.quickjs.android)
    implementation(libs.kuromoji.ipadic)
    implementation(libs.tinypinyin)

    // MediaRouter pulls older transitive Fragment deps unless aligned to 1.8.x for ActivityResult lint
    implementation("androidx.fragment:fragment:1.8.6")

    // Reorderable Drag and Drop
    implementation("sh.calvin.reorderable:reorderable:3.1.0")

    // Multiplatform Core, Audio, and USB DAC modules
    implementation(project(":core"))
    implementation(project(":audio"))
    implementation(project(":usbaudio"))

    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303")
}

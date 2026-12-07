plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// AGP's test-platform tooling (_internal-unified-test-platform-*) resolves Bouncy Castle 1.79 here.
// Keep in step with the buildscript pin in the root build.gradle.kts. Bouncy Castle is not on the
// app's runtime classpath, so this only touches AGP tooling configurations.
configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.bouncycastle" && requested.name.endsWith("-jdk18on")) {
            useVersion("1.87")
            because("1.79 from AGP 9.0.1 is affected by advisories fixed in 1.85")
        }
    }
}

android {
    namespace = "com.tpn.displaylauncher"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.tpn.displaylauncher"
        minSdk = 24
        targetSdk = 35

        versionCode = (project.findProperty("CI_VERSION_CODE") as? String)?.toIntOrNull() ?: 5
        versionName = project.findProperty("CI_VERSION_NAME") as? String ?: "0.3.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            storeFile = file(System.getenv("KEYSTORE_FILE") ?: "../keystore.jks")
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        // android.util.Log and similar stubs return defaults in JVM unit tests.
        unitTests.isReturnDefaultValues = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))

    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    implementation(libs.nanohttpd)
    implementation(libs.gson)

    testImplementation(libs.junit)

    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}
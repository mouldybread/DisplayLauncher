plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Versioning: versionName is the single source of truth and versionCode is derived from it
// as major*1000000 + minor*10000 + patch*100 + build (minor and patch must be <= 99).
//   CI/tag build : -PCI_VERSION_NAME=0.3.4  (passed by build-release.yml from the git tag)
//   CI/dispatch  : -PCI_VERSION_NAME=0.3.4-1-ga07866c (git describe; never published)
//   Local build  : derived from `git describe --tags --match v[0-9]*`, so it matches CI
//   No git/tags  : 0.0.0-dev (versionCode 1)
// build is the number of commits since the tag, read from a git describe name such as
// 0.3.4-12-gabc1234 and capped at 99. It is 0 for a tag build and for any other suffix. A release
// is therefore the lowest code of its patch level, every untagged build on top of it has a higher
// code and installs over it, and the next patch release (+100) is higher than all of them.
// Releases before this scheme used GITHUB_RUN_NUMBER as the code, which is far below the codes
// this scheme gives (0.3.4 is 30400), so existing installs update normally.
// Tag builds can never carry a suffix: build-release.yml rejects suffixed tags.
// scripts/ci/test-version-rules.sh tests these rules through the printVersion task below.
val semverRegex = Regex("^v?([0-9]+)[.]([0-9]+)(?:[.]([0-9]+))?")
val strictVersionRegex = Regex("^[0-9]+[.][0-9]+([.][0-9]+)?(-[0-9A-Za-z.-]+)?$")
val describeBuildRegex = Regex("^[0-9]+[.][0-9]+(?:[.][0-9]+)?-([0-9]+)-g[0-9a-f]+$")

fun gitDescribe(): String? = try {
    providers.exec {
        commandLine("git", "describe", "--tags", "--match", "v[0-9]*")
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim().ifEmpty { null }
} catch (e: Exception) {
    null
}

val ciVersionName: String? = (project.findProperty("CI_VERSION_NAME") as? String)
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
if (ciVersionName != null && !strictVersionRegex.matches(ciVersionName)) {
    throw GradleException("CI_VERSION_NAME '" + ciVersionName + "' must look like MAJOR.MINOR[.PATCH][-suffix]")
}

val resolvedVersionName: String = ciVersionName
    ?: gitDescribe()?.removePrefix("v")
    ?: "0.0.0-dev"

val resolvedVersionCode: Int = run {
    val m = semverRegex.find(resolvedVersionName) ?: return@run 1
    val major = m.groupValues[1].toInt()
    val minor = m.groupValues[2].toInt()
    val patch = m.groupValues[3].ifEmpty { "0" }.toInt()
    if (minor > 99 || patch > 99) {
        throw GradleException("minor and patch must be <= 99 for versionCode scheme: " + resolvedVersionName)
    }
    val build = describeBuildRegex.find(resolvedVersionName)
        ?.groupValues?.get(1)?.toIntOrNull()?.coerceAtMost(99) ?: 0
    (major * 1000000 + minor * 10000 + patch * 100 + build).coerceAtLeast(1)
}

// Prints the resolved version for scripts/ci/test-version-rules.sh.
tasks.register("printVersion") {
    group = "help"
    description = "Prints the resolved versionName and versionCode."
    val printedName = resolvedVersionName
    val printedCode = resolvedVersionCode
    doLast {
        println("versionName=" + printedName)
        println("versionCode=" + printedCode)
    }
}

// AGP's test-platform tooling (_internal-unified-test-platform-*) resolves Bouncy Castle 1.80.2 here
// (checked 2026-12-11, see the root build.gradle.kts), and AGP 9.5.3 brings Guava 33.4.0-jre
// (GHSA-xxph-c9ww-hj94, fixed in 33.7.2).
// Keep in step with the buildscript pins in the root build.gradle.kts. Neither library is on the
// app's runtime classpath, so this only touches AGP tooling configurations. The Guava rule only
// matches the -jre flavor that AGP uses.
configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.bouncycastle" && requested.name.endsWith("-jdk18on")) {
            useVersion("1.87")
            because("1.80.2 from AGP is affected by GHSA-9pwp-9qqc-pr26 and GHSA-qp49-qgx5-5m26, fixed in 1.85 or later")
        }
        if (requested.group == "com.google.guava" && requested.name == "guava" &&
            requested.version?.endsWith("-jre") == true
        ) {
            useVersion("33.7.2-jre")
            because("33.4.0-jre from AGP is affected by GHSA-xxph-c9ww-hj94, fixed in 33.7.2")
        }
    }
}

android {
    namespace = "com.tpn.displaylauncher"
    // Compose 1.13.1 requires API 37.1 or later (minor API level 1 of API 37).
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.tpn.displaylauncher"
        // 28 is Android 9. Personal build for an old device; releases use 29 (docs/design/min-sdk-29.md).
        minSdk = 28
        targetSdk = 35

        versionCode = resolvedVersionCode
        versionName = resolvedVersionName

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
        // A debug build is a different app (com.tpn.displaylauncher.debug), so it installs next to a
        // release install and never hits a signature clash. Its versionName is the git describe name
        // (0.3.4-12-gabc1234) and its versionCode rises with every commit since the tag, so each
        // debug build installs over the one before it. The classes keep the namespace above, so an
        // activity is started as com.tpn.displaylauncher.debug/com.tpn.displaylauncher.MainActivity.
        getByName("debug") {
            applicationIdSuffix = ".debug"
        }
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
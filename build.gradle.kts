// AGP 9.5.3 pulls Guava 33.4.0-jre onto the build classpath, which is affected by GHSA-xxph-c9ww-hj94
// (fixed in 33.7.2). Build tooling only, not in the APK. The app module applies the same pin to AGP
// tooling configurations (see app/build.gradle.kts). Drop this once AGP ships a fixed version.
buildscript {
    dependencies {
        constraints {
            classpath("com.google.guava:guava:33.8.0-jre")
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

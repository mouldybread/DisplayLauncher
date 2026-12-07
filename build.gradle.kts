// AGP 9.0.1 pulls Bouncy Castle 1.79 onto the build classpath (build tooling only, not in the APK).
// The app module applies the same pin to AGP tooling configurations (see app/build.gradle.kts).
// 1.79 is affected by GHSA-574f-3g2m-x479, GHSA-9pwp-9qqc-pr26, GHSA-qp49-qgx5-5m26,
// GHSA-p93r-85wp-75v3 and GHSA-c3fc-8qff-9hwx, all fixed by 1.85. Drop this once AGP ships a fixed version.
buildscript {
    dependencies {
        constraints {
            classpath("org.bouncycastle:bcprov-jdk18on:1.87")
            classpath("org.bouncycastle:bcpkix-jdk18on:1.87")
            classpath("org.bouncycastle:bcutil-jdk18on:1.87")
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

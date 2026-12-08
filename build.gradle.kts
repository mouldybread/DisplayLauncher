// AGP 9.5.3 may still pull Bouncy Castle 1.79 onto the build classpath (build tooling only, not in the APK).
// The app module applies the same pin to AGP tooling configurations (see app/build.gradle.kts).
// 1.79 is affected by GHSA-574f-3g2m-x479, GHSA-9pwp-9qqc-pr26, GHSA-qp49-qgx5-5m26,
// GHSA-p93r-85wp-75v3 and GHSA-c3fc-8qff-9hwx, all fixed by 1.85. Drop this once AGP ships a fixed version.
//
// AGP 9.5.3 pulls Guava 33.4.0-jre onto the build classpath, which is affected by GHSA-xxph-c9ww-hj94
// (fixed in 33.7.2). Same scope as above: build tooling only. Drop this once AGP ships a fixed version.
buildscript {
    dependencies {
        constraints {
            classpath("org.bouncycastle:bcprov-jdk18on:1.87")
            classpath("org.bouncycastle:bcpkix-jdk18on:1.87")
            classpath("org.bouncycastle:bcutil-jdk18on:1.87")
            classpath("com.google.guava:guava:33.8.0-jre")
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

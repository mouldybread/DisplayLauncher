// AGP 9.5.3 pulls Bouncy Castle 1.80.2 onto the build classpath (build tooling only, not in the APK).
// Checked on 2026-12-11 by dropping the pins in test PR #26: dependency review failed on
// bcprov 1.80.2 with GHSA-9pwp-9qqc-pr26 (critical) and GHSA-qp49-qgx5-5m26 (high).
// 1.87 is clear of both. The app module applies the same pin to AGP tooling configurations
// (see app/build.gradle.kts). Drop this once AGP ships a fixed version, and check again with each AGP update.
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

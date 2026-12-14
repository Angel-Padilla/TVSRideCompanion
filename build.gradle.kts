// Plugin versions live in gradle/libs.versions.toml. They are declared here
// once with `apply false`; `app/build.gradle.kts` applies them.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.roborazzi) apply false
}

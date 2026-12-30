plugins {
    `kotlin-dsl`
}

repositories {
    mavenCentral()
    // Lots of plugins live here and not in mavenCentral
    gradlePluginPortal()
}

dependencies {
    implementation(libs.kotlinPlugin)
    implementation(libs.kotlinxSerializationPlugin)
    implementation(libs.koverPlugin)
    implementation(libs.benManesPlugin)

    constraints {
        implementation(libs.freemarker) {
            because("Kover's HTML reporter brings in 2.3.32, which has CVE-2026-84939 (fixed in 2.3.35)")
        }
    }
}

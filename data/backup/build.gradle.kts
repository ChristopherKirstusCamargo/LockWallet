// :data:backup — optional encrypted cloud-backup transport (ADR 0026). Pure JVM, no project dependencies.
// It only ever handles opaque, already-encrypted LWRP v2 bytes; it can never see :custody:local or :core:crypto
// (enforced by verifyModuleBoundaries).
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
    compilerOptions { allWarningsAsErrors.set(true) }
}

dependencies {
    testImplementation(libs.junit)
}

tasks.test {
    useJUnit()
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

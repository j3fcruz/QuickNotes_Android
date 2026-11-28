plugins { alias(libs.plugins.kotlin.jvm) }
// No toolchain pin: uses the JDK running Gradle (must be 17+), emits Java 17 bytecode.
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    api(project(":core-crypto"))
    testImplementation(libs.junit)
}
// Fixtures were produced by the ORIGINAL Avernus Python code (tools/gen_avernus_fixtures.py)
tasks.test {
    jvmArgs("-Xmx1500m")
    systemProperty("fixtures.dir", rootProject.file("fixtures/avernus").absolutePath)
    testLogging { events("passed", "failed", "skipped") }
}

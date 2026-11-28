plugins { alias(libs.plugins.kotlin.jvm) }
// No toolchain pin: uses the JDK running Gradle (must be 17+), emits Java 17 bytecode.
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    api(project(":core-crypto"))
    api(project(":avernus-compat"))
    api(libs.coroutines.core)
    testImplementation(libs.junit)
}
tasks.test { jvmArgs("-Xmx1g"); testLogging { events("passed", "failed", "skipped") } }

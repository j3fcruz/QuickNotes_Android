plugins { alias(libs.plugins.android.library); alias(libs.plugins.kotlin.android) }
android {
    namespace = "com.patronhubdevs.quicknotes.security"
    compileSdk = 35
    defaultConfig { minSdk = 26; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    
}
dependencies {
    api(project(":core-domain")); api(project(":core-database"))
    implementation(libs.biometric); implementation(libs.coroutines.android)
    implementation(libs.lifecycle.process)
}

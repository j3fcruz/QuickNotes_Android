plugins {
    alias(libs.plugins.android.application); alias(libs.plugins.kotlin.android); alias(libs.plugins.kotlin.compose)
}
android {
    namespace = "com.patronhubdevs.quicknotes"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.patronhubdevs.quicknotes"
        minSdk = 26; targetSdk = 35; versionCode = 11; versionName = "1.0.10"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Release date shown in About. Pass -Pqn.releaseDate=YYYY-MM-DD for an official build; unstamped builds say so honestly.
        val releaseDate = (findProperty("qn.releaseDate") as String?)?.takeIf { Regex("""\d{4}-\d{2}-\d{2}""").matches(it) } ?: "Not stamped (development build)"
        buildConfigField("String", "RELEASE_DATE", "\"$releaseDate\"")
    }
    buildTypes {
        release { isMinifyEnabled = true; isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") }
        debug { applicationIdSuffix = ".debug" }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging { resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF") }
}
dependencies {
    implementation(project(":core-ui")); implementation(project(":feature-auth")); implementation(project(":feature-notes")); implementation(project(":feature-import"))
    implementation(project(":feature-backup")); implementation(project(":feature-settings"))
    implementation(platform(libs.compose.bom)); implementation(libs.compose.ui); implementation(libs.compose.material3); implementation(libs.compose.icons)
    implementation(libs.activity.compose); implementation(libs.navigation.compose); implementation(libs.lifecycle.process)
    implementation(libs.lifecycle.runtime.compose); implementation(libs.datastore); implementation(libs.biometric)
    androidTestImplementation(libs.androidx.test.ext); androidTestImplementation(libs.androidx.test.runner); androidTestImplementation(libs.junit)
}

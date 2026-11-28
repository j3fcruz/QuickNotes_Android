plugins { alias(libs.plugins.android.library); alias(libs.plugins.kotlin.android); alias(libs.plugins.ksp) }
android {
    namespace = "com.patronhubdevs.quicknotes.database"
    compileSdk = 35
    defaultConfig { minSdk = 26; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    
    sourceSets["androidTest"].assets.srcDir("$projectDir/schemas")
}
dependencies {
    api(project(":core-crypto"))
    implementation(libs.room.runtime); implementation(libs.room.ktx); ksp(libs.room.compiler)
    androidTestImplementation(libs.room.testing); androidTestImplementation(libs.androidx.test.ext); androidTestImplementation(libs.androidx.test.runner); androidTestImplementation(libs.junit)
}
ksp { arg("room.schemaLocation", "$projectDir/schemas") }

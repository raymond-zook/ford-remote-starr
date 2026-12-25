import java.util.Properties
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.raymondzook.carremote"; compileSdk = 35; buildToolsVersion = "35.0.0"
    defaultConfig { applicationId = "com.raymondzook.carremote"; minSdk = 29; targetSdk = 35; versionCode = 20; versionName = "3.8" }
    lint { checkReleaseBuilds = false }
    signingConfigs { create("release") { val sp = Properties(); val sf = file("../signing.properties"); if (sf.exists()) sf.inputStream().use { sp.load(it) }; storeFile = file("../" + (sp.getProperty("storeFile") ?: "car-remote-release.jks")); storePassword = sp.getProperty("storePassword") ?: ""; keyAlias = sp.getProperty("keyAlias") ?: ""; keyPassword = sp.getProperty("keyPassword") ?: "" } }
    buildTypes { release { signingConfig = signingConfigs.getByName("release"); isMinifyEnabled = false; isShrinkResources = false }; debug { isMinifyEnabled = false } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources { excludes += setOf("META-INF/DEPENDENCIES","META-INF/LICENSE","META-INF/LICENSE.txt","META-INF/NOTICE","META-INF/NOTICE.txt") } }
}
dependencies {
    implementation("androidx.annotation:annotation-experimental:1.4.1")
    implementation("androidx.collection:collection:1.2.0")
    implementation("com.google.android.gms:play-services-wearable:18.2.0")
    // Pin newer androidx than play-services asks for, so offline resolution
    // uses the vendored artifacts in local-maven.
    implementation("androidx.core:core:1.7.0")
    implementation("androidx.fragment:fragment:1.2.4")
}

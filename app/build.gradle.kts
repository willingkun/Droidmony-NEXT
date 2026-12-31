plugins { id("com.android.application"); kotlin("plugin.compose") }
val out = rootDir.resolve("build")
android {
    namespace = "moe.n4tsu.ash"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { applicationId = "com.harmory.kun"; System.getenv("DROIDMONY_APP_ID_SUFFIX")?.takeIf { it.isNotEmpty() }?.let { applicationIdSuffix = it }; minSdk = 31; targetSdk = 36; versionCode = 10120; versionName = "1.1.2"; ndk { abiFilters += "arm64-v8a" } }
    // the key the app on the phone was signed with: with another one Android would want it removed first, and HarmonyOS' data with it. build.sh sets these
    signingConfigs { create("own") { val pass = System.getenv("DROIDMONY_KEY_PASS") ?: "android"; storeFile = file(System.getenv("DROIDMONY_KEY") ?: out.resolve("debug.jks").path); storePassword = pass; keyPassword = pass; keyAlias = System.getenv("DROIDMONY_KEY_ALIAS") ?: "msh" } }
    buildTypes { configureEach { signingConfig = signingConfigs["own"]; isMinifyEnabled = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "keep.pro") } }
    sourceSets["main"].apply { jniLibs.directories.add(out.resolve("jni").path); assets.directories.add(out.resolve("assets").path) }
    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/*.so" } } // libmsh.so is a program: it has to lie in the file system
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true }
    androidResources {
        generateLocaleConfig = true
        // msh.bin is already gzip compressed. Keep it directly readable by AssetManager.
        noCompress += "bin"
    }
    lint { checkReleaseBuilds = false }
}
dependencies {
    implementation(project(":shared"))
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.compose.foundation:foundation:1.13.1")
    implementation("androidx.compose.material3:material3:1.5.0")
}
kotlin { compilerOptions { optIn.addAll("androidx.compose.material3.ExperimentalMaterial3Api", "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi", "androidx.compose.foundation.ExperimentalFoundationApi", "androidx.compose.foundation.layout.ExperimentalLayoutApi") } }

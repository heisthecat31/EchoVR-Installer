import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// The release key lives outside the project (never in the repo). Override the location with
// -PechovrSigningProps=<path>. Without it, builds fall back to the standard debug key.
val signingPropsFile = file(
    (findProperty("echovrSigningProps") as String?)
        ?: "${System.getProperty("user.home")}/keys/echovr-installer/keystore.properties"
)
val signingProps = Properties().apply {
    if (signingPropsFile.isFile) signingPropsFile.inputStream().use { load(it) }
}

android {
    namespace = "com.echovr.installer"
    compileSdk = 36

    defaultConfig {
        // Not "com.echovr.installer": that package was signed with the debug key, so the new key gets a
        // new package and the app removes the old one itself (MainActivity.offerOldInstallerRemoval).
        applicationId = "com.echovr.questinstaller"
        minSdk = 26
        targetSdk = 36
        versionCode = 52
        versionName = "5.2"
        // -PechovrTestHost=http://10.0.2.2:8080 builds an app that takes everything from a stand-in server (README)
        buildConfigField("String", "TEST_HOST", "\"${findProperty("echovrTestHost") ?: ""}\"")
        // -PechovrTestKey=<base64>: whose releases that app takes (evr-sign keygen prints it). Ignored without a test host.
        buildConfigField("String", "TEST_KEY", "\"${findProperty("echovrTestKey") ?: ""}\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (!signingProps.isEmpty) {
            create("release") {
                storeFile = file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        // Debug builds use the release key too, so a test build installs over a published one.
        val releaseSigning = signingConfigs.findByName("release")
        debug {
            if (releaseSigning != null) signingConfig = releaseSigning
        }
        release {
            if (releaseSigning != null) signingConfig = releaseSigning
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures {
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    testOptions {
        unitTests.all {
            it.maxParallelForks = 4
            it.maxHeapSize = "1g"
            // The full-size test (StandInApkTest); skipped without these
            it.systemProperty("standInApk", findProperty("echovrStandInApk") ?: "")
            it.systemProperty("standInOut", findProperty("echovrStandInOut") ?: "")
            it.systemProperty("standInKit", findProperty("echovrStandInKit") ?: "")
            it.systemProperty("combatPack", findProperty("echovrCombatPack") ?: "")
            it.systemProperty("signedManifest", findProperty("echovrSignedManifest") ?: "")
            it.systemProperty("signedKey", findProperty("echovrSignedKey") ?: "")
            it.testLogging.showStandardStreams = true
        }
    }
    packaging {
        resources.excludes.add("META-INF/*") // Prevents signing conflicts
    }
}

dependencies {
    implementation(libs.appcompat)
    implementation(libs.material)
    implementation(libs.apksig)
    // Ed25519: Android has its own only from 13 on. Its annotation library would clash with the older one here.
    implementation(libs.tink) { exclude(group = "androidx.annotation") }
    testImplementation(libs.junit)
    testImplementation(libs.json)
    androidTestImplementation(libs.ext.junit)
    androidTestImplementation(libs.espresso.core)
}

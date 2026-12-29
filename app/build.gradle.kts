plugins { id("com.android.application") }

val appVersionName = "1.0.2"

android {
    namespace = "com.haasewald.remote"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.haasewald.remote"
        minSdk = 26
        targetSdk = 35
        // Always goes up, which is how the Update button knows a build is newer.
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = appVersionName
        buildConfigField("String", "REPO", "\"${System.getenv("GITHUB_REPOSITORY") ?: "brianjhaase-ai/haasewald-remote"}\"")
    }
    buildFeatures { buildConfig = true }
    signingConfigs {
        create("release") {
            storeFile = file("../signing/release.p12")
            storeType = "PKCS12"
            storePassword = System.getenv("SIGNING_PASSWORD")
            keyAlias = "haasewald-remote"
            keyPassword = System.getenv("SIGNING_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { checkReleaseBuilds = false }
}

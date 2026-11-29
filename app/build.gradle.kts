plugins {
    id("com.android.application")
}

// One stable signing certificate for every build: the Nexus grant is keyed to
// package + pluginId + signerSha256, so switching keys would force the user to
// uninstall, reinstall and re-approve the plugin every time.
val keystorePath: String? =
    providers.environmentVariable("TRAVELCOACH_KEYSTORE").orNull
        ?: providers.gradleProperty("travelcoachKeystore").orNull

android {
    namespace = "com.daengdaeng.rokid.plugin.travelcoach"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.daengdaeng.rokid.plugin.travelcoach"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    signingConfigs {
        val path = keystorePath
        if (path != null && project.file(path).exists()) {
            create("stable") {
                storeFile = project.file(path)
                storeType = "PKCS12"
                storePassword = providers.environmentVariable("TRAVELCOACH_KEYSTORE_PASSWORD").orNull
                    ?: "travelcoach2026"
                keyAlias = providers.environmentVariable("TRAVELCOACH_KEY_ALIAS").orNull
                    ?: "travelcoach"
                keyPassword = providers.environmentVariable("TRAVELCOACH_KEY_PASSWORD").orNull
                    ?: "travelcoach2026"
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfigs.findByName("stable")?.let { signingConfig = it }
        }
        getByName("debug") {
            signingConfigs.findByName("stable")?.let { signingConfig = it }
        }
    }
}

dependencies {
    implementation("com.github.Anezium.Rokid-Nexus:bus-client:sdk-v0.28.0")
}

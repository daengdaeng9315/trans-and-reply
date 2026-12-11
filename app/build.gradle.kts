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
        versionCode = 12
        versionName = "0.2.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    testOptions {
        // Page and state builders touch no Android API, but the mockable android.jar
        // must not throw on the few stubs they could reach.
        unitTests.isReturnDefaultValues = true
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
    testImplementation("junit:junit:4.13.2")
    // The real org.json, so the JVM tests can build the same payloads the device does.
    testImplementation("org.json:json:20240303")
}

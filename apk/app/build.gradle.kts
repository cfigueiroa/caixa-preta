// Módulo do app: Java puro, tema do sistema, zero dependências.
import java.util.Properties

plugins {
    id("com.android.application")
}

// Assinatura da casa: apk/keystore.properties + apk/keystore.jks (não são segredo:
// o APK é para a TV Box do dono, não para a Play Store).
val ksFile = rootProject.file("keystore.properties")
val ks = Properties().apply {
    if (ksFile.exists()) {
        ksFile.inputStream().use { load(it) }
    }
}
val hasKs = ks.getProperty("storeFile") != null

android {
    namespace = "com.figueiroa.caixapreta"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.figueiroa.caixapreta"
        // A caixa real é Amlogic Htv-6H com Android 7.1.2 (SDK 25), sem root.
        minSdk = 21
        targetSdk = 29
        versionCode = 16
        versionName = "1.6"
    }

    signingConfigs {
        if (hasKs) {
            create("caixa") {
                storeFile = rootProject.file(ks.getProperty("storeFile"))
                storePassword = ks.getProperty("storePassword")
                keyAlias = ks.getProperty("keyAlias")
                keyPassword = ks.getProperty("keyPassword")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasKs) {
                signingConfig = signingConfigs.getByName("caixa")
            }
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}
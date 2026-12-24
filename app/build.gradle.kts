import java.security.KeyStore
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("io.github.takahirom.roborazzi")
}

// The app's own signing key lives in .local/ (never in Git) and is kept in
// 1Password as "yotei-no-kotae / Android署名 / 現役". Its certificate must match
// the fingerprint below, or the build stops.
// Without the key (a fresh checkout), debug and the tests still work with the
// default debug key; release is left unsigned, so it is never signed by another key.
val keystoreFile = rootProject.file(".local/yotei-no-kotae.keystore")
val signingPropsFile = rootProject.file(".local/signing.properties")
val signingProps = Properties().apply {
    if (signingPropsFile.isFile) signingPropsFile.inputStream().use { load(it) }
}
val hasPersistentSigning = keystoreFile.isFile && signingPropsFile.isFile
if (hasPersistentSigning) {
    val expectedCertSha256 = "8990faa14a1022c73138b81acfafcd243e7887e2731f0cb34830206b67709c23"
    val actualCertSha256 = KeyStore.getInstance("PKCS12").run {
        keystoreFile.inputStream().use { load(it, signingProps.getProperty("storePassword").toCharArray()) }
        val cert = getCertificate(signingProps.getProperty("keyAlias"))
            ?: throw GradleException("Refusing to build: signing key alias not found.")
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }
    }
    if (actualCertSha256 != expectedCertSha256) {
        throw GradleException("Refusing to build: signing certificate is $actualCertSha256, expected $expectedCertSha256.")
    }
}

android {
    namespace = "com.taigashinohara.yoteinokotae"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.taigashinohara.yoteinokotae"
        minSdk = 26
        targetSdk = 35
        versionCode = 25
        versionName = "0.18.4"
    }

    signingConfigs {
        if (hasPersistentSigning) {
            create("persistent") {
                storeFile = keystoreFile
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            if (hasPersistentSigning) {
                signingConfig = signingConfigs.getByName("persistent")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasPersistentSigning) {
                signingConfigs.getByName("persistent")
            } else {
                null
            }
        }
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.29.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-junit-rule:1.29.0")
}

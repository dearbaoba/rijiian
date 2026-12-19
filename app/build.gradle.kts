plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.rijiian.daybrief"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.rijiian.daybrief"
        minSdk = 26
        targetSdk = 34
        versionCode = 24
        versionName = "1.0.23"
    }

    val keystore = file("../rijiian-release.keystore")
    val storePass = System.getenv("RIJIIAN_STORE_PASSWORD")
    val keyPass = System.getenv("RIJIIAN_KEY_PASSWORD") ?: storePass
    if (keystore.exists() && !storePass.isNullOrBlank() && !keyPass.isNullOrBlank()) {
        signingConfigs {
            create("release") {
                storeFile = keystore
                storePassword = storePass
                keyAlias = "rijiian"
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isDebuggable = false
            if (keystore.exists() && !storePass.isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}

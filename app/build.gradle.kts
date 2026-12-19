plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

android {
    namespace = "com.nexus.terminal"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.nexus.terminal"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "1.3"

        // La libreria llama.cpp include solo librerie a 64 bit.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    // Libreria nativa del terminale (pseudoterminale), da Termux.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    buildTypes {
        release {
            // Versione non "debuggable": molto più veloce sui telefoni vecchi. Niente riduzione del
            // codice (R8), perché il motore AI nativo e Python usano parti che non vanno toccate.
            isMinifyEnabled = false
            // Firmata con la chiave di prova (nessun segreto nel repo), come la versione debug.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
    }

    lint {
        // I controlli del lint non devono bloccare la costruzione dell'APK.
        checkReleaseBuilds = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        // proot (Alpine) sta tra le librerie native e deve essere estratto su disco per poterlo eseguire.
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

chaquopy {
    defaultConfig {
        version = "3.12"
        pip {
            install("requests")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.09.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-compose:1.13.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // Motore llama.cpp per Android (inferenza locale di modelli GGUF)
    implementation("io.github.ljcamargo:llamacpp-kotlin:0.4.0")

    testImplementation("junit:junit:4.13.2")
    // org.json vero per i test sul computer (su Android c'è già).
    testImplementation("org.json:json:20240303")
}

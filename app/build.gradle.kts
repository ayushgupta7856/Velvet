import java.net.URI
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// ---------------------------------------------------------------------------
// llama.cpp source (pinned release, downloaded at build time, not committed)
// ---------------------------------------------------------------------------
val llamaCppTag = "b13030"
val llamaDir = rootProject.layout.projectDirectory.dir("third_party/llama.cpp").asFile

val fetchLlamaCpp by tasks.registering {
    description = "Downloads the pinned llama.cpp release into third_party/llama.cpp"
    val marker = File(llamaDir, ".velvet-tag")
    outputs.upToDateWhen { marker.exists() && marker.readText().trim() == llamaCppTag }
    doLast {
        if (marker.exists() && marker.readText().trim() == llamaCppTag) return@doLast
        val tmp = File(temporaryDir, "llama.tar.gz")
        logger.lifecycle("Downloading llama.cpp $llamaCppTag ...")
        URI("https://github.com/ggml-org/llama.cpp/archive/refs/tags/$llamaCppTag.tar.gz").toURL()
            .openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        val extractDir = File(temporaryDir, "x")
        extractDir.deleteRecursively()
        project.copy {
            from(project.tarTree(project.resources.gzip(tmp)))
            into(extractDir)
        }
        val root = extractDir.listFiles()!!.single { it.isDirectory }
        llamaDir.deleteRecursively()
        llamaDir.parentFile.mkdirs()
        check(root.renameTo(llamaDir)) { "Could not move llama.cpp into place" }
        marker.writeText(llamaCppTag)
    }
}

// ---------------------------------------------------------------------------
// sherpa-onnx (offline neural text-to-speech): prebuilt Android JNI libraries
// ---------------------------------------------------------------------------
val sherpaVersion = "1.13.8"
val sherpaJniDir = layout.buildDirectory.dir("generated/sherpa/jniLibs").get().asFile

val fetchSherpaOnnx by tasks.registering {
    description = "Downloads prebuilt sherpa-onnx Android libraries (arm64-v8a)"
    val marker = File(sherpaJniDir, ".version")
    outputs.upToDateWhen { marker.exists() && marker.readText().trim() == sherpaVersion }
    doLast {
        if (marker.exists() && marker.readText().trim() == sherpaVersion) return@doLast
        val tmp = File(temporaryDir, "sherpa.tar.bz2")
        logger.lifecycle("Downloading sherpa-onnx $sherpaVersion ...")
        URI("https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/sherpa-onnx-v$sherpaVersion-android.tar.bz2")
            .toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        sherpaJniDir.deleteRecursively()
        project.copy {
            from(project.tarTree(project.resources.bzip2(tmp))) {
                include("jniLibs/arm64-v8a/*.so")
                eachFile { path = "arm64-v8a/" + name }
                includeEmptyDirs = false
            }
            into(sherpaJniDir)
        }
        marker.writeText(sherpaVersion)
    }
}

// ---------------------------------------------------------------------------
// Signing: values come from environment variables (GitHub Actions secrets)
// or from keystore.properties for local builds.
// ---------------------------------------------------------------------------
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(env: String, prop: String): String? =
    System.getenv(env)?.takeIf { it.isNotBlank() } ?: keystoreProps.getProperty(prop)

val releaseStoreFile = signingValue("VELVET_KEYSTORE_FILE", "storeFile")
val hasReleaseSigning = releaseStoreFile != null && file(releaseStoreFile).exists()

val appVersionCode = (System.getenv("VELVET_VERSION_CODE") ?: "1").toInt()
val appVersionName = System.getenv("VELVET_VERSION_NAME") ?: "1.0.$appVersionCode"

android {
    namespace = "com.velvet.app"
    compileSdk = 35
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.velvet.companion"
        minSdk = 29
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName

        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DLLAMA_SRC_DIR=${llamaDir.absolutePath}",
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DANDROID_STL=c++_shared",
                )
                cppFlags += listOf("-O3")
            }
        }
    }

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = file(releaseStoreFile!!)
                storePassword = signingValue("VELVET_KEYSTORE_PASSWORD", "storePassword")
                keyAlias = signingValue("VELVET_KEY_ALIAS", "keyAlias")
                keyPassword = signingValue("VELVET_KEY_PASSWORD", "keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (hasReleaseSigning) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
            externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } }
        }
        debug {
            // Native code is always built optimised: an unoptimised llama.cpp is unusably slow.
            externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets {
        getByName("main").jniLibs.srcDir(sherpaJniDir)
    }

    packaging {
        // ggml loads its CPU backend variants from nativeLibraryDir at runtime,
        // so native libraries must be extracted on install.
        jniLibs.useLegacyPackaging = true
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

tasks.named("preBuild") { dependsOn(fetchLlamaCpp, fetchSherpaOnnx) }
tasks.configureEach {
    if (name.startsWith("configureCMake") || name.startsWith("buildCMake")) dependsOn(fetchLlamaCpp)
    if (name.startsWith("merge") && name.endsWith("JniLibFolders")) dependsOn(fetchSherpaOnnx)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":imagegen"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.sqlite)
    implementation("${libs.sqlcipher.android.get()}@aar")

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.biometric)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.commons.compress)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
}

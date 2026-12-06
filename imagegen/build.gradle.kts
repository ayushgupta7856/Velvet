plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

// stable-diffusion.cpp pinned to a commit; fetched with its ggml submodule at build time.
val sdCommit = "825c96f06ddbe1611a128b9365cac15383deb20c"
val sdDir = rootProject.layout.projectDirectory.dir("third_party/stable-diffusion.cpp").asFile

val fetchSdCpp by tasks.registering {
    description = "Clones stable-diffusion.cpp (pinned commit) with its ggml submodule"
    val marker = File(sdDir, ".velvet-commit")
    outputs.upToDateWhen { marker.exists() && marker.readText().trim() == sdCommit }
    doLast {
        if (marker.exists() && marker.readText().trim() == sdCommit) return@doLast
        sdDir.deleteRecursively()
        sdDir.mkdirs()
        fun git(vararg args: String) {
            val p = ProcessBuilder(listOf("git", *args)).directory(sdDir).inheritIO().start()
            check(p.waitFor() == 0) { "git ${args.joinToString(" ")} failed" }
        }
        logger.lifecycle("Fetching stable-diffusion.cpp $sdCommit ...")
        git("init", "-q")
        git("remote", "add", "origin", "https://github.com/leejet/stable-diffusion.cpp")
        git("fetch", "-q", "--depth", "1", "origin", sdCommit)
        git("checkout", "-q", "FETCH_HEAD")
        git("submodule", "update", "--init", "--depth", "1", "ggml")
        marker.writeText(sdCommit)
    }
}

android {
    namespace = "com.velvet.imagegen"
    compileSdk = 35
    ndkVersion = "27.0.12077973"

    defaultConfig {
        minSdk = 29
        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DSD_SRC_DIR=${sdDir.absolutePath}", "-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_shared")
                cppFlags += listOf("-O3")
            }
        }
        consumerProguardFiles("consumer-rules.pro")
    }
    buildTypes {
        release { externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } } }
        debug { externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } } }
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
}

tasks.named("preBuild") { dependsOn(fetchSdCpp) }
tasks.configureEach {
    if (name.startsWith("configureCMake") || name.startsWith("buildCMake")) dependsOn(fetchSdCpp)
}

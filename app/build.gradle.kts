import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val generatedIconsDir = layout.buildDirectory.dir("generated/res/fallbackIcons")
val iconGenFile = rootProject.file("assets/icons/IconGen.java")

val ksPath = System.getenv("KEYSTORE_PATH") ?: "release.jks"
val ksFile = rootProject.file(ksPath)
val ksPass = System.getenv("KEYSTORE_PASS") ?: "android"
val ksAlias = System.getenv("KEY_ALIAS") ?: "launcher"
val ksKeyPass = System.getenv("KEY_PASS") ?: ksPass

val ensureReleaseKeystore by tasks.registering {
    outputs.upToDateWhen { ksFile.exists() }
    doLast {
        if (!ksFile.exists()) {
            ksFile.parentFile?.mkdirs()
            val proc = ProcessBuilder(
                "keytool", "-genkeypair", "-v",
                "-keystore", ksFile.absolutePath,
                "-storepass", ksPass,
                "-keypass", ksKeyPass,
                "-alias", ksAlias,
                "-keyalg", "RSA",
                "-keysize", "2048",
                "-validity", "10000",
                "-dname", "CN=2DLauncher, O=Custom"
            ).inheritIO().start()
            val exit = proc.waitFor()
            if (exit != 0) {
                throw GradleException("keytool failed with exit code $exit")
            }
        }
    }
}

val generateFallbackIcons by tasks.registering {
    inputs.file(iconGenFile)
    outputs.dir(generatedIconsDir)
    doLast {
        val outRoot = generatedIconsDir.get().asFile
        outRoot.deleteRecursively()
        outRoot.mkdirs()

        val iconGenProc = ProcessBuilder(
            "java",
            "-Djava.awt.headless=true",
            iconGenFile.absolutePath,
            outRoot.absolutePath
        ).inheritIO().start()
        val genExit = iconGenProc.waitFor()
        if (genExit != 0) {
            throw GradleException("IconGen failed with exit code $genExit")
        }

        val cwebpAvailable = try {
            ProcessBuilder("which", "cwebp").start().waitFor() == 0
        } catch (_: Throwable) {
            false
        }
        if (cwebpAvailable) {
            outRoot.walkTopDown()
                .filter { it.isFile && it.extension.equals("png", ignoreCase = true) }
                .forEach { png ->
                    val webp = File(png.parentFile, "${png.nameWithoutExtension}.webp")
                    val p = ProcessBuilder("cwebp", "-quiet", "-lossless", png.absolutePath, "-o", webp.absolutePath)
                        .inheritIO()
                        .start()
                    if (p.waitFor() == 0) {
                        png.delete()
                    }
                }
        }
    }
}

android {
    namespace = "com.android.launcher2d"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.android.launcher2d"
        minSdk = 24
        targetSdk = 34
        versionCode = 7
        versionName = "2.0.1"
    }

    signingConfigs {
        create("release") {
            storeFile = ksFile
            storePassword = ksPass
            keyAlias = ksAlias
            keyPassword = ksKeyPass
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            enableV4Signing = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    sourceSets {
        getByName("main") {
            res.srcDirs("src/main/res", "src/main/res-googleicons", generatedIconsDir)
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = false
        aidl = false
        renderScript = false
        resValues = false
        shaders = false
    }

    packaging {
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/*.kotlin_module",
                "META-INF/*.version",
                "DebugProbesKt.bin",
                "kotlin/**",
                "kotlin-tooling-metadata.json"
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

tasks.named("preBuild") {
    dependsOn(generateFallbackIcons)
}

tasks.configureEach {
    if (name == "validateSigningRelease" || name == "packageRelease") {
        dependsOn(ensureReleaseKeystore)
    }
}

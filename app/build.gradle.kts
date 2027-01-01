import java.io.FileInputStream
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        FileInputStream(keystorePropertiesFile).use { load(it) }
    }
}
val hasReleaseKeystore = keystorePropertiesFile.exists()

// Debug signing: no keystore is kept in the repo. CI decodes the
// DEBUG_KEYSTORE_BASE64 repo secret into app/debug.keystore (gitignored
// via *.keystore) so every debug APK shares one stable signature and
// installs over the previous debug build; without the secret CI falls
// back to an ephemeral per-run key. A local app/debug.keystore works
// the same way. Otherwise AGP's default debug signing applies.
val debugKeystoreFile = layout.projectDirectory.file("debug.keystore").asFile
    .takeIf { it.exists() }

android {
    namespace = "dev.vexa.vpn"

    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.vexa.vpn"
        minSdk = 24
        targetSdk = 36
        versionCode = (project.property("vexa.versionCode") as String).toInt()
        versionName = project.property("vexa.versionName") as String

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
    }

    signingConfigs {
        if (debugKeystoreFile != null) {
            getByName("debug") {
                storeFile = debugKeystoreFile
                // keytool-generated keystores are PKCS12; AGP defaults
                // storeType to JKS, which cannot read them and fails
                // validateSigningDebug.
                storeType = "pkcs12"
                storePassword = "android"
                keyAlias = "vexamodulardebug"
                keyPassword = "android"
            }
        }
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties["storeFile"] as String)
                storePassword = keystoreProperties["storePassword"] as String
                keyAlias = keystoreProperties["keyAlias"] as String
                keyPassword = keystoreProperties["keyPassword"] as String
            }
        }
    }

    buildTypes {
        debug {
            isDebuggable = true
            applicationIdSuffix = ".debug"
            // Debug builds are never cert-pinned (ephemeral/stable
            // debug keys differ from the release cert by design).
            buildConfigField("String", "RELEASE_CERT_SHA256", "\"\"")
        }
        release {
            // Release signing-cert pin, injected at build time:
            //   -Pvexa.releaseCertSha256=<hex>[,<hex>...]
            // (SHA-256 of the release signing certificate, colons
            // optional). Mandatory for release packaging: a release
            // APK/AAB built without it would ship with the cert-pin
            // check silently inert, so assemble/bundle/package/
            // installRelease fail here when it is missing, empty,
            // or malformed. Debug builds and release compile/test/
            // lint tasks are unaffected. The fingerprint itself is
            // a public value but is supplied by the maintainer /
            // CI variable, not committed; see docs/BUILD.md.
            val certPins = providers.gradleProperty("vexa.releaseCertSha256")
                .orNull.orEmpty()
            val packagingRelease = gradle.startParameter.taskNames.any { task ->
                val name = task.substringAfterLast(':')
                Regex("(?i)^(assemble|bundle|package|install).*release.*$")
                    .matches(name)
            }
            if (packagingRelease) {
                val entries = certPins.split(',', ' ', ';', '\n')
                    .map { it.trim() }.filter { it.isNotEmpty() }
                val valid = entries.isNotEmpty() && entries.all {
                    it.replace(":", "").lowercase()
                        .matches(Regex("[0-9a-f]{64}"))
                }
                require(valid) {
                    "Release build refused: -Pvexa.releaseCertSha256 is " +
                        "missing, empty, or malformed. Pass the SHA-256 " +
                        "fingerprint of the release signing certificate " +
                        "(hex, colons optional, comma-separated for " +
                        "rotation), e.g. ./gradlew :app:assembleRelease " +
                        "-Pvexa.releaseCertSha256=AA:BB:... " +
                        "(docs/BUILD.md, \"Release signing-certificate pin\")."
                }
            }
            buildConfigField(
                "String", "RELEASE_CERT_SHA256",
                "\"" + certPins.replace("\\", "").replace("\"", "") + "\"",
            )
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets.getByName("main").assets.directories.add(
        rootProject.file("shared/build/composeResForAndroid").path,
    )
    sourceSets.getByName("main").assets.directories.add(file("geo").path)

    val buildingBundle = gradle.startParameter.taskNames.any { it.contains("bundle", ignoreCase = true) }

    // Instrumentation tests on CI run on an x86_64 emulator, which cannot
    // install the arm64-v8a split APK (INSTALL_FAILED_NO_MATCHING_ABIS).
    // -Pvexa.emulatorTest=true builds a test-only universal APK with no
    // native libraries packaged: the Kotlin/Compose UI under test loads
    // every engine .so lazily on connect, never at launch, so the smoke
    // tests exercise the real UI. This must never be used for a build
    // anyone installs for actual use — it has no VPN cores in it.
    // See docs/BUILD.md ("Instrumentation tests and the arm64 APK").
    val emulatorTestBuild = providers.gradleProperty("vexa.emulatorTest").orNull == "true"

    splits {
        abi {
            isEnable = !buildingBundle && !emulatorTestBuild
            reset()
            // arm64-v8a (modern phones) + armeabi-v7a (32-bit
            // devices such as Huawei Y7 Prime 2019, Android 8.1).
            // Cores are NOT bundled; each split downloads its own
            // ABI's cores-manifest (CoreStore.deviceAbi).
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += "**/*.so"
            if (emulatorTestBuild) {
                excludes += "**/*.so"
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

configurations.configureEach {
    resolutionStrategy {
        force(
            "org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}",
            "org.jetbrains.kotlin:kotlin-stdlib-jdk7:${libs.versions.kotlin.get()}",
            "org.jetbrains.kotlin:kotlin-stdlib-jdk8:${libs.versions.kotlin.get()}",
        )
    }
}

tasks.matching {
    it.name.matches(Regex("merge.*Assets")) || it.name.contains("lint", ignoreCase = true)
}.configureEach {
    dependsOn(":shared:copyComposeResForAndroid")
}

dependencies {
    implementation(project(":shared"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.graphics.shapes)
    implementation(libs.coil.compose)
    implementation(libs.coil.svg)

    implementation(libs.zxing.core)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.bouncycastle)


    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
}

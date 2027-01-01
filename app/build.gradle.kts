import com.android.build.api.artifact.SingleArtifact
import com.android.bundle.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Both variants ship the same camera pipeline. Keep archived weights available
// for offline comparisons without copying them into the APK or app bundle.
val cameraAssets = listOf("boardnet.tflite", "personal_rgb_v2.tflite", "shaft_auto3.tflite", "shaft_auto4.tflite")
val stagedAssets = layout.buildDirectory.dir("generated/scoringAssets")
val stageScoringAssets by tasks.registering(Sync::class) {
    from("src/main/assets") { exclude("**/*.tflite") }
    from(listOf("src/main/assets", "src/debug/assets")) { include(cameraAssets) }
    into(stagedAssets)
    duplicatesStrategy = DuplicatesStrategy.FAIL
}

android {
    sourceSets["main"].assets.setSrcDirs(listOf(stagedAssets))
    sourceSets["debug"].assets.setSrcDirs(emptyList<String>())
    namespace = "com.opendarts"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.opendarts"
        minSdk = 26
        targetSdk = 36
        versionCode = (findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = (findProperty("versionName") as String?) ?: "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Real phones only; x86 images just add about 9 MB to the universal APK.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // The upload key never lives in the repository: it comes from the environment (see .github/workflows/release-bundle.yml).
    val uploadKeystore = System.getenv("OPENDARTS_KEYSTORE")?.takeIf { it.isNotBlank() }?.let(::file)
    signingConfigs {
        // A fixed debug key, so every build (local or CI) has the same SHA-1 and Google sign-in works. It protects nothing.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (uploadKeystore != null) {
            create("upload") {
                storeFile = uploadKeystore
                storePassword = System.getenv("OPENDARTS_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("OPENDARTS_KEY_ALIAS")
                keyPassword = System.getenv("OPENDARTS_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (uploadKeystore != null) signingConfig = signingConfigs.getByName("upload")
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
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

tasks.named("preBuild") { dependsOn(stageScoringAssets) }
// Source-only checkouts can run tests without private weights, but must
// never produce a store build with an incomplete detector.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    dependsOn(stageScoringAssets)
    doFirst {
        val missing = cameraAssets.filterNot { stagedAssets.get().file(it).asFile.isFile }
        check(missing.isEmpty()) { "Missing camera assets: $missing" }
    }
}

// Play generates APKs from the bundle. Verify both the requested APK alignment
// and every 64-bit ELF load segment, including native dependencies from AARs.
androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    val bundle = variant.artifacts.get(SingleArtifact.BUNDLE)
    tasks.register("verifyReleasePageSizes") {
        group = "verification"
        inputs.file(bundle)
        doLast {
            ZipFile(bundle.get().asFile).use { zip ->
                val config = zip.getInputStream(zip.getEntry("BundleConfig.pb")).use { Config.BundleConfig.parseFrom(it) }
                val libs = config.optimizations.uncompressNativeLibraries
                check(libs.enabled && libs.alignment == Config.UncompressNativeLibraries.PageAlignment.PAGE_ALIGNMENT_16K) {
                    "Expected 16 KB APK alignment. Bundle requests ${libs.alignment} (enabled=${libs.enabled})."
                }
                val files = zip.entries().asSequence().filter {
                    it.name.matches(Regex(".+/lib/(arm64-v8a|x86_64)/[^/]+[.]so"))
                }.toList()
                check(files.isNotEmpty()) { "Release bundle contains no 64-bit native libraries." }
                for (file in files) {
                    val elf = ByteBuffer.wrap(zip.getInputStream(file).use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN)
                    check(elf.getInt(0) == 0x464c457f && elf.get(4).toInt() == 2 && elf.get(5).toInt() == 1) {
                        "${file.name} is not a little-endian ELF64 library"
                    }
                    val table = Math.toIntExact(elf.getLong(32))
                    val size = elf.getShort(54).toInt()
                    val count = elf.getShort(56).toInt()
                    val loads = (0 until count).map { table + it * size }.filter { elf.getInt(it) == 1 }
                    check(loads.isNotEmpty()) { "No PT_LOAD segments in ${file.name}" }
                    for (header in loads) {
                        val alignment = elf.getLong(header + 48)
                        val offset = elf.getLong(header + 8)
                        val address = elf.getLong(header + 16)
                        check(alignment >= 16384 && (address - offset) % 16384 == 0L) {
                            "${file.name} contains a PT_LOAD segment incompatible with 16 KB pages (alignment=$alignment)"
                        }
                    }
                }
                logger.lifecycle("Verified 16 KB bundle alignment and ${files.size} native libraries.")
            }
        }
    }
}

// Earlier camera trials all identified themselves as 0.1.0 (1). Give the
// next debug APK a distinct upgrade path and keep release versioning separate.
androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
    variant.outputs.forEach { output ->
        if (!project.hasProperty("versionCode")) output.versionCode.set(6)
        if (!project.hasProperty("versionName")) {
            output.versionName.set("${android.defaultConfig.versionName}-debug.${output.versionCode.get()}")
        }
    }
}

// Sign-in and purchases need the Firebase config, which stays out of git. Without it the app still builds and the camera
// stays locked in release builds (debug builds are unlocked for testing).
if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")

dependencies {
    implementation(project(":core"))
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    // Keep the Interpreter and GPU delegate on the same 16 KB compatible LiteRT release.
    val liteRtVersion = "1.4.2"
    implementation("com.google.ai.edge.litert:litert:$liteRtVersion")
    implementation("com.google.ai.edge.litert:litert-gpu:$liteRtVersion")
    implementation("com.google.ai.edge.litert:litert-gpu-api:$liteRtVersion")
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-functions")
    debugImplementation("com.google.firebase:firebase-appcheck-debug")
    releaseImplementation("com.google.firebase:firebase-appcheck-playintegrity")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("com.android.billingclient:billing:9.2.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

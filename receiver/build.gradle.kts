import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Store identity. Provisional: the name is still being checked. Changing it here changes
// the installed package only; the Kotlin code package (namespace below) and the JNI
// function names stay as they are.
val appId = "de.merzkevin.airrelay"

// Source code link shown on the licence screen (GPL-3.0 section 6): the public repository.
val sourceUrl = "https://github.com/DerMerz/airrelay"

val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use(::load)
}

// Release signing with the upload key. The keystore lives outside the repository
// (~/Keys/airrelay, copy in iCloud Drive), its password comes from the environment
// (AIRRELAY_UPLOAD_KEYSTORE_PASSWORD, see tools/build_release.sh which reads it from the
// macOS keychain) or from local.properties (git-ignored). Never from a file in the repo.
val uploadStore: File = (System.getenv("AIRRELAY_UPLOAD_KEYSTORE") ?: localProps.getProperty("storeFile"))
    ?.let { File(it) } ?: File(System.getProperty("user.home"), "Keys/airrelay/airrelay-upload.jks")
val uploadPassword: String? = System.getenv("AIRRELAY_UPLOAD_KEYSTORE_PASSWORD") ?: localProps.getProperty("storePassword")
val uploadKeyReady = uploadStore.isFile && !uploadPassword.isNullOrEmpty()
// tools/build_release.sh sets this: a store build must never fall back to the debug key
val requireUploadKey = System.getenv("AIRRELAY_REQUIRE_UPLOAD_KEY") == "1"
if (requireUploadKey && !uploadKeyReady) {
    throw GradleException("upload key not available: $uploadStore / AIRRELAY_UPLOAD_KEYSTORE_PASSWORD")
}

// Play: a release is never signed with the debug key (T-AIRRELAY-PLAY review, point 3). Without
// the upload key the build stops as soon as a Play release APK or bundle is to be packaged, also
// without AIRRELAY_REQUIRE_UPLOAD_KEY and also from an IDE. The Amazon release keeps the debug
// fallback for measurements on a stick; tools/build_release.sh refuses that one for the store.
// tools/test_play_signing.sh checks both ways; GuardsExistTest fails if this block disappears.
val playReleasePackaging = setOf("packagePlayRelease", "packagePlayReleaseBundle", "signPlayReleaseBundle")
gradle.taskGraph.whenReady {
    val packaging = allTasks.filter { it.project == project && it.name in playReleasePackaging }
    if (packaging.isNotEmpty() && !uploadKeyReady) {
        throw GradleException("Play release without the upload key (${packaging.joinToString { it.name }}): " +
            "it would be signed with the debug key. Set AIRRELAY_UPLOAD_KEYSTORE and " +
            "AIRRELAY_UPLOAD_KEYSTORE_PASSWORD (or storeFile/storePassword in local.properties).")
    }
}

android {
    namespace = "de.merzkevin.airrelay"
    compileSdk = 36
    ndkVersion = "27.0.12077973"

    signingConfigs {
        if (uploadKeyReady) {
            create("release") {
                storeFile = uploadStore
                storePassword = uploadPassword
                keyAlias = System.getenv("AIRRELAY_UPLOAD_KEY_ALIAS") ?: localProps.getProperty("keyAlias") ?: "airrelay"
                // PKCS12: key and store share one password
                keyPassword = System.getenv("AIRRELAY_UPLOAD_KEY_PASSWORD") ?: localProps.getProperty("keyPassword") ?: uploadPassword
            }
        }
    }

    defaultConfig {
        applicationId = appId
        // Fire OS 6 (Android 7.1) and newer; the measured target is Fire OS 7 (API 28)
        minSdk = 24
        targetSdk = 36
        versionCode = 10
        versionName = "0.1.9"
        buildConfigField("String", "SOURCE_URL", "\"$sourceUrl\"")

        ndk {
            // Fire TV Stick Lite is 32-bit only; newer sticks are 64-bit
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_static"
                arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    // Which store sells the subscription. Both flavours share applicationId, versionCode,
    // signing and SKUs (defaultConfig above); only the billing code and its manifest entries
    // differ (src/amazon, src/play). The two stores never update each other's install.
    flavorDimensions += "store"
    productFlavors {
        create("amazon") {
            dimension = "store"
        }
        create("play") {
            dimension = "store"
        }
    }

    buildTypes {
        debug {
            // Side-by-side install next to a store install (different signature, same package
            // name otherwise): ./gradlew assembleDebug -PairrelayIdSuffix=.dev
            (findProperty("airrelayIdSuffix") as String?)?.let { applicationIdSuffix = it }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // without the upload key the release build is signed with the local debug key, so
            // it can be installed for measurements; never for the store (build_release.sh
            // refuses that). With AIRRELAY_REQUIRE_UPLOAD_KEY=1 there is no fallback at all.
            signingConfig = if (requireUploadKey) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            }
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        allWarningsAsErrors = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = true
        // every shipped language is complete (T-AIRRELAY-SPRACHEN, TranslationCompletenessTest)
        error += listOf("MissingTranslation", "MissingQuantity")
        // Checked one by one on 13.12.2026 (Mac-Lauf Gratisprobe), each harmless:
        // Play manifest fragment seen alone (MissingClass of the removed Amazon IAP entries,
        // MissingLeanbackLauncher, ImpliedTouchscreenHardware, ForegroundServiceType: the merged
        // manifest has all of them), and NotificationPermission in the Amazon build (Fire OS is
        // Android 11 at most). Nothing new may join it: a new error still fails the build.
        baseline = file("lint-baseline.xml")
    }

    testOptions {
        unitTests.isReturnDefaultValues = false
        // ScreenFitTest inflates the real layout and measures the real text (Robolectric,
        // native graphics), so it needs the merged resources.
        unitTests.isIncludeAndroidResources = true
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    packaging {
        resources.excludes += listOf("META-INF/*.version", "kotlin/**", "DebugProbesKt.bin")
        // Native files are extracted to nativeLibraryDir on install: the playfair helper is an
        // executable there (libairrelay_playfair.so) and can only be started from a real file.
        jniLibs.useLegacyPackaging = true
    }
}

// Applies the UxPlay patches (taken over from jqssun/android-airplay-server) to the
// submodule working tree before CMake configures. Idempotent: touched files are reset first.
tasks.register("applyUxplayPatches") {
    val uxplay = file("src/main/cpp/third_party/UxPlay")
    val patchDir = file("src/main/cpp/patches/UxPlay")
    inputs.dir(patchDir)
    doLast {
        fun git(vararg args: String): String {
            val proc = ProcessBuilder("git", "-C", uxplay.path, *args).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            check(proc.waitFor() == 0) { "git ${args.joinToString(" ")} failed:\n$out" }
            return out
        }
        val patches = patchDir.listFiles { f -> f.extension == "patch" }!!.sorted()
        val touched = patches.flatMap { git("apply", "--numstat", it.path).trim().lines() }
            .map { it.substringAfterLast("\t") }.distinct()
        git("checkout", "--", *touched.toTypedArray())
        patches.forEach { git("apply", "--unidiff-zero", it.path) }
    }
}

tasks.configureEach {
    if (name.startsWith("configureCMake")) dependsOn("applyUxplayPatches")
}

// Blocker: no APK is packaged unless the unit tests are green, including the
// compatibility contract (CompatContractTest) and the decision tables. There is no build
// path around it; GuardsExistTest fails if this block disappears.
listOf("AmazonDebug", "AmazonRelease", "PlayDebug", "PlayRelease").forEach { variant ->
    tasks.matching { it.name == "package${variant}" || it.name == "package${variant}Bundle" }
        .configureEach { dependsOn("test${variant}UnitTest") }
}

// Native host tests (NativeHostTest): the crypto rewrite and the playfair helper with its
// process call, compiled for this machine (cc, OpenSSL 3) from the same sources as the app.
// Part of every unit test run, so of the packaging blocker above as well.
val hostNativeDir = layout.buildDirectory.dir("host-native")
val buildHostNativeTests = tasks.register<Exec>("buildHostNativeTests") {
    inputs.dir("src/test/native")
    inputs.dir("src/main/cpp/crypto")
    inputs.dir("src/main/cpp/playfair")
    inputs.dir("src/main/cpp/third_party/UxPlay/lib/playfair")
    outputs.dir(hostNativeDir)
    commandLine("sh", file("src/test/native/build_host.sh").path, hostNativeDir.get().asFile.path)
}
tasks.withType<Test>().configureEach {
    dependsOn(buildHostNativeTests)
    inputs.dir(hostNativeDir)
    systemProperty("airrelay.hostNative", hostNativeDir.get().asFile.path)
    // Robolectric (ScreenFitTest) starts the manifest receivers, among them the Amazon SDK's
    // ResponseReceiver, whose old bytecode has no stack map frames and fails the verifier on JDK 17.
    // Tests only; the app is not touched.
    jvmArgs("-XX:+UnlockDiagnosticVMOptions", "-XX:-BytecodeVerificationRemote") // T31-JVM
    // The contract and guard tests read files straight from disk (the frozen contract, the
    // manifest, source text, this script). An earlier green result must never stand in for a
    // run: T-31g, a frozen contract line removed, testReleaseUnitTest stayed UP-TO-DATE and
    // assembleRelease packaged past the blocker above, also with these files declared as
    // inputs (a change made right before the build was not seen in time). So the unit tests
    // always run and never come from a cache. GuardsExistTest fails if this disappears.
    inputs.files(
        fileTree("contract"),
        fileTree("src") { exclude("main/cpp/third_party/**") },
        file("build.gradle.kts"),
        rootProject.file("LICENSE-EXCEPTION.md"),
    ).withPropertyName("filesReadByTests").withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.cacheIf { false }
    outputs.upToDateWhen { false } // T-31g: tests always run
}

tasks.withType<Zip>().configureEach {
    isReproducibleFileOrder = true
    isPreserveFileTimestamps = false
}

dependencies {
    // Amazon Appstore SDK (In-App Purchasing v3): a plain 460 KB jar from Maven Central, no
    // transitive dependencies, no manifest of its own (entries are in AndroidManifest.xml).
    "amazonImplementation"("com.amazon.device:amazon-appstore-sdk:3.0.9")
    // Google Play Billing Library (Play flavour only): newest stable release per the release
    // notes on developer.android.com (9.1.0, 18 June 2026); Google Maven itself was not
    // reachable when this was written, check for a newer 9.x before a store build.
    "playImplementation"("com.android.billingclient:billing:9.1.0")
    // HLS video player (since 0.1.5), store package and test package alike; only these two
    // modules, no media3-ui. HlsGuardTest fails if the store package loses it.
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    testImplementation("junit:junit:4.13.2")
    // ScreenFitTest: the screens at the sizes and font scales of a Fire TV, text measured by
    // the real Android text engine (GraphicsMode.NATIVE), not by a stand-in.
    testImplementation("org.robolectric:robolectric:4.14.1")
}

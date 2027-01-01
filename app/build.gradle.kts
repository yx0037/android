import java.security.KeyStore

plugins {
    alias(libs.plugins.android.application)
}

val museGadgetSdkVersion = libs.versions.museGadget.get()
// The day of the commit this build is made from (shown beside the version in the settings).
val commitDate: String = runCatching {
    providers.exec { commandLine("git", "log", "-1", "--format=%cs") }.standardOutput.asText.get().trim()
}.getOrDefault("").takeIf { Regex("\\d{4}-\\d{2}-\\d{2}").matches(it) } ?: ""

android {
    namespace = "io.github.muserooms"
    compileSdk = 35

    defaultConfig {
        // The installed app keeps its original ID so updates keep its data and device-owner status.
        applicationId = "io.github.muserooms"
        minSdk = 30
        targetSdk = 34
        versionCode = 16
        versionName = "0.5.0-gain16"
        buildConfigField("String", "MUSE_GADGET_SDK_VERSION", "\"$museGadgetSdkVersion\"")
        // Where the app looks for new versions (GitHub Releases).
        buildConfigField("String", "UPDATE_REPOSITORY", "\"muserooms/android\"")
        buildConfigField("String", "BUILD_DATE", "\"$commitDate\"")
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Release signing comes from the environment (the release workflow sets it from secrets):
    // MUSE_ROOMS_KEYSTORE is the keystore's path, MUSE_ROOMS_KEY_PASSWORD its password. The key is
    // the keystore's only one. Without them the release APK is left unsigned.
    val releaseKeystore = System.getenv("MUSE_ROOMS_KEYSTORE")?.takeIf { it.isNotBlank() }
    val releasePassword = System.getenv("MUSE_ROOMS_KEY_PASSWORD").orEmpty()
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = releasePassword
                keyAlias = KeyStore.getInstance(file(releaseKeystore), releasePassword.toCharArray())
                    .aliases().toList().single()
                keyPassword = releasePassword
            }
        }
    }

    // Android's own app language setting (Android 13 and later) lists the languages in res/values-*.
    androidResources {
        generateLocaleConfig = true
    }

    // Every language stays in the app, whatever the device is set to.
    bundle {
        language { enableSplit = false }
    }

    // A text that is missing in a language, or written in the code, fails the build's lint.
    lint {
        error += listOf(
            "MissingTranslation", "ExtraTranslation", "HardcodedText", "PluralsCandidate", "MissingQuantity",
            "ImpliedQuantity", "StringFormatInvalid", "StringFormatMatches", "StringFormatCount",
        )
    }

    buildTypes {
        debug {
            // en-XA (longer, accented text) and ar-XB (right to left), to find texts that do not fit.
            isPseudoLocalesEnabled = true
            // For createDebugUnitTestCoverageReport, which CI sends to Codecov.
            enableUnitTestCoverage = true
        }
        release {
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    packaging {
        jniLibs {
            // Of LiteRT only the interpreter (libLiteRt.so) is used, not its newer Kotlin API; and no Muse library exists for x86.
            // Compressed: the download is much smaller, and the device takes out only the ones it runs.
            useLegacyPackaging = true
            excludes += listOf("lib/*/liblitert_jni.so", "lib/x86_64/**")
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // The pictures of the screens are compared; -Pscreens=record draws them anew.
            it.systemProperty("roborazzi.test.${providers.gradleProperty("screens").getOrElse("verify")}", "true")
            // Robolectric loads the app's classes itself, without a place they come from.
            it.extensions.configure<JacocoTaskExtension> { isIncludeNoLocationClasses = true; excludes = listOf("jdk.internal.*") }
        }
    }
}

// LiteRT's Kotlin API is made with a newer Kotlin than this app's. Only its Java classes are used here.
kotlin {
    compilerOptions { freeCompilerArgs.add("-Xskip-metadata-version-check") }
}

/** Puts the what's-new pages of the documents into the app, one for each language. */
abstract class WhatsNewResources : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val english: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val japanese: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val simplifiedChinese: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val traditionalChinese: RegularFileProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun run() {
        mapOf("raw" to english, "raw-ja" to japanese, "raw-zh-rCN" to simplifiedChinese, "raw-zh-rTW" to traditionalChinese).forEach { (folder, page) ->
            page.get().asFile.copyTo(output.file("$folder/whats_new.md").get().asFile, overwrite = true)
        }
    }
}

androidComponents {
    onVariants { variant ->
        val task = tasks.register<WhatsNewResources>("whatsNew${variant.name.replaceFirstChar(Char::uppercase)}") {
            english.set(rootProject.file("docs/whats-new.md"))
            japanese.set(rootProject.file("docs/ja/whats-new.md"))
            simplifiedChinese.set(rootProject.file("docs/zh-CN/whats-new.md"))
            traditionalChinese.set(rootProject.file("docs/zh-TW/whats-new.md"))
        }
        variant.sources.res?.addGeneratedSourceDirectory(task, WhatsNewResources::output)
    }
}

dependencies {
    implementation(libs.coroutines.core)
    implementation(libs.coroutines.android)
    // Document-start scripts for widget pages (WebRTC is removed before a page runs).
    implementation(libs.androidx.webkit)
    implementation(libs.muse.gadget.mediartc)
    implementation(libs.muse.gadget.wakeword)
    // Runs the speech model behind the owner's own wake word.
    implementation(libs.litert)

    testImplementation(libs.junit)
    testImplementation(libs.json)
    // The screens, drawn on the computer.
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
}

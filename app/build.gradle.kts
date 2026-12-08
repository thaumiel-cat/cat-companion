import com.android.build.api.variant.ApplicationAndroidComponentsExtension

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The release version comes from the tag (v1.2.3 -> -PversionName=1.2.3).
val appVersion = (findProperty("versionName") as String?) ?: "0.1.0"
val appVersionCode = appVersion.split('.').map { it.filter(Char::isDigit).ifEmpty { "0" }.toInt() }
    .let { (it.getOrElse(0) { 0 } * 10000) + (it.getOrElse(1) { 0 } * 100) + it.getOrElse(2) { 0 } }
    .coerceAtLeast(1)

// Release signing comes only from the environment (GitHub Secrets in CI).
// There is no fallback: a release build without them fails.
val keystoreFile = System.getenv("CC_KEYSTORE_FILE")
val signingReady = listOf("CC_KEYSTORE_FILE", "CC_KEYSTORE_PASSWORD", "CC_KEY_ALIAS", "CC_KEY_PASSWORD").all { !System.getenv(it).isNullOrBlank() }
if (gradle.startParameter.taskNames.any { it.contains("Release") && !it.contains("lint", ignoreCase = true) } && !signingReady) {
    throw GradleException("Release builds need CC_KEYSTORE_FILE, CC_KEYSTORE_PASSWORD, CC_KEY_ALIAS and CC_KEY_PASSWORD. They are never signed with a debug key.")
}

android {
    namespace = "dev.thaumiel.catcompanion"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "dev.thaumiel.catcompanion"
        minSdk = 26
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion
    }

    signingConfigs {
        if (signingReady) {
            create("release") {
                storeFile = file(keystoreFile!!)
                storePassword = System.getenv("CC_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("CC_KEY_ALIAS")
                keyPassword = System.getenv("CC_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (signingReady) signingConfigs.getByName("release") else null
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi", "ObsoleteSdkInt")
    }
}

/** Copies the repo's assets/ (the TOML content) into the APK under content/. */
abstract class CopyContent : DefaultTask() {
    @get:InputDirectory
    abstract val source: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val fs: FileSystemOperations

    @TaskAction
    fun run() {
        fs.sync {
            from(source)
            into(outputDir.dir("content"))
            include("**/*.toml", ".upstream-commit")
            // aapt drops dot-files from APK assets.
            rename(".upstream-commit", "upstream-commit.txt")
        }
    }
}

val copyContent = tasks.register<CopyContent>("copyContent") {
    source.set(rootProject.layout.projectDirectory.dir("assets"))
}

extensions.getByType<ApplicationAndroidComponentsExtension>().onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(copyContent, CopyContent::outputDir)
}

// `./gradlew testDebugUnitTest` also runs the game-logic tests in :core.
tasks.matching { it.name == "testDebugUnitTest" }.configureEach { dependsOn(":core:test") }

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.runtime.compose)
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(libs.junit)
}

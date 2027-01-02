import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.ScopedArtifacts
import groovy.json.JsonSlurper

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// The repository has one version. Android refuses an update whose code is not higher, so the code
// follows the name: 0.6.2 is 602.
// Read through a provider, so that the configuration cache notices a new version.
val packageJson = providers.fileContents(layout.projectDirectory.file("../../package.json")).asText
val version = (JsonSlurper().parseText(packageJson.get()) as Map<*, *>)["version"] as String

val (major, minor, patch) = version.split(".").map(String::toInt)

android {
    namespace = "moe.dov.telesim"
    compileSdk {
        version =
            release(37) {
                minorApiLevel = 2
            }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "moe.dov.telesim"
        minSdk = 29
        targetSdk = 35
        versionName = version
        versionCode = major * 10_000 + minor * 100 + patch
    }

    sourceSets.named("main") {
        manifest.srcFile("AndroidManifest.xml")
        java.directories.add("src")
        kotlin.directories.add("ui")
        res.directories.add("res")
    }

    signingConfigs.create("release") {
        System.getenv("TELESIM_ANDROID_KEYSTORE")?.let { storeFile = file(it) }
        storePassword = System.getenv("TELESIM_ANDROID_KEYSTORE_PASSWORD")
        keyAlias = System.getenv("TELESIM_ANDROID_KEY_ALIAS")
        keyPassword = System.getenv("TELESIM_ANDROID_KEY_PASSWORD")
    }
    buildTypes {
        // Shrunk as well, so the end-to-end tests run what is left of the code after R8.
        debug {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures.compose = true
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        // Calls that compile here but are missing on the oldest Android the app supports.
        checkOnly += "NewApi"
        abortOnError = true
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.activity.compose)
    implementation(libs.annotation)
    implementation(libs.backdrop)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.navigation3.runtime)
    implementation(libs.navigation3.ui)
    implementation(libs.shapes)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
}

/** The suites in test/ run the app's classes on the JVM; test.sh reads their class path here. */
abstract class WriteTestClasspath : DefaultTask() {
    @get:Classpath abstract val jars: ListProperty<RegularFile>
    @get:Classpath abstract val directories: ListProperty<Directory>
    @get:OutputFile abstract val output: RegularFileProperty

    @TaskAction
    fun write() {
        val entries = directories.get().map { it.asFile } + jars.get().map { it.asFile }
        output.get().asFile.writeText(entries.joinToString(File.pathSeparator))
    }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("debug")) { variant ->
    val task =
        tasks.register<WriteTestClasspath>("writeTestClasspath") {
            output = layout.buildDirectory.file("test-classpath.txt")
        }
    variant.artifacts
        .forScope(ScopedArtifacts.Scope.ALL)
        .use(task)
        .toGet(ScopedArtifact.CLASSES, WriteTestClasspath::jars, WriteTestClasspath::directories)
}

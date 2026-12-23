import com.android.build.api.artifact.SingleArtifact
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("dev.detekt")
}

detekt {
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    disableDefaultRuleSets = true
}

// The plain `detekt` task has no type information, so it would skip the cancellation rule and pass.
tasks.named("detekt") {
    enabled = false
    dependsOn("detektDebug")
}

// detekt reads the generated Room sources without declaring that it needs them (as of 2.0.0-alpha.7).
tasks.withType<dev.detekt.gradle.Detekt>().configureEach {
    when (name) {
        "detektDebug" -> dependsOn("kspDebugKotlin")
        "detektRelease" -> dependsOn("kspReleaseKotlin")
    }
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) {
        file.inputStream().use(::load)
    }
}
val androidSdkDir: File? = (localProps.getProperty("sdk.dir") ?: System.getenv("ANDROID_HOME"))
    ?.takeIf { it.isNotBlank() }
    ?.let(::File)
val nativeNdkVersion = providers.gradleProperty("nativeNdkVersion").get()
val nativeCmakeVersion = providers.gradleProperty("nativeCmakeVersion").get()
val missingNativeTools = listOf("ndk" to nativeNdkVersion, "cmake" to nativeCmakeVersion)
    .filterNot { (tool, version) -> androidSdkDir?.resolve("$tool/$version")?.isDirectory == true }
val llamaCppSourcePresent = file("src/main/cpp/llama.cpp/CMakeLists.txt").isFile
val enableNativeLlmProperty = providers.gradleProperty("enableNativeLlm")
val enableNativeLlm = enableNativeLlmProperty
    .map { it.equals("true", ignoreCase = true) }
    .orElse(llamaCppSourcePresent && missingNativeTools.isEmpty())
    .get()

if (!enableNativeLlmProperty.isPresent && llamaCppSourcePresent && missingNativeTools.isNotEmpty()) {
    logger.warn(
        "WARNING: llama.cpp is checked out, but this build leaves out the native library. " +
            "Missing from the Android SDK (${androidSdkDir ?: "location not set"}): " +
            missingNativeTools.joinToString { (tool, version) -> "$tool $version" } +
            ". See docs/local-llm-setup.md.",
    )
}

android {
    namespace = "com.screen.classifier"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.screen.classifier"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        if (enableNativeLlm) {
            ndk {
                abiFilters += listOf("arm64-v8a")
            }
            externalNativeBuild {
                cmake {
                    cppFlags += listOf("-std=c++17")
                    arguments += listOf(
                        "-DANDROID_STL=c++_shared",
                        "-DLLAMA_CPP_DIR=${file("src/main/cpp/llama.cpp").absolutePath}",
                    )
                }
            }
        }
    }

    if (enableNativeLlm) {
        ndkVersion = nativeNdkVersion
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = nativeCmakeVersion
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        jniLibs {
            // Has Android extract the libraries at install time: ggml looks for its CPU
            // variants as files in a directory, and cannot see them inside the APK.
            useLegacyPackaging = true
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                // For the opt-in LocalLlmIntegrationTest. Gradle overrides a path set in JAVA_TOOL_OPTIONS.
                providers.environmentVariable("LOCAL_LLM_NATIVE_LIB_DIR").orNull
                    ?.let { test.systemProperty("java.library.path", it) }
            }
        }
    }
}

// MergedManifestPermissionsTest reads the merged manifest of every variant, whichever variant it runs for.
// As task inputs, they are regenerated when stale, and a missing one fails the build.
androidComponents {
    onVariants { variant ->
        val manifest = MergedManifestArgument(variant.name, variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
        tasks.withType<Test>().configureEach { jvmArgumentProviders += manifest }
    }
}

class MergedManifestArgument(
    @get:Input val variantName: String,
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val manifest: Provider<RegularFile>,
) : CommandLineArgumentProvider {
    override fun asArguments() = listOf("-DmergedManifest.$variantName=${manifest.get().asFile.absolutePath}")
}

dependencies {
    detektPlugins(project(":detekt-rules"))

    val composeBom = platform("androidx.compose:compose-bom:2026.02.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    val roomVersion = "2.8.5"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    val workVersion = "2.10.0"
    implementation("androidx.work:work-runtime-ktx:$workVersion")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")

    val onnxRuntimeVersion = "1.20.0"
    implementation("com.microsoft.onnxruntime:onnxruntime-android:$onnxRuntimeVersion")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:$onnxRuntimeVersion")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.1")
    testImplementation("androidx.test:core-ktx:1.6.1")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.room:room-testing:$roomVersion")
    testImplementation("androidx.work:work-testing:$workVersion")
}

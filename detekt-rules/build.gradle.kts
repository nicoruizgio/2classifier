import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
}

val detektVersion = providers.gradleProperty("detektVersion").get()

dependencies {
    compileOnly("dev.detekt:detekt-api:$detektVersion")

    testImplementation("dev.detekt:detekt-api:$detektVersion")
    testImplementation("dev.detekt:detekt-test:$detektVersion")
    testImplementation("dev.detekt:detekt-test-junit:$detektVersion")
    testImplementation("dev.detekt:detekt-test-utils:$detektVersion")
    testRuntimeOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.1")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

testing {
    suites {
        named<JvmTestSuite>("test") {
            useJUnitJupiter()
        }
    }
}

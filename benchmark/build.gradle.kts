// Device benchmarks for AerioTV: start-up, opening tabs, scrolling, title pages and Play, timed
// on a phone or Android TV (emulator or real device) against fake servers this module runs on
// the device itself. Results are compared with perf/baselines/device by perf/device-bench.py.
// See docs/Performance.md ("Device benchmarks").
plugins {
    alias(libs.plugins.android.test)
}

android {
    namespace = "com.aeriotv.android.benchmark"
    compileSdk = 36

    defaultConfig {
        // Async trace sections (the app's PerfMarks) need Android 10.
        minSdk = 29
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Emulators are allowed: CI runs on an emulator runner. Baselines are kept per
        // device, so an emulator is only ever compared with itself.
        testInstrumentationRunnerArguments["androidx.benchmark.suppressErrors"] = "EMULATOR,LOW-BATTERY,DEBUGGABLE"
    }

    buildTypes {
        // Matches the app's "benchmark" build type (release settings, fake server addresses).
        create("benchmark") {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("github") { dimension = "distribution" }
    }

    targetProjectPath = ":app"
    experimentalProperties["android.experimental.self-instrumenting"] = true

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

androidComponents {
    beforeVariants(selector().all()) { it.enable = it.buildType == "benchmark" }
}

dependencies {
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.test.uiautomator)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.ext.junit)
}

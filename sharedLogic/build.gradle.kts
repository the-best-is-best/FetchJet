import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidMultiplatformLibrary)
    alias(libs.plugins.kotlinSerialization)
}

val nativeDesktop = providers.gradleProperty("fetchjet.nativeDesktop").orNull == "true"

kotlin {
    // Java 21 everywhere: the desktop app bundles a Java 21 runtime and Android desugars it.
    jvmToolchain(21)

    // A manual dependsOn() edge (jvmAndroidMain below) switches the default source-set
    // hierarchy OFF unless it is applied explicitly - without this line iosMain is never
    // compiled and every expect declaration reports "no actual for Native".
    applyDefaultHierarchyTemplate()

    listOf(
        iosArm64(),
        iosSimulatorArm64()
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "SharedLogic"
            isStatic = true
            binaryOption("pagedAllocator", "false")
        }
    }

    jvm()

    if (nativeDesktop) {
        mingwX64()
        linuxX64()
        macosArm64()
    }

    android {
        namespace = "com.michelle.raouf.fetch_jet.sharedLogic"
        compileSdk {
            version = release(libs.versions.android.compileSdk.get().toInt()) {
                minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt()
            }
        }
        minSdk = libs.versions.android.minSdk.get().toInt()

        compilerOptions {
            jvmTarget = JvmTarget.JVM_21
        }
        androidResources {
            enable = true
        }
        withHostTest {
            isIncludeAndroidResources = true
        }
    }

    sourceSets {
        val nonIosMain by creating {
            dependsOn(commonMain.get())
        }
        // Code shared by JVM desktop and Android only (the libtorrent engine).
        val jvmAndroidMain by creating {
            dependsOn(nonIosMain)
            dependencies {
                implementation(libs.libtorrent4j.core)
                implementation(libs.ktor.client.okhttp)
            }
        }
        jvmMain.get().dependsOn(jvmAndroidMain)
        androidMain.get().dependsOn(jvmAndroidMain)

        val mobileMain by creating {
            dependsOn(commonMain.get())
        }
        androidMain.get().dependsOn(mobileMain)
        iosMain.get().dependsOn(mobileMain)

        commonMain.dependencies {
            implementation(libs.kotlinx.coroutinesCore)
            implementation(libs.kotlinx.serialization.json)
            api(libs.androidx.lifecycle.viewmodel)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.network)
            implementation(libs.ktor.network.tls)
            implementation(libs.okio)
            api(project(":kmpLocalization"))
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
        jvmMain.dependencies {
            implementation(libs.ktor.client.okhttp)
            implementation(libs.ktor.client.java)
            // "Start FetchJet when I log in" (Windows Run key, macOS LaunchAgent, Linux autostart)
            implementation(libs.auto.launch)
            // libtorrent natives for every desktop OS the app is packaged for
            implementation(libs.libtorrent4j.windows)
            implementation(libs.libtorrent4j.macos)
            implementation(libs.libtorrent4j.linux)
        }
        androidMain.dependencies {
            implementation(libs.libtorrent4j.android.arm64)
            implementation(libs.libtorrent4j.android.arm)
            implementation(libs.libtorrent4j.android.x86)
            implementation(libs.libtorrent4j.android.x64)
            implementation(libs.androidx.core.ktx)
            implementation(libs.androidx.preference.ktx)
            implementation(libs.androidx.media3.transformer)
            implementation(libs.ktor.client.okhttp)
            implementation(libs.ytdlnis.packages.python)
            implementation(libs.commons.io)
            implementation(libs.gson)
            implementation(libs.okhttp3)
        }
        appleMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
        if (nativeDesktop) {
            val nativeDesktopMain by creating {
                dependsOn(getByName("nativeMain"))
                dependsOn(nonIosMain)
            }
            val posixDesktopMain by creating {
                dependsOn(nativeDesktopMain)
            }
            val nonAppleDesktopMain by creating {
                dependsOn(nativeDesktopMain)
            }
            getByName("mingwX64Main").dependsOn(nonAppleDesktopMain)
            getByName("linuxX64Main").dependsOn(posixDesktopMain)
            getByName("linuxX64Main").dependsOn(nonAppleDesktopMain)
            getByName("macosArm64Main").dependsOn(posixDesktopMain)
            val nativeDesktopTest by creating {
                dependsOn(commonTest.get())
            }
            getByName("mingwX64Test").dependsOn(nativeDesktopTest)
            getByName("linuxX64Test").dependsOn(nativeDesktopTest)
            getByName("macosArm64Test").dependsOn(nativeDesktopTest)
        }
    }
}
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

group = "com.trustdrop.app"
version = "1.0.0"

kotlin {
    jvmToolchain(17)
}

val hostOs = System.getProperty("os.name").orEmpty().lowercase()
val hostArch = System.getProperty("os.arch").orEmpty().lowercase()
val isWindowsHost = hostOs.contains("win")
val isMacHost = hostOs.contains("mac")
val webrtcNativeClassifier = when {
    isWindowsHost -> "windows-x86_64"
    isMacHost && (hostArch.contains("aarch64") || hostArch.contains("arm64")) -> "macos-aarch64"
    isMacHost -> "macos-x86_64"
    hostArch.contains("aarch64") || hostArch.contains("arm64") -> "linux-aarch64"
    else -> "linux-x86_64"
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.runtime)
    implementation(compose.foundation)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(compose.ui)
    implementation(compose.animation)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:${libs.versions.coroutines.get()}")
    implementation("com.squareup.okhttp3:okhttp:${libs.versions.okhttp.get()}")
    implementation("org.json:json:20240303")
    implementation("com.google.crypto.tink:tink:1.15.0")
    implementation("com.google.zxing:core:${libs.versions.zxingCore.get()}")
    implementation("dev.onvoid.webrtc:webrtc-java:0.12.0")
    runtimeOnly("dev.onvoid.webrtc:webrtc-java:0.12.0:$webrtcNativeClassifier")
    implementation("net.java.dev.jna:jna:5.14.0")
    implementation("net.java.dev.jna:jna-platform:5.14.0")

    testImplementation(libs.junit)
}

compose.desktop {
    application {
        mainClass = "com.trustdrop.app.MainKt"
        val desktopJvmArgs = buildList {
            add("-Djava.net.preferIPv4Stack=true")
            add("--add-opens=java.base/java.nio=ALL-UNNAMED")
            add("--add-opens=java.base/sun.nio.ch=ALL-UNNAMED")
            if (!isWindowsHost && !isMacHost) {
                add("--add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED")
            }
        }
        jvmArgs(*desktopJvmArgs.toTypedArray())

        nativeDistributions {
            when {
                isWindowsHost -> targetFormats(TargetFormat.Msi, TargetFormat.Exe)
                isMacHost -> targetFormats(TargetFormat.Dmg)
                else -> targetFormats(TargetFormat.AppImage, TargetFormat.Deb, TargetFormat.Rpm)
            }
            packageName = "TrustDrop"
            packageVersion = "1.0.0"
            description = "TrustDrop — Trusted cross-device file sharing for Phone, Android TV, Windows & Linux"
            vendor = "TrustDrop"

            modules(
                "java.instrument",
                "java.management",
                "java.naming",
                "java.net.http",
                "java.security.jgss",
                "jdk.crypto.ec",
                "jdk.httpserver",
                "jdk.unsupported",
            )

            windows {
                iconFile.set(project.file("src/main/resources/icon.ico"))
                menuGroup = "TrustDrop"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                upgradeUuid = "7f6b8c4e-3e8a-4d1f-9a2e-6d9c1f4b2a10"
            }

            linux {
                iconFile.set(project.file("src/main/resources/icon.png"))
                menuGroup = "Network;FileTransfer"
                appCategory = "Network"
                shortcut = true
            }
        }
    }
}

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

    testImplementation(libs.junit)
}

compose.desktop {
    application {
        mainClass = "com.trustdrop.app.MainKt"
        jvmArgs(
            "--add-opens=java.base/java.nio=ALL-UNNAMED",
            "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
            "--add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED",
        )

        nativeDistributions {
            targetFormats(TargetFormat.AppImage, TargetFormat.Deb, TargetFormat.Rpm)
            packageName = "TrustDrop"
            packageVersion = "1.0.0"
            description = "TrustDrop — Trusted cross-device file sharing for Phone, Android TV & Linux"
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

            linux {
                iconFile.set(project.file("src/main/resources/icon.png"))
                menuGroup = "Network;FileTransfer"
                appCategory = "Network"
                shortcut = true
            }
        }
    }
}

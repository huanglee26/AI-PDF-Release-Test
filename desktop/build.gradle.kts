import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm") version "2.5.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    id("org.jetbrains.compose") version "1.13.0"
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.compose.material:material-icons-core:1.7.3")
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("org.json:json:20240303")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("com.google.ai.edge.litertlm:litertlm-jvm:0.20.1")
    implementation("org.apache.pdfbox:pdfbox:3.0.3")
    implementation("org.xerial:sqlite-jdbc:3.46.1.3")
    implementation("org.jsoup:jsoup:1.18.1")
    // search by meaning (a small sentence model)
    implementation("com.microsoft.onnxruntime:onnxruntime:1.32.0")
}

kotlin { jvmToolchain(25) }

compose.desktop {
    application {
        mainClass = "aipdf.MainKt"
        // memory for the app itself grows with the PC (40% of RAM), leaving the rest for the AI model
        jvmArgs += listOf("-XX:MaxRAMPercentage=40")
        nativeDistributions {
            appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))
            targetFormats(TargetFormat.Msi)
            packageName = "AI-PDF"
            packageVersion = "1.11.1"
            description = "Offline study assistant for your own books"
            vendor = "MakiTiAn"
            // the Java parts the app uses (Java 25 can't copy "all modules": its jlink tool isn't packageable)
            modules("java.desktop", "java.sql", "java.net.http", "java.prefs", "java.naming", "java.management", "java.logging",
                "java.scripting", "java.xml", "java.instrument", "java.security.jgss", "jdk.unsupported", "jdk.charsets",
                "jdk.localedata", "jdk.zipfs", "jdk.accessibility", "jdk.net", "jdk.crypto.cryptoki", "jdk.management")
            windows { menu = true; shortcut = true; dirChooser = true; upgradeUuid = "6f1d7c2e-3b7a-4f0e-9a51-2c4d8e7b9a10"; iconFile.set(project.file("icon.ico")) }
        }
    }
}

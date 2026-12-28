import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

// 版の番号は Android と同じ（コミットの数。要件 4.30）
val commitCount = providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }
    .standardOutput.asText.map { it.trim().toInt() }.getOrElse(1)

dependencies {
    implementation(projects.shared)
    implementation(compose.desktop.currentOs)
    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.jna.platform)
    testImplementation(libs.kotlin.test)
}

compose.desktop {
    application {
        mainClass = "ch.dri56.vault.desktop.MainKt"
        jvmArgs("-Xmx512m")
        if (System.getProperty("os.name") == "Linux") {
            // 日本語入力（要件 4.61）: 変換中の文字を入力欄の中に出す方式を先に選ばせ、LinuxIme.kt に要る所を開ける
            jvmArgs("-Djb.awt.newXimClient.preferBelowTheSpot=false")
            for (p in listOf("sun.awt", "sun.awt.im", "sun.awt.X11")) jvmArgs("--add-opens=java.desktop/$p=ALL-UNNAMED")
            // アプリに入れる Java。scripts/build-deb.sh が JetBrains Runtime を渡す
            System.getenv("VAULT_PACKAGE_JDK")?.let { javaHome = it }
        }

        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Vault"
            packageVersion = "0.1.$commitCount"
            description = "Vault"
            vendor = "56dri.ch"
            // 足りないモジュールは、配布したものを動かして初めて落ちる。suggestModules の結果を入れる
            modules("java.instrument", "java.management", "java.naming", "java.sql", "jdk.unsupported", "jdk.security.auth", "jdk.crypto.ec")

            windows {
                iconFile.set(file("icon/vault.ico"))
                perUserInstall = true   // 管理者の権限なしで入れる
                shortcut = true
                menu = true
                menuGroup = "Vault"
                // 変えない（同じ値なら、新しい版が前の版を置き換える）
                upgradeUuid = "6f0b1c0a-7d7e-4a52-9a4e-2f1d8c56d4b1"
            }
            linux {
                iconFile.set(file("icon/vault.png"))
                packageName = "vault-app"
                shortcut = true
                menuGroup = "Office"
                appCategory = "utils"
            }
        }
    }
}

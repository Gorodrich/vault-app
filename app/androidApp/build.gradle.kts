import java.util.Properties

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

// プッシュ通知（要件 4.51）: Firebase の設定はリポジトリに入れない。なくてもビルドは通り、プッシュ通知だけが使えない
if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")

// リリースの署名（要件 4.30）: 鍵とパスワードはリポジトリの外（公開リポジトリなので入れない）。
// 既定は ~/.vault-app-signing/keystore.properties。VAULT_SIGNING_DIR で変えられる
val signingDir = File(System.getenv("VAULT_SIGNING_DIR") ?: "${System.getProperty("user.home")}/.vault-app-signing")
val signingProps = Properties().apply {
    val f = File(signingDir, "keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// 版の番号（要件 4.30）: コミットの数。Obtainium はリリースのタグ v0.1.N と versionName 0.1.N を比べる
val commitCount = providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }
    .standardOutput.asText.map { it.trim().toInt() }.getOrElse(1)

android {
    namespace = "ch.dri56.vault.android"
    compileSdk {
        version = release(libs.versions.android.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt()
        }
    }

    defaultConfig {
        applicationId = "ch.dri56.vault"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = commitCount
        versionName = "0.1.$commitCount"
    }

    signingConfigs {
        create("release") {
            if (signingProps.isNotEmpty()) {
                storeFile = File(signingDir, signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // 私用で大きさは困らないので、縮める・難読化は切る（Ktor・Room などで実行時に壊れる心配をなくす）
            optimization {
                enable = false
            }
            if (signingProps.isNotEmpty()) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(projects.shared)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.work.runtimeKtx)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(libs.playServices.location)
    implementation(libs.compose.uiToolingPreview)
    debugImplementation(libs.compose.uiTooling)
}

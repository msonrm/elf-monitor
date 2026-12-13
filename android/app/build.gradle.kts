plugins {
    id("com.android.application")
}

// CI の実行番号をバージョンにする(上書きインストールのたびに増える)
val buildNo = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "io.github.msonrm.elfmonitor"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.msonrm.elfmonitor"
        minSdk = 29
        targetSdk = 36
        versionCode = buildNo
        versionName = "0.1.$buildNo"
    }

    // 署名の鍵を固定する(鍵が変わると上書きインストールできないため)。CI では Secrets から渡す
    signingConfigs {
        getByName("debug") {
            System.getenv("ELF_KEYSTORE")?.let { ks ->
                storeFile = file(ks)
                storePassword = System.getenv("ELF_KEYSTORE_PASSWORD")
                keyAlias = "elf"
                keyPassword = System.getenv("ELF_KEYSTORE_PASSWORD")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":proto"))
}

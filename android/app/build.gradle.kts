plugins {
    id("com.android.application")
}

// CI の実行番号を versionCode にする(デバッグ版もリリース版も同じ CI でビルドするので、必ず増える)
val buildNo = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
// リリースのときはタグ(v0.1.0 → 0.1.0)、ふだんは開発版の印を付ける
val versionTag = System.getenv("ELF_VERSION")?.removePrefix("v")

android {
    namespace = "io.github.msonrm.elfmonitor"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.msonrm.elfmonitor"
        minSdk = 29
        targetSdk = 36
        versionCode = buildNo
        versionName = versionTag ?: "0.1-dev.$buildNo"
        // ゲームのエンジン(fake-08、C++)。Pixel など 64 ビットの ARM だけ
        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_static") } }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // 署名の鍵を固定する(鍵が変わると上書きインストールできないため)。CI では Secrets から渡す
    // デバッグ版とリリース版は同じ鍵(デバッグ版の上からリリース版を入れられる)
    val keystore = System.getenv("ELF_KEYSTORE")
    signingConfigs {
        for (name in listOf("debug", "release")) {
            maybeCreate(name).apply {
                if (keystore != null) {
                    storeFile = file(keystore)
                    storePassword = System.getenv("ELF_KEYSTORE_PASSWORD")
                    keyAlias = "elf"
                    keyPassword = System.getenv("ELF_KEYSTORE_PASSWORD")
                }
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true        // 使っていないコードを削る(Kotlin の標準ライブラリが大半)
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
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

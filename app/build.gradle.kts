plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.pdfreader"
    compileSdk = 34

    defaultConfig {
        // Своё имя пакета (com.example.* Play Защита считает подозрительным)
        applicationId = "com.techno11chocco.pdfreader"
        minSdk = 26
        targetSdk = 34
        // Номер сборки GitHub растёт с каждым запуском — каждый APK новее предыдущего.
        // +1000: новый репозиторий начинает счёт с 1, а версия должна быть выше уже установленной
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0
        versionCode = 1000 + build
        versionName = "0.2.$build"
        // Откуда проверять обновления: репозиторий, в котором идёт сборка (ваш-логин/имя)
        val repo = System.getenv("GITHUB_REPOSITORY") ?: ""
        buildConfigField("String", "UPDATE_REPO", "\"$repo\"")
    }

    buildFeatures { buildConfig = true }

    // Постоянный ключ подписи: без него Android отказывался бы обновлять приложение.
    // Сам файл ключа в репозитории не хранится — сборка достаёт его из секрета KEYSTORE_BASE64
    signingConfigs {
        create("release") {
            storeFile = file("release.keystore")
            storeType = "pkcs12"
            storePassword = "pdfreader"
            keyAlias = "pdfreader"
            keyPassword = "pdfreader"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // Изменение PDF: правки, картинки, формы
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
}

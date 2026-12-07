plugins {
    id("com.android.application")
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Версия и versionCode — общая схема в gradle/deixis-version.gradle.kts (major·10⁶ + minor·10³ + patch).
apply(from = rootProject.file("gradle/deixis-version.gradle.kts"))
val deixisVersion: String by extra
val deixisVersionCode: Int by extra

android {
    namespace = "app.deixis.tv"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.deixis.tv"
        minSdk = 26
        targetSdk = 35
        versionName = deixisVersion
        versionCode = deixisVersionCode
    }
    // Ключ подписи берётся из переменных окружения (секреты CI) и никогда не лежит в репозитории.
    val keystore = System.getenv("DEIXIS_KEYSTORE_FILE")?.let { file(it) }?.takeIf { it.isFile }
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = keystore
            storePassword = System.getenv("DEIXIS_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("DEIXIS_KEY_ALIAS")
            keyPassword = System.getenv("DEIXIS_KEY_PASSWORD")
            // Старая схема подписи вместе с новой: установщики некоторых проекторов и приставок проверяют только её.
            enableV1Signing = true
            enableV2Signing = true
        }
    }
    buildTypes {
        release {
            // R8: меньше APK и быстрее Compose; осторожные правила — android/proguard-deixis.pro (без перемешивания имён).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), rootProject.file("android/proguard-deixis.pro"))
            // AirPlay не входит в сборку для Google Play (CLAUDE.md, лицензии): без этого файла R8 его вырежет.
            if (providers.gradleProperty("deixis.store").orNull != "play") proguardFiles(rootProject.file("android/proguard-airplay.pro"))
            // Без ключа (проверка на эмуляторе) релиз подписывается отладочным ключом; выпуск без ключа не проходит проверку в release.yml.
            signingConfig = signingConfigs.getByName(if (keystore != null) "release" else "debug")
        }
    }
    // Отдельный APK под каждый тип процессора (в 3–4 раза меньше) и общий для любого устройства.
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    packaging { resources { excludes += setOf("META-INF/INDEX.LIST", "META-INF/DEPENDENCIES", "META-INF/*.kotlin_module", "META-INF/versions/9/OSGI-INF/MANIFEST.MF") } }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":android:receiver"))
    implementation(libs.activity.compose)
}

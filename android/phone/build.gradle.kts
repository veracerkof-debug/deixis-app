plugins {
    id("com.android.application")
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Версия из метки релиза (v1.2.3 → 1.2.3); без метки — 0.1.0.
val deixisVersion = System.getenv("DEIXIS_VERSION")?.removePrefix("v") ?: "0.1.0"
// versionCode = major·1 000 000 + minor·1 000 + patch. Прежняя схема (major·10 000 + minor·100 + patch) совпадала у 0.10.100 и 0.11.0 —
// установка отказалась бы «понижать»; новая не меньше прежней для любой версии (выпущенные коды не уменьшаются), а minor и patch
// теперь до 999. Больше — сборка останавливается, а не выпускает код, который столкнётся с другим. Откат — только новой версией с новым номером.
val deixisVersionCode = deixisVersion.split('.', '-').take(3).map { it.toIntOrNull() ?: 0 }.let { v ->
    val major = v.getOrElse(0) { 0 }; val minor = v.getOrElse(1) { 0 }; val patch = v.getOrElse(2) { 0 }
    require(minor in 0..999 && patch in 0..999 && major in 0..2000) { "Версия $deixisVersion не помещается в versionCode: minor и patch до 999, major до 2000" }
    (major * 1_000_000 + minor * 1_000 + patch).coerceAtLeast(1)
}

// Версия программы: standard (Deixis), education (Deixis Education, умная доска), teacher (Deixis Teacher), student (Deixis Student), dev (Deixis Dev). Задаётся сборкой (DEIXIS_EDITION).
val deixisEdition = System.getenv("DEIXIS_EDITION")?.lowercase()?.takeIf { it in setOf("standard", "education", "teacher", "student", "dev") } ?: "standard"

android {
    namespace = "app.deixis.phone"
    compileSdk = 36
    defaultConfig {
        // У каждой версии свой пакет: все три ставятся на одно устройство рядом, данные у каждой свои.
        applicationId = when (deixisEdition) { "education" -> "app.deixis.edu"; "teacher" -> "app.deixis.teacher"; "student" -> "app.deixis.student"; "dev" -> "app.deixis.dev"; else -> "app.deixis.phone" }
        buildConfigField("String", "EDITION", "\"$deixisEdition\"")
        manifestPlaceholders["appLabel"] = when (deixisEdition) { "education" -> "Deixis Education"; "teacher" -> "Deixis Teacher"; "student" -> "Deixis Student"; "dev" -> "Deixis Dev"; else -> "Deixis" }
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
    buildFeatures { compose = true; buildConfig = true }
    // Пульт — общий с компьютером (pult/): здесь к нему добавляется только Android.
    sourceSets["main"].java.srcDir("../../pult/src/main/kotlin")
    // Dev: учебник «Интерактивный русский» вшит в сборку (devAssets), чтобы он был без интернета и без GitHub.
    if (deixisEdition == "dev") sourceSets["main"].assets.srcDir("src/devAssets")
    packaging { resources { excludes += setOf("META-INF/INDEX.LIST", "META-INF/DEPENDENCIES", "META-INF/*.kotlin_module", "META-INF/versions/9/OSGI-INF/MANIFEST.MF") } }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":android:receiver"))
    implementation(libs.activity.compose)
    // Сканер QR: камера (CameraX, Apache-2.0) и разбор кода (zxing, Apache-2.0); кадры не сохраняются и никуда не уходят.
    implementation(libs.camera.core); implementation(libs.camera.camera2); implementation(libs.camera.lifecycle); implementation(libs.camera.view)
    implementation(libs.zxing)

    testImplementation(libs.kotlin.test.junit)
}

// Данные прошлых версий (testdata/compat): новая сборка обязана их прочитать.
android.testOptions.unitTests.all { it.systemProperty("deixis.compat", rootProject.file("testdata/compat").path) }

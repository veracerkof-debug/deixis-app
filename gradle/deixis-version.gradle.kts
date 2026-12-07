// Общая схема версии приложений Android (телефон, ТВ): подключается из android/*/build.gradle.kts.
// Версия из метки релиза (v1.2.3 → 1.2.3); без метки — 0.1.0.
val ver = System.getenv("DEIXIS_VERSION")?.removePrefix("v") ?: "0.1.0"
// versionCode = major·1 000 000 + minor·1 000 + patch. Прежняя схема (major·10 000 + minor·100 + patch) совпадала у 0.10.100 и 0.11.0 —
// установка отказалась бы «понижать»; новая не меньше прежней для любой версии (выпущенные коды не уменьшаются), а minor и patch
// теперь до 999. Больше — сборка останавливается, а не выпускает код, который столкнётся с другим. Откат — только новой версией с новым номером.
val code = ver.split('.', '-').take(3).map { it.toIntOrNull() ?: 0 }.let { v ->
    val major = v.getOrElse(0) { 0 }; val minor = v.getOrElse(1) { 0 }; val patch = v.getOrElse(2) { 0 }
    require(minor in 0..999 && patch in 0..999 && major in 0..2000) { "Версия $ver не помещается в versionCode: minor и patch до 999, major до 2000" }
    (major * 1_000_000 + minor * 1_000 + patch).coerceAtLeast(1)
}
extra["deixisVersion"] = ver
extra["deixisVersionCode"] = code

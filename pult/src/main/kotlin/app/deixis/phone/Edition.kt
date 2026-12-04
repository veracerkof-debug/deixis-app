package app.deixis.phone

/**
 * Версия программы. [STANDARD] — Deixis: показ, библиотека, Библия (по желанию), без учебника. [EDUCATION] — Deixis Education: учебник
 * в центре, без церковного раздела, роли учителя и ученика. [DEV] — версия автора: всё включено, для проверок и откатов.
 * Определяется сборкой (Android — `-Pdeixis.edition`, компьютер — `-Ddeixis.edition`), в самой программе не переключается.
 */
enum class Edition(val id: String, val appName: String) {
    STANDARD("standard", "Deixis"), EDUCATION("education", "Deixis Education"), DEV("dev", "Deixis Dev");

    /** Учебник, уроки и живые викторины. */
    val textbook: Boolean get() = this != STANDARD
    /** Церковный раздел (Библия, Holyrics). */
    val church: Boolean get() = this != EDUCATION
    /** Роли «учитель» и «ученик». */
    val roles: Boolean get() = this == EDUCATION || this == DEV

    companion object {
        fun of(id: String?): Edition = entries.firstOrNull { it.id == id?.lowercase() } ?: STANDARD
    }
}

/** Роль в версии Education: учитель управляет всем, ученик — только пользователь (доклады, участие в играх, чтение). */
enum class UserRole { TEACHER, STUDENT }

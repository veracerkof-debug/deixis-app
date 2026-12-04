package app.deixis.phone

/**
 * Версия программы. [STANDARD] — Deixis: показ, библиотека, Библия (по желанию), без учебника. [EDUCATION] — Deixis Education: учебник
 * в центре, без церковного раздела, роли учителя и ученика. [TEACHER] и [STUDENT] — раздача учебника и класс: роль задана программой. [DEV] — версия автора: всё включено, для проверок и откатов.
 * Определяется сборкой (Android — `-Pdeixis.edition`, компьютер — `-Ddeixis.edition`), в самой программе не переключается.
 */
enum class Edition(val id: String, val appName: String) {
    STANDARD("standard", "Deixis"), EDUCATION("education", "Deixis Education"), TEACHER("teacher", "Deixis Teacher"), STUDENT("student", "Deixis Student"), DEV("dev", "Deixis Dev");

    /** Учебник, уроки и живые викторины. */
    val textbook: Boolean get() = this != STANDARD
    /** Церковный раздел (Библия, Holyrics). */
    val church: Boolean get() = this == STANDARD || this == DEV
    /** Учебник включён всегда и не выключается (умная доска, учитель, ученик). */
    val textbookFixed: Boolean get() = this == EDUCATION || this == TEACHER || this == STUDENT
    /** Роль выбирается при регистрации и переключается в настройках (Education и Dev). */
    val roles: Boolean get() = this == EDUCATION || this == DEV
    /** Роль задана самой программой: Deixis Teacher — учитель, Deixis Student — ученик. */
    val fixedRole: UserRole? get() = when (this) { TEACHER -> UserRole.TEACHER; STUDENT -> UserRole.STUDENT; else -> null }

    companion object {
        fun of(id: String?): Edition = entries.firstOrNull { it.id == id?.lowercase() } ?: STANDARD
    }
}

/** Роль в версии Education: учитель управляет всем, ученик — только пользователь (доклады, участие в играх, чтение). */
enum class UserRole { TEACHER, STUDENT }

/** Что роль вправе видеть. Ученик — чистый пользователь: всё «управленческое» (чужие экраны, данные, уроки, ведение игры) — только учителю. */
enum class RoleFeature { SCREEN_MANAGE, BACKUPS, DIAGNOSTICS, LESSON_EDIT, QUIZ_HOST }

object RoleAccess {
    /** Учитель видит всё; ученик — ничего из [RoleFeature]. Вне Education роли нет (там `role` всегда TEACHER). */
    fun can(role: UserRole, f: RoleFeature): Boolean = role == UserRole.TEACHER
}

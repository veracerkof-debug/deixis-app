package app.deixis.core.classroom

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Правка класса учителем: ники, исключение, запрет смены. */
class ClassNickTest {

    @Test
    fun teacherNickSurvivesRejoinWithAnotherName() {
        val r = Room()
        r.join("a", "Вася")
        assertEquals("Васька-пират", r.s.rename("a", "  Васька-пират "))
        val again = assertIs<JoinOut.Joined>(r.s.join(JoinIn(r.s.code, "a", "Вася")))
        assertEquals("Васька-пират", again.name)
        assertTrue(again.nameByTeacher)
        assertEquals("Васька-пират", r.s.roster().single().second)
        assertTrue(r.s.events().any { it.kind == ClassEventKind.RENAMED && it.detail == "Вася" })
    }

    @Test
    fun studentCannotRenameBackAndClassLockStopsEveryone() {
        val r = Room()
        val a = r.join("a", "Вася")
        val b = r.join("b", "Петя")
        r.s.rename("a", "Тихоня")
        val back = r.s.studentRename(NickIn("a", a.key, "Вася"))
        assertEquals("locked", back.error)
        assertEquals("Тихоня", back.name)
        assertTrue(back.byTeacher)
        // Не заданный учителем ник ученик меняет сам, пока класс открыт.
        assertEquals("Пётр", r.s.studentRename(NickIn("b", b.key, "Пётр")).name)
        r.s.lockNames(true)
        assertEquals("locked", r.s.studentRename(NickIn("b", b.key, "Другой")).error)
        assertEquals("Пётр", r.s.me("b", b.key).name)
        r.s.lockNames(false)
        assertEquals("Другой", r.s.studentRename(NickIn("b", b.key, "Другой")).name)
        // Актуальный ник ученик получает по /me.
        assertEquals("Тихоня", r.s.me("a", a.key).name)
    }

    @Test
    fun nickValidationAndDuplicates() {
        val r = Room()
        r.join("a", "Анна"); r.join("b", "Борис")
        assertNull(r.s.rename("a", "   "))
        assertNull(r.s.rename("a", "x".repeat(25)))
        assertNull(r.s.rename("a", "до\u0007свидания"))
        assertNull(r.s.rename("нет", "Кто-то"))
        assertEquals("x".repeat(24), r.s.rename("a", "x".repeat(24)))
        // Дубль чужого ника — суффикс, регистр не важен.
        assertEquals("Анна", r.s.rename("a", "Анна"))
        assertEquals("анна 2", r.s.rename("b", "анна"))
        r.join("c", "Света")
        assertEquals("Анна 3", r.s.rename("c", "Анна"))
        // Длинный ник с дублем не вылезает за предел.
        r.s.rename("a", "y".repeat(24))
        assertEquals("y".repeat(22) + " 2", r.s.rename("b", "y".repeat(24)))
    }

    @Test
    fun kickClosesSessionAndEntryUntilAllowed() {
        val r = Room()
        val a = r.join("a", "Анна")
        r.s.assign(task(listOf(single("q1", "Вопрос?", "Да", "Нет"))))
        r.ask(a, "a")
        assertTrue(r.s.kick("a"))
        assertFalse(r.s.kick("a"))
        assertEquals(QuestionOut.Error("unknown_student"), r.q(a, "a"))
        assertEquals("unknown_student", r.s.me("a", a.key).error)
        assertEquals(JoinOut.Error("kicked"), r.s.join(JoinIn(r.s.code, "a", "Анна")))
        assertTrue(r.s.roster().isEmpty())
        assertTrue(r.s.students().single().kicked)
        // Имя исключённого свободно.
        assertIs<JoinOut.Joined>(r.s.join(JoinIn(r.s.code, "b", "Анна")))
        assertTrue(r.s.allow("a"))
        val back = assertIs<JoinOut.Joined>(r.s.join(JoinIn(r.s.code, "a", "Борис")))
        assertIs<QuestionOut.Question>(r.q(back, "a"))
        assertEquals(
            listOf(ClassEventKind.KICKED, ClassEventKind.KICKED, ClassEventKind.ALLOWED),
            r.s.events().map { it.kind }.filter { it == ClassEventKind.KICKED || it == ClassEventKind.ALLOWED },
        )
    }
}

package app.deixis.phone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EditionTest {
    @Test fun editions() {
        assertTrue(Edition.STANDARD.church); assertFalse(Edition.STANDARD.textbook)
        for (e in listOf(Edition.EDUCATION, Edition.TEACHER, Edition.STUDENT)) { assertFalse(e.church, e.id); assertTrue(e.textbookFixed, e.id) }
        assertEquals(UserRole.STUDENT, Edition.STUDENT.fixedRole)
        assertEquals(UserRole.TEACHER, Edition.TEACHER.fixedRole)
        assertNull(Edition.EDUCATION.fixedRole); assertTrue(Edition.EDUCATION.roles); assertTrue(Edition.DEV.roles)
        assertEquals(Edition.TEACHER, Edition.of("teacher"))
        assertEquals(Edition.STANDARD, Edition.of("nope"))
    }
}

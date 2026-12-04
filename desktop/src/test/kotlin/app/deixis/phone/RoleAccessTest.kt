package app.deixis.phone

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RoleAccessTest {
    @Test
    fun teacherSeesEverything() {
        for (f in RoleFeature.entries) assertTrue(RoleAccess.can(UserRole.TEACHER, f), f.name)
    }

    @Test
    fun studentSeesNoManagement() {
        for (f in RoleFeature.entries) assertFalse(RoleAccess.can(UserRole.STUDENT, f), f.name)
    }

    @Test
    fun onlyRoleEditionsHaveStudents() {
        assertFalse(Edition.STANDARD.roles)
        assertTrue(Edition.EDUCATION.roles && Edition.DEV.roles)
    }
}

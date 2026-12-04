package app.deixis.core

import kotlin.test.Test
import kotlin.test.assertEquals

class EditionUpdatesTest {
    @Test fun tagEdition() {
        assertEquals("", editionOfTag("v0.10.49"))
        assertEquals("teacher", editionOfTag("v0.10.49-teacher"))
        assertEquals("dev", editionOfTag("v0.10.49-dev"))
        assertEquals("teacher", editionSuffix("teacher"))
        assertEquals("", editionSuffix("standard"))
    }

    @Test fun teacherApk() {
        val r = Release("1.0.0", "v1.0.0-teacher", true, "", listOf(ReleaseAsset("Deixis-Teacher-1.0.0-all.apk", "u", 1, null), ReleaseAsset("Deixis-1.0.0-all.apk", "u2", 1, null)))
        assertEquals("u", pickAsset(r, UpdateTarget.PHONE, emptyList(), "teacher")?.url)
        assertEquals("u2", pickAsset(r, UpdateTarget.PHONE, emptyList(), "")?.url)
    }
}

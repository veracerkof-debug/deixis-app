package app.deixis.core

import kotlin.test.Test
import kotlin.test.assertEquals

class EditionUpdatesTest {
    @Test fun tagEdition() {
        assertEquals("", editionOfTag("v0.10.49"))
        assertEquals("edu", editionOfTag("v0.10.49-edu"))
        assertEquals("dev", editionOfTag("v0.10.49-dev"))
        assertEquals("edu", editionSuffix("education"))
        assertEquals("", editionSuffix("standard"))
    }

    @Test fun educationApk() {
        val r = Release("1.0.0", "v1.0.0-edu", true, "", listOf(ReleaseAsset("Deixis-Education-1.0.0-all.apk", "u", 1, null), ReleaseAsset("Deixis-1.0.0-all.apk", "u2", 1, null)))
        assertEquals("u", pickAsset(r, UpdateTarget.PHONE, emptyList(), "edu")?.url)
        assertEquals("u2", pickAsset(r, UpdateTarget.PHONE, emptyList(), "")?.url)
    }
}

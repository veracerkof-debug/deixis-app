package app.deixis.core
import kotlin.test.Test
import kotlin.test.assertEquals

class PickAssetEditionTest {
    @Test fun devTagFindsDevApk() {
        val r = Release("0.10.53-dev", "v0.10.53-dev", true, "", listOf(
            ReleaseAsset("Deixis-Dev-0.10.53-all.apk", "u1", 1, null), ReleaseAsset("Deixis-Dev-0.10.53-arm64-v8a.apk", "u2", 1, null)))
        assertEquals("Deixis-Dev-0.10.53-arm64-v8a.apk", pickAsset(r, UpdateTarget.PHONE, listOf("arm64-v8a"), "dev")?.name)
        assertEquals("Deixis-Dev-0.10.53-all.apk", pickAsset(r, UpdateTarget.PHONE, emptyList(), "dev")?.name)
    }
}

class FallbackEditionTest {
    private fun json(tag: String) = """[{"tag_name":"$tag","prerelease":${tag.contains("-")},"assets":[]}]"""

    @Test
    fun fallbackFindsEditionAheadOfStableRelease() = kotlinx.coroutines.runBlocking {
        // Обычный выпуск 0.10.65, а Dev уже 0.10.69: запасной путь не должен остановиться на старом.
        val got = fallbackReleases("o/r", "dev") { url ->
            if (url.endsWith("/latest/download/release.json")) json("v0.10.65")
            else if (url.contains("/v0.10.69-dev/") || url.contains("/v0.10.65-dev/")) json(url.substringAfter("/download/").substringBefore("/"))
            else throw java.io.IOException("404")
        }
        assertEquals("v0.10.69-dev", got.single().tag)
    }

    @Test
    fun devFallbackFindsTheDevTagOfTheLatestVersion() = kotlinx.coroutines.runBlocking {
        val asked = ArrayList<String>()
        val got = fallbackReleases("o/r", "dev") { url ->
            asked += url
            when {
                url.endsWith("/latest/download/release.json") -> json("v0.10.56")
                url.contains("/v0.10.56-dev/") -> json("v0.10.56-dev")
                else -> throw java.io.IOException("404")
            }
        }
        assertEquals("v0.10.56-dev", got.single().tag)
    }

    @Test
    fun devFallbackStepsBackAndFailsLoudly() = kotlinx.coroutines.runBlocking {
        val got = fallbackReleases("o/r", "dev") { url -> if (url.endsWith("/latest/download/release.json")) json("v0.10.56") else if (url.contains("/v0.10.54-dev/")) json("v0.10.54-dev") else throw java.io.IOException("404") }
        assertEquals("v0.10.54-dev", got.single().tag)
        val err = runCatching { fallbackReleases("o/r", "dev") { url -> if (url.endsWith("/latest/download/release.json")) json("v0.10.56") else throw java.io.IOException("404") } }.exceptionOrNull()
        assertEquals(true, err is java.io.IOException)
    }

    @Test
    fun standardFallbackIsTheLatestRelease() = kotlinx.coroutines.runBlocking {
        assertEquals("v0.10.56", fallbackReleases("o/r", "") { json("v0.10.56") }.single().tag)
    }
}

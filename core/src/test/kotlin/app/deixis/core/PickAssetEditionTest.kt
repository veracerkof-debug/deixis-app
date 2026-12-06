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

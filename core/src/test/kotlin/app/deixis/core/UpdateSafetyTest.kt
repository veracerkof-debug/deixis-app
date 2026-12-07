package app.deixis.core

import java.io.File
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking

/** Обновление и раздача: сверка файла до отправки, итог установки, проверка склада, подпись входа Dev. */
class UpdateSafetyTest {

    // ---- сверка APK с экраном до передачи ----

    @Test
    fun apkNamesGiveEditionAndVersion() {
        assertEquals("" to "0.10.64", apkKindOfName("Deixis-0.10.64-all.apk"))
        assertEquals("dev" to "0.10.64", apkKindOfName("Deixis-Dev-0.10.64-arm64-v8a.apk"))
        assertEquals("tv" to "0.10.64", apkKindOfName("Deixis-TV-0.10.64-all.apk"))
        assertEquals("edu" to "0.10.64", apkKindOfName("Deixis-Education-0.10.64-all.apk"))
        assertNull(apkKindOfName("setup.apk"))
    }

    @Test
    fun wrongEditionOrOlderVersionIsRefusedBeforeSending() {
        // Dev-экран, файл обычного Deixis.
        assertNotNull(checkUpdatePackage("Deixis-0.10.65-all.apk", "0.10.65", "android-tv", "dev", "0.10.64"))
        // Свой файл — можно.
        assertNull(checkUpdatePackage("Deixis-Dev-0.10.65-all.apk", "0.10.65", "android-screen", "dev", "0.10.64"))
        // Старее установленной.
        val old = checkUpdatePackage("Deixis-Dev-0.10.60-all.apk", "0.10.60", "android-screen", "dev", "0.10.64")
        assertNotNull(old); assertTrue("старее" in old)
        // Файл ТВ на не-ТВ.
        assertNotNull(checkUpdatePackage("Deixis-TV-0.10.65-all.apk", "0.10.65", "android-screen", "", "0.10.64"))
        // Экран не сообщил версию программы (старый): по редакции не судим, ТВ-файл на ТВ проходит.
        assertNull(checkUpdatePackage("Deixis-TV-0.10.65-all.apk", "0.10.65", "android-tv", "", "0.10.64"))
        // Имя файла не совпадает с версией.
        assertNotNull(checkUpdatePackage("Deixis-0.10.65-all.apk", "0.10.66", "android-tv", "standard", "0.10.64"))
        // Сборка проверок (0.1.0) обновляется чем угодно; компьютерные файлы проверяются только по версии.
        assertNull(checkUpdatePackage("Deixis-0.10.65.deb", "0.10.65", "linux", "", "0.10.64"))
        assertNotNull(checkUpdatePackage("Deixis-0.10.60.msi", "0.10.60", "windows", "", "0.10.64"))
    }

    // ---- итог установки ----

    private fun st(phase: String, current: String = "0.10.64", error: String? = null) = UpdateState(current, phase = phase, error = error)

    @Test
    fun installOutcomeDistinguishesConfirmErrorAndDone() {
        assertEquals(InstallStage.CONFIRM, installOutcomeOf(st("confirm"), "0.10.65", false).stage)
        assertEquals(InstallStage.INSTALLING, installOutcomeOf(st("installing"), "0.10.65", false).stage)
        val e = installOutcomeOf(st("ready", error = "Установка отменена"), "0.10.65", false)
        assertEquals(InstallStage.ERROR, e.stage); assertEquals("Установка отменена", e.text)
        assertEquals(InstallStage.DONE, installOutcomeOf(st("idle", current = "0.10.65"), "0.10.65", true).stage)
        assertEquals(InstallStage.RESTARTING, installOutcomeOf(null, "0.10.65", true).stage)
    }

    @Test
    fun watchInstallFollowsTheScreenUntilDone() = runBlocking {
        val answers = ArrayDeque(listOf(st("idle"), st("installing"), st("confirm"), null, null, st("idle", current = "0.10.65")))
        val stages = mutableListOf<InstallStage>()
        val r = watchInstall("0.10.65", { answers.removeFirstOrNull() }, { stages += it.stage }, timeoutMs = 5_000, intervalMs = 5)
        assertEquals(InstallStage.DONE, r.stage)
        assertTrue(InstallStage.CONFIRM in stages && InstallStage.RESTARTING in stages, stages.toString())
    }

    @Test
    fun watchInstallReportsAScreenError() = runBlocking {
        val r = watchInstall("0.10.65", { st("error", error = "Файл обновления подписан другим ключом") }, timeoutMs = 2_000, intervalMs = 5)
        assertEquals(InstallStage.ERROR, r.stage)
        assertTrue("ключом" in r.text)
    }

    @Test
    fun updaterShowsConfirmPhase() {
        val dir = createTempDirectory("conf").toFile()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val u = Updater("0.10.64", UpdateTarget.TV, dir, scope) { _, _ -> }
        val f = File(dir, "x.apk").apply { writeBytes(ByteArray(3)) }
        assertTrue(u.installPackage(f, "0.10.65"))
        assertEquals("installing", u.state.value.phase)
        u.installAwaitingConfirm()
        assertEquals("confirm", u.state.value.phase)
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    // ---- склад: .part, размер, SHA-256 ----

    private class Src(private val body: ByteArray, private val cut: Boolean = false) : ReleaseSource {
        override suspend fun releases(): List<Release> = emptyList()
        override suspend fun text(url: String): String = "${sha(body)}  Deixis-0.10.65-all.apk\n"
        override suspend fun download(url: String, dest: File, onProgress: (Long) -> Unit) { dest.writeBytes(if (cut) body.copyOf(body.size / 2) else body) }
        companion object {
            fun sha(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
        }
    }

    private fun release(body: ByteArray, withSha: Boolean = true) = Release(
        "0.10.65", "v0.10.65", false, "",
        listOf(ReleaseAsset("Deixis-0.10.65-all.apk", "mem://a", body.size.toLong(), if (withSha) Src.sha(body) else null), ReleaseAsset(Updater.SUMS, "mem://sums", 10, null)),
    )

    @Test
    fun storeKeepsOnlyVerifiedFiles() = runBlocking {
        val body = ByteArray(1000) { it.toByte() }
        val dir = createTempDirectory("store").toFile()
        val dest = File(dir, "0.10.65/Deixis-0.10.65-all.apk")
        val r = release(body)
        assertTrue(fetchVerified(Src(body), r, r.assets[0], dest))
        assertTrue(dest.isFile && !File(dest.path + ".part").exists())
        // Целый файл повторно не качается.
        assertFalse(fetchVerified(Src(ByteArray(1)), r, r.assets[0], dest))
        // Оборванная загрузка: файл под настоящим именем не появляется, .part убран.
        val bad = File(dir, "0.10.66/Deixis-0.10.65-all.apk")
        assertFailsWith<java.io.IOException> { fetchVerified(Src(body, cut = true), r, r.assets[0], bad) }
        assertFalse(bad.exists()); assertFalse(File(bad.path + ".part").exists())
        // Неверная сумма — отказ; повреждённый старый файл на складе перекачивается.
        File(dest.path).writeBytes(ByteArray(1000))
        assertTrue(fetchVerified(Src(body), r, r.assets[0], dest))
        assertEquals(Src.sha(body), sha256File(dest))
    }

    @Test
    fun storeTakesTheSumFromShaSumsAndRefusesWhenNothingToCheck() = runBlocking {
        val body = ByteArray(500) { (it * 3).toByte() }
        val dir = createTempDirectory("store2").toFile()
        val r = release(body, withSha = false)
        assertTrue(fetchVerified(Src(body), r, r.assets[0], File(dir, "a.apk")))
        val none = Release("0.10.65", "v0.10.65", false, "", listOf(ReleaseAsset("Deixis-0.10.65-all.apk", "mem://a", 0, null)))
        assertFailsWith<java.io.IOException> { fetchVerified(Src(body), none, none.assets[0], File(dir, "b.apk")) }
    }

    // ---- подпись входа Dev ----

    private val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val priv = Base64.getEncoder().encodeToString(kp.private.encoded)
    private val pub = Base64.getEncoder().encodeToString(kp.public.encoded)

    @Test
    fun boundProofWorksOnlyOnItsScreenAndOnlyOnce() {
        val p = assertNotNull(DevAuth.proof(priv, "Алексей", "screen-A", 1_000_000))
        assertTrue(p.startsWith("dev2:"))
        val replay = DevAuth.Replay()
        assertFalse(DevAuth.verify("Алексей", p, 1_000_000, pub, screenId = "screen-B", replay = replay), "чужой экран")
        assertFalse(DevAuth.verify("Алексей", p, 1_000_000, pub, screenId = null), "экран без кода такой вид не принимает")
        assertTrue(DevAuth.verify("Алексей", p, 1_000_000, pub, screenId = "screen-A", replay = replay))
        assertFalse(DevAuth.verify("Алексей", p, 1_000_000 + 1_000, pub, screenId = "screen-A", replay = replay), "повтор")
        assertFalse(DevAuth.verify("Другой", p, 1_000_000, pub, screenId = "screen-A"), "другой отправитель")
        assertFalse(DevAuth.verify("Алексей", p, 1_000_000 + 10 * 60_000, pub, screenId = "screen-A"), "поздно")
    }

    @Test
    fun oldFormatStillWorksAndReplayIsStopped() {
        val p = assertNotNull(DevAuth.proof(priv, "Алексей", 1_000_000))
        val replay = DevAuth.Replay()
        assertTrue(DevAuth.verify("Алексей", p, 1_000_000, pub, screenId = "x", replay = replay))
        assertFalse(DevAuth.verify("Алексей", p, 1_000_000, pub, screenId = "x", replay = replay))
    }

    @Test
    fun proofFormatFollowsScreenVersion() {
        assertNull(DevAuth.proofFor(priv, "a", "id", "0.10.58"), "старый экран посчитает неверным PIN")
        assertTrue(DevAuth.proofFor(priv, "a", "id", "0.10.60")!!.startsWith("dev:"))
        assertTrue(DevAuth.proofFor(priv, "a", "id", "0.10.65")!!.startsWith("dev2:"))
        assertTrue(DevAuth.proofFor(priv, "a", "id", DEV_BUILD_VERSION)!!.startsWith("dev2:"))
        assertTrue(DevAuth.proofFor(priv, "a", "id", "")!!.startsWith("dev:"))
    }

    @Test
    fun keyIsCheckedWhenSaved() {
        val pem = "-----BEGIN PRIVATE KEY-----\n" + priv.chunked(64).joinToString("\n") + "\n-----END PRIVATE KEY-----\n"
        assertEquals(priv, DevAuth.normalizeKey(pem))
        assertNull(DevAuth.keyError(DevAuth.normalizeKey(pem), pub))
        assertNotNull(DevAuth.keyError("не ключ", pub))
        val other = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        assertNotNull(DevAuth.keyError(Base64.getEncoder().encodeToString(other.private.encoded), pub))
    }
}

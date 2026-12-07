package app.deixis.phone

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Глубинная синхронизация своих устройств (вынесено из Controller без изменения поведения).
 * Работает только при включённом тумблере и заданном ключе экосистемы: сервер для своих устройств, поиск их в сети
 * и обмен — раз в [SYNC_EVERY_MS] и сразу, когда в сети появляется новое устройство. Новых служб Android не заводится:
 * всё идёт, пока приложение живо (служба связи с экранами у него и так есть).
 */
internal class DeepSync(
    private val scope: CoroutineScope,
    private val platform: Platform,
    private val deviceName: String,
    private val settings: StateFlow<AppSettings>,
    private val setSettings: ((AppSettings) -> AppSettings) -> Unit,
    private val syncStore: () -> PultSyncStore,
    private val multicastOn: () -> Unit,
    private val multicastOff: () -> Unit,
    /** Запись обмена в журнал устройств (только Deixis Dev). */
    private val noteSynced: (peer: String) -> Unit,
) {
    /** Итог последнего обмена и идёт ли он сейчас. */
    val state = MutableStateFlow(Controller.SyncState())
    /** Записи, что ждут согласия оператора (тяжелее 100 МБ) или места у принимающего устройства. */
    val waiting = MutableStateFlow<List<app.deixis.core.sync.WaitingItem>>(emptyList())

    private val kick = Channel<Unit>(Channel.CONFLATED)
    private val approved = mutableSetOf<String>()
    @Volatile private var peers: List<app.deixis.core.sync.FoundSyncPeer> = emptyList()

    /** «Синхронизировать»: обменяться сейчас; ждущее согласия (тяжелее 100 МБ) — принять. */
    fun now(approveWaiting: Boolean = true) {
        if (approveWaiting) synchronized(approved) { approved += waiting.value.map { it.entry.id } }
        kick.trySend(Unit)
    }

    fun start() {
        scope.launch {
            settings.map { it.deepSync && app.deixis.core.Ecosystem.valid(it.ecosystemKey) }.distinctUntilChanged().collectLatest { on ->
                state.value = Controller.SyncState()
                waiting.value = emptyList()
                // i18n:off
                if (on) runCatching { run() }.onFailure { if (it !is kotlinx.coroutines.CancellationException) app.deixis.diag.Log.w("sync", "синхронизация остановлена", it) }
                // i18n:on
            }
        }
    }

    private suspend fun run() = withContext(Dispatchers.IO) {
        if (settings.value.deviceUid.isEmpty()) withContext(Dispatchers.Main) { setSettings { it.copy(deviceUid = "dx-" + Store.newId() + Store.newId()) } }
        val uid = settings.value.deviceUid
        val key = { settings.value.ecosystemKey.takeIf { app.deixis.core.Ecosystem.valid(it) } }
        val tmp = File(platform.cacheDir, "sync").apply { mkdirs() }
        val name = settings.value.deviceLabel.ifEmpty { deviceName }
        val store = syncStore()
        val host = app.deixis.core.sync.SyncHost(store, key, uid, name, tmpDir = tmp)
        val client = app.deixis.core.sync.SyncClient(store, key, uid, tmpDir = tmp, findPeers = { peers })
        multicastOn()
        try {
            host.start()
            val watcher = launch {
                while (true) {
                    runCatching {
                        app.deixis.core.sync.SyncDiscovery.browse().collect { list ->
                            val known = peers.map { it.id }.toSet()
                            peers = list
                            if (list.any { it.id != uid && it.id !in known }) kick.trySend(Unit)
                        }
                    // i18n:off
                    }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else app.deixis.diag.Log.w("sync", "поиск своих устройств не удался", it) }
                    // i18n:on
                    delay(SYNC_RETRY_MS)
                }
            }
            val ticker = launch { while (true) { delay(SYNC_EVERY_MS); kick.trySend(Unit) } }
            kick.trySend(Unit)
            try {
                for (k in kick) cycle(client, uid)
            } finally { watcher.cancel(); ticker.cancel() }
        } finally {
            host.stop()
            client.close()
            peers = emptyList()
            multicastOff()
        }
    }

    private suspend fun cycle(client: app.deixis.core.sync.SyncClient, uid: String) {
        state.update { it.copy(running = true) }
        val approvedNow = synchronized(approved) { approved.toSet() }
        val reports = runCatching { client.syncAll(approvedNow) }.getOrDefault(emptyList())
        // Пир с другим ключом или не ответивший — не ошибка оператору: он просто не «свой».
        val ok = reports.filter { it.error == null }
        val wait = ok.flatMap { it.waiting }.distinctBy { it.entry.id to it.direction }
        synchronized(approved) { approved.retainAll(wait.map { it.entry.id }.toSet()) }
        waiting.value = wait
        if (platform.edition == Edition.DEV) ok.forEach { noteSynced(it.peer) }
        state.value = Controller.SyncState(false, System.currentTimeMillis(), ok.sumOf { it.pulled }, ok.sumOf { it.pushed }, ok.sumOf { it.failed }, ok.sumOf { it.conflicts }, peers.count { it.id != uid })
    }
}

private const val SYNC_EVERY_MS = 5 * 60_000L
private const val SYNC_RETRY_MS = 30_000L

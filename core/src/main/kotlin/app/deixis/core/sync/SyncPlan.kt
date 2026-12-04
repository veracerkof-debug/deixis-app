package app.deixis.core.sync

/** Порог «само»: всё, что не тяжелее, передаётся без вопросов. Тяжелее — только по согласию оператора. */
const val SYNC_AUTO_LIMIT_BYTES: Long = 100L * 1024 * 1024

enum class SyncDirection { PULL, PUSH }

/** Почему запись ждёт: тяжелее порога без согласия или не хватает памяти у принимающей стороны. */
enum class WaitReason { TOO_BIG, NO_SPACE }

/**
 * Что передать. [entry] — запись победившей стороны; [replaces] — живая запись проигравшей стороны, если она есть:
 * её содержимое перед заменой сохраняется копией.
 */
data class PlanItem(val entry: SyncEntry, val replaces: SyncEntry? = null)

/** Запись, которая не передаётся сама: ждёт согласия оператора ([WaitReason.TOO_BIG]) или места ([WaitReason.NO_SPACE]). */
data class WaitingItem(val entry: SyncEntry, val direction: SyncDirection, val reason: WaitReason)

/**
 * План синхронизации с одним пиром. [pull] — взять у пира, [push] — отдать пиру, [waiting] — ждёт согласия или места,
 * [conflicts] — id записей с одинаковым временем правки и разным содержимым (решено однозначно, см. [decide]).
 */
data class SyncPlan(
    val pull: List<PlanItem> = emptyList(),
    val push: List<PlanItem> = emptyList(),
    val waiting: List<WaitingItem> = emptyList(),
    val conflicts: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = pull.isEmpty() && push.isEmpty() && waiting.isEmpty()

    /** Чья запись победила. [NONE] — одинаковы, передавать нечего. */
    enum class Side { LOCAL, REMOTE, NONE }

    companion object {
        /**
         * Решение для одной пары записей (одна из сторон может отсутствовать). Правило одно: последняя правка побеждает,
         * удаление — такая же правка (новее живой записи — удаляет, старее — запись «воскресает»).
         * Время одинаково, а содержимое разное: побеждает метка удаления, иначе бо́льший отпечаток. Оба устройства
         * считают одинаково, поэтому после обмена сходятся.
         */
        fun decide(local: SyncEntry?, remote: SyncEntry?): Side {
            if (local == null) return if (remote == null) Side.NONE else Side.REMOTE
            if (remote == null) return Side.LOCAL
            if (local.deleted && remote.deleted) return Side.NONE
            if (!local.deleted && !remote.deleted && local.sha256 == remote.sha256) return Side.NONE
            return when {
                local.modified > remote.modified -> Side.LOCAL
                local.modified < remote.modified -> Side.REMOTE
                local.deleted != remote.deleted -> if (local.deleted) Side.LOCAL else Side.REMOTE
                local.sha256 >= remote.sha256 -> Side.LOCAL
                else -> Side.REMOTE
            }
        }

        /** Принимать ли пришедшую запись [incoming] поверх своей [local] (для сервера при push). */
        fun incomingWins(local: SyncEntry?, incoming: SyncEntry): Boolean = decide(local, incoming) == Side.REMOTE

        /**
         * Сравнивает манифесты и говорит, что передать. Чистая функция.
         * - Новее побеждает ([decide]); удаления переносятся метками (метка ничего не весит).
         * - Живая запись тяжелее [autoLimit] ждёт согласия, пока её id не в [approved].
         * - Память принимающей стороны ([SyncManifest.freeBytes]) не превышается: не влезающее ждёт, меньшее берётся раньше;
         *   замена учитывает размер заменяемого.
         */
        fun diff(
            local: SyncManifest,
            remote: SyncManifest,
            autoLimit: Long = SYNC_AUTO_LIMIT_BYTES,
            approved: Set<String> = emptySet(),
        ): SyncPlan {
            val l = local.entries.associateBy { it.id }
            val r = remote.entries.associateBy { it.id }
            val pull = mutableListOf<Pair<SyncEntry, SyncEntry?>>()
            val push = mutableListOf<Pair<SyncEntry, SyncEntry?>>()
            val conflicts = mutableListOf<String>()
            for (id in (l.keys + r.keys).sorted()) {
                val a = l[id]
                val b = r[id]
                val side = decide(a, b)
                if (a != null && b != null && a.modified == b.modified && side != Side.NONE) conflicts += id
                when (side) {
                    Side.REMOTE -> pull += b!! to a
                    Side.LOCAL -> push += a!! to b
                    Side.NONE -> Unit
                }
            }
            val waiting = mutableListOf<WaitingItem>()
            val pulled = admit(pull, SyncDirection.PULL, local.freeBytes, autoLimit, approved, waiting)
            val pushed = admit(push, SyncDirection.PUSH, remote.freeBytes, autoLimit, approved, waiting)
            return SyncPlan(pulled, pushed, waiting.sortedWith(compareBy({ it.direction }, { it.entry.id })), conflicts)
        }

        private fun admit(
            items: List<Pair<SyncEntry, SyncEntry?>>,
            dir: SyncDirection,
            free: Long,
            autoLimit: Long,
            approved: Set<String>,
            waiting: MutableList<WaitingItem>,
        ): List<PlanItem> {
            var left = free
            val out = mutableListOf<PlanItem>()
            // Метки удалений — первыми и бесплатно; живые — от меньших к большим, чтобы влезло больше.
            val ordered = items.sortedWith(compareBy({ !it.first.deleted }, { it.first.size }, { it.first.id }))
            for ((e, old) in ordered) {
                val replaces = old?.takeIf { !it.deleted }
                if (e.deleted) { out += PlanItem(e, replaces); continue }
                if (e.size > autoLimit && e.id !in approved) { waiting += WaitingItem(e, dir, WaitReason.TOO_BIG); continue }
                val need = (e.size - (replaces?.size ?: 0L)).coerceAtLeast(0L)
                if (need > left) { waiting += WaitingItem(e, dir, WaitReason.NO_SPACE); continue }
                left -= need
                out += PlanItem(e, replaces)
            }
            return out.sortedBy { it.entry.id }
        }
    }
}

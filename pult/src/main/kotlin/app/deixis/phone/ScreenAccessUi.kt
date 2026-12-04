package app.deixis.phone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import app.deixis.core.AccessPolicy
import kotlinx.coroutines.launch

/**
 * Доступ к экрану в сети, с пульта администратора: режим, свой PIN и ключ «Мои устройства». Нужно ТВ и проекторам, у которых нет клавиатуры.
 * Экран компьютера настраивается и на самом компьютере; у гостя и у старой версии экрана блока нет.
 */
@Composable
fun ScreenAccess(c: Controller, t: Target) {
    var pol by remember(t.id) { mutableStateOf<AccessPolicy?>(null) }
    LaunchedEffect(t.id) { pol = c.screenAccess(t) }
    val scope = rememberCoroutineScope()
    val p = pol ?: return
    val remote = remember(t.id, p.hashCode()) {
        object : AccessControl {
            var now = p
            override fun policy() = now
            override fun pin(): String = now.fixedPin.orEmpty()
            override fun set(next: AccessPolicy): Boolean {
                val pin = next.fixedPin.orEmpty()
                if (pin.isNotEmpty() && !Regex("^[0-9]{4,8}$").matches(pin)) return false
                now = next
                scope.launch { c.screenAccess(t, next)?.let { now = it } }
                return true
            }
        }
    }
    AccessBlock(remote, LocalUi.current)
}

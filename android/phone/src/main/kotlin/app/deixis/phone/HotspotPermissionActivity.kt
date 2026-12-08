package app.deixis.phone

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/** Прозрачное окно: спрашивает разрешение для своей сети (точки доступа) и сразу закрывается. */
class HotspotPermissionActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            val cb = pending; pending = null
            finish()
            cb?.invoke(ok)
        }
        ask.launch(hotspotPermission())
    }

    companion object {
        /** Кто ждёт ответа; один вопрос за раз. */
        @Volatile var pending: ((Boolean) -> Unit)? = null
    }
}

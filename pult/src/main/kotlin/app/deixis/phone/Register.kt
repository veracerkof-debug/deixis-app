package app.deixis.phone

import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** Первое знакомство: имя, никнейм, имя устройства и разделы. Внутренний ID устройства создаётся сам. */
@Composable
fun ColumnScope.RegisterSheet(c: Controller, ui: Ui, onLater: () -> Unit) {
    val st = c.settings.value
    var owner by remember { mutableStateOf(st.ownerName) }
    var nick by remember { mutableStateOf(st.nickname) }
    var device by remember { mutableStateOf(st.deviceLabel.ifEmpty { "" }) }
    var church by remember { mutableStateOf(st.church) }
    var education by remember { mutableStateOf(st.education) }
    Note(L.regNote, Modifier)
    Group(Modifier.padding(top = T.gap)) {
        Field(owner, L.regName) { owner = it }
        Sep()
        Field(nick, L.regNick) { nick = it }
        Sep()
        Field(device, L.regDevice) { device = it }
    }
    GHead(L.regModes)
    Group {
        SwitchRow(L.church, church, L.churchSub) { church = it }
        Sep()
        SwitchRow(L.education, education, L.educationSub) { education = it }
    }
    Btn(L.regDone, kind = BtnKind.TINT) {
        c.register(owner, nick, device)
        c.setSettings { it.copy(church = church, education = education) }
        ui.closeAll()
    }
    Btn(L.regLater) { onLater(); ui.closeAll() }
}

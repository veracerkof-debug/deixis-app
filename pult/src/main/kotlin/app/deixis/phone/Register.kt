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
    var role by remember { mutableStateOf(st.role) }
    val ed = c.platform.edition
    Note(L.regNote, Modifier)
    Group(Modifier.padding(top = T.gap)) {
        Field(owner, L.regName) { owner = it }
        Sep()
        Field(nick, L.regNick) { nick = it }
        Sep()
        Field(device, L.regDevice) { device = it }
    }
    if (ed.roles) {
        GHead(L.roleTitle)
        Group {
            Cell(L.roleTeacher, L.roleTeacherSub, if (role == UserRole.TEACHER) "check" else null, chevron = null, onClick = { role = UserRole.TEACHER })
            Sep()
            Cell(L.roleStudent, L.roleStudentSub, if (role == UserRole.STUDENT) "check" else null, chevron = null, onClick = { role = UserRole.STUDENT })
        }
    }
    if (ed.church || (ed.textbook && ed != Edition.EDUCATION)) {
        GHead(L.regModes)
        Group {
            if (ed.church) SwitchRow(L.church, church, L.churchSub) { church = it }
            if (ed.church && ed.textbook && ed != Edition.EDUCATION) Sep()
            if (ed.textbook && ed != Edition.EDUCATION) SwitchRow(L.education, education, L.educationSub) { education = it }
        }
    }
    Btn(L.regDone, kind = BtnKind.TINT) {
        c.register(owner, nick, device)
        c.setSettings { it.copy(church = church, education = education, role = role) }
        ui.closeAll()
    }
    Btn(L.regLater) { onLater(); ui.closeAll() }
}

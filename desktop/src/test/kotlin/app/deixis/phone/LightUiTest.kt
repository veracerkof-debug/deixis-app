package app.deixis.phone

import app.deixis.core.light.LightMode
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LightUiTest {
    private val cyrillic = Regex("[А-Яа-яЁё]")

    @AfterTest fun reset() = I18n.apply(null)

    @Test fun lightPageExistsOnlyInDev() {
        for (e in Edition.entries) assertEquals(e == Edition.DEV, lightTabVisible(e), e.id)
        assertEquals("light", AppTab.LIGHTS.icon)
    }

    @Test fun lightStringsHaveThreeLanguages() {
        for (lang in Lang.entries) {
            I18n.apply(lang.code)
            val all = listOf(
                L.tabLight, L.lightNone, L.lightSearching, L.lightAll, L.lightAllSub, L.lightOff, L.lightModes, L.lightColor, L.lightTemp,
                L.lightBrightness, L.lightSpeed, L.lightLuminaire, L.lightLuminaireSub, L.lightNote, L.lightWheelLabel, L.lightTempLabel,
                L.lightKelvin(2700), L.lightPercent(40), L.lightDeviceSub("X", 40), L.lightControlsFor("X"),
            ) + LightMode.entries.map { L.lightMode(it) }
            for (s in all) {
                assertTrue(s.isNotBlank(), lang.code)
                if (lang != Lang.RU) assertFalse(cyrillic.containsMatchIn(s), "${lang.code}: $s")
            }
            // Названия режимов различимы между собой и без обращения на «ты»/«вы» (у нас их нет вовсе).
            assertEquals(LightMode.entries.size, LightMode.entries.map { L.lightMode(it) }.toSet().size, lang.code)
        }
    }

    @Test fun lightTabTitleIsShort() {
        I18n.apply("ru")
        assertEquals("Свет", AppTab.LIGHTS.title)
    }
}

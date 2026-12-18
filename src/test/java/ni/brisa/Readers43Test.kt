package ni.brisa

import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class Readers43Test {
    @get:Rule val ui = createAndroidComposeRule<Main>()
    private val prefs
        get() = ui.activity.getSharedPreferences("usb_devices", 0)

    private var time = 100L

    private fun event(key: Int) = KeyEvent(100L, time++, KeyEvent.ACTION_DOWN, key, 0)

    private fun digit(c: Char) = KeyEvent.KEYCODE_NUMPAD_0 + (c - '0')

    private fun click(label: String) = ui.onNodeWithText(label).performScrollTo().performClick()

    @Test
    fun selectBothProbeAndReopen() {
        val desk = ui.activity
        val one = Reader("descriptor-a", "Escáner · HID 4", 4)
        val two = Reader("descriptor-b", "Escáner · HID 7", 7)
        val other = Reader("keyboard", "Teclado · HID 9", 9)
        val connected = mutableStateOf(listOf(one, two, other))
        val show = mutableStateOf(true)
        ui.runOnIdle {
            prefs.edit().clear().commit()
            desk.setContent { if (show.value) stack { ReaderPanel(desk, prefs, connected.value) } }
        }
        click("Elegir")
        click(one.label)
        click(two.label)
        ui.onNodeWithText(one.label).assertIsOn()
        ui.onNodeWithText(two.label).assertIsOn()
        ui.onNodeWithText(other.label).assertIsOff()
        ui.onNodeWithText("2 de 3 dispositivos activos").assertExists()
        click("Probar lectores")
        ui.runOnIdle {
            val probe = checkNotNull(desk.readerProbe)
            val scanner = HidScanner(desk)
            for (i in 0..3) {
                check(scanner.route(one.id, one.descriptor, event(digit("0012"[i])), probe))
                check(scanner.route(two.id, two.descriptor, event(digit("9860"[i])), probe))
                check(!scanner.route(other.id, other.descriptor, event(digit('3')), probe))
            }
            check(scanner.route(two.id, two.descriptor, event(KeyEvent.KEYCODE_TAB), probe))
            check(scanner.route(one.id, one.descriptor, event(KeyEvent.KEYCODE_ENTER), probe))
        }
        ui.onNodeWithText("2 de 2 con lectura").assertExists()
        ui.onNodeWithText("0012").assertExists()
        ui.onNodeWithText("9860").assertExists()
        click("Finalizar prueba")
        ui.runOnIdle {
            check(desk.readerProbe == null)
            show.value = false
        }
        ui.waitForIdle()
        ui.runOnIdle {
            connected.value = listOf(two)
            show.value = true
        }
        ui.onNodeWithText("1 de 1 dispositivos activos").assertExists()
        ui.runOnIdle { connected.value = listOf(one.copy(id = 11, label = "Nuevo puerto"), two) }
        ui.onNodeWithText("Nuevo puerto").assertIsOn()
        ui.onNodeWithText(two.label).assertIsOn()
        click(two.label)
        ui.onNodeWithText(two.label).assertIsOff()
        ui.onNodeWithText("Nuevo puerto").assertIsOn()
        check(ReaderChoice.load(prefs).selected == setOf(one.descriptor))
    }

    @Test
    fun preserve42AndSwitchMode() {
        val p = prefs
        p.edit().clear().putString("scanner", "first").commit()
        val before = ReaderChoice.load(p)
        check(
            before.mode == ReaderMode.SELECTED &&
                before.accepts("first") &&
                !before.accepts("other")
        )
        val both = before.toggle("other")
        both.save(p)
        val scanner = HidScanner(ui.activity)
        val codes = mutableListOf<Pair<Int, String>>()
        fun send(id: Int, desc: String, key: Int) =
            scanner.route(id, desc, event(key)) { reader, code -> codes.add(reader to code) }
        check(send(21, "first", digit('2')))
        check(send(22, "other", digit('0')))
        check(send(21, "first", KeyEvent.KEYCODE_ENTER))
        check(send(22, "other", KeyEvent.KEYCODE_NUMPAD_ENTER))
        check(codes == listOf(21 to "2", 22 to "0"))
        both.copy(mode = ReaderMode.OFF).save(p)
        check(!send(21, "first", digit('2')) && !send(22, "other", digit('0')))
        both.copy(mode = ReaderMode.AUTO).save(p)
        check(send(30, "external", digit('4')))
        ReaderChoice.load(p).copy(mode = ReaderMode.SELECTED).save(p)
        check(ReaderChoice.load(p) == both && !send(30, "external", KeyEvent.KEYCODE_ENTER))
    }

    @Test
    fun sameModelSeparateStreamsAndReconnect() {
        prefs.edit().clear().putString("scanner", "same-model").commit()
        val scanner = HidScanner(ui.activity)
        val results = mutableListOf<Pair<Int, String>>()
        fun key(id: Int, key: Int, desc: String = "same-model") =
            scanner.route(id, desc, event(key)) { reader, code -> results.add(reader to code) }
        for (i in 0..3) {
            key(17, digit("0102"[i]))
            key(24, digit("0034"[i]))
        }
        key(24, KeyEvent.KEYCODE_ENTER)
        key(17, KeyEvent.KEYCODE_TAB)
        check(results == listOf(24 to "0034", 17 to "0102"))
        key(17, digit('4'))
        check(!key(17, digit('3'), "different"))
        key(17, digit('5'))
        key(17, KeyEvent.KEYCODE_TAB)
        check(results.last() == 17 to "5")
    }
}

package ni.brisa

import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.room.Room
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class Equipment44Test {
    @get:Rule val ui = createAndroidComposeRule<Main>()
    private val desk
        get() = ui.activity

    private fun click(text: String) = ui.onNodeWithText(text).performScrollTo().performClick()

    private val pen = Reader("a", "USB A", 2)
    private val ball = Reader("b", "USB B", 3)
    private val item = Product("Leche", "Lácteos", "LCH", "0012", 200, 250, 5, 1, id = 11)

    @Test
    fun profilesPersistAndKeepOriginal() {
        val host = desk
        host.activate(Equipment.CURRENT)
        host.usbPrefs().edit().putString(OUTPUT_KEY, "spp:CC").putInt("columns", 48).apply()
        TerminalConfig("Mensaje", "org.ejemplo.PREV", "data").save(host)
        host.activate(Equipment.PHONE)
        check(host.terminalConfig().mode == "Apagado")
        check(host.usbPrefs().getInt("guardMs", 0) == 600)
        check(ReaderChoice.load(host.usbPrefs()).mode == ReaderMode.AUTO)
        host
            .usbPrefs()
            .edit()
            .putString("alias:a", "Pistola")
            .putString(OUTPUT_KEY, USB_PRINT)
            .apply()
        ReaderChoice(ReaderMode.SELECTED, setOf("a", "b")).save(host.usbPrefs())
        host.activate(Equipment.H10)
        check(host.terminalConfig().mode == "Teclado")
        check(host.usbPrefs().alias(pen) == "USB A")
        check(host.usbPrefs().getString(OUTPUT_KEY, null) == null)
        check(ReaderChoice.load(host.usbPrefs()).mode == ReaderMode.OFF)
        TerminalConfig("Mensaje").save(host)
        host.activate(Equipment.PHONE)
        check(host.usbPrefs().alias(pen.copy(id = 333)) == "Pistola")
        check(ReaderChoice.load(host.usbPrefs()).selected == setOf("a", "b"))
        host.activate(Equipment.H10)
        check(host.terminalConfig() == TerminalConfig("Mensaje"))
        host.activate(Equipment.CURRENT)
        check(host.usbPrefs().getString(OUTPUT_KEY, null) == "spp:CC")
        check(host.usbPrefs().getInt("columns", 0) == 48)
        check(host.terminalConfig().action == "org.ejemplo.PREV")
        check(preferredPrinter(Equipment.PHONE, null, false, true, true) == USB_PRINT)
        check(preferredPrinter(Equipment.H10, null, true, true, true) == SUNMI)
        check(preferredPrinter(Equipment.H10, null, true, false, true) == SYSTEM_PRINT)
        check(preferredPrinter(Equipment.H10, USB_PRINT, false, true, true) == USB_PRINT)
    }

    @Test
    fun choosePhoneAndH10FromPanel() {
        val db = Room.inMemoryDatabaseBuilder(desk, Local::class.java).build()
        val host = desk
        ui.runOnIdle {
            host.setContent {
                val scope = rememberCoroutineScope()
                val screen = androidx.compose.runtime.remember { Screen(db, scope, host) }
                stack { screen.UsbSettings() }
            }
        }
        click("Teléfono + hub")
        ui.onNodeWithText("Activo · Teléfono + hub").assertExists()
        ui.onNodeWithText("0,6 s").assertIsSelected()
        click("Agregar en Caja")
        click("POS H10")
        ui.onNodeWithText("Activo · POS H10").assertExists()
        ui.onNodeWithText("Probar lector integrado").assertExists()
        ui.onNodeWithText("Buscar").assertIsSelected()
        click("Teléfono + hub")
        ui.onNodeWithText("Agregar en Caja").assertIsSelected()
        click("Volver a ajustes personalizados")
        ui.onNodeWithText("Activo · Personalizado").assertExists()
        db.close()
    }

    @Test
    fun namesActionsAndProbe() {
        val host = desk
        host.activate(Equipment.PHONE)
        val prefs = host.usbPrefs()
        ui.runOnIdle { host.setContent { stack { ReaderPanel(host, prefs, listOf(pen, ball)) } } }
        click("Configurar · USB A · General")
        click("Pistola")
        click("Agregar")
        click("Listo · Pistola · Agregar")
        click("Configurar · USB B · General")
        click("Bolita")
        click("Consultar")
        click("Listo · Bolita · Consultar")
        click("Probar lectores")
        ui.runOnIdle {
            check(prefs.addFrom("a") && !prefs.addFrom("b"))
            checkNotNull(host.readerProbe)(2, "0012")
            checkNotNull(host.readerProbe)(3, "0012")
        }
        ui.onNodeWithText("2 de 2 con lectura").assertExists()
        ui.onNodeWithText("Pistola · ID 2").assertExists()
        ui.onNodeWithText("Bolita · ID 3").assertExists()
        click("Finalizar prueba")
    }

    @Test
    fun interleavedReadersInCart() {
        val host = desk
        host.activate(Equipment.PHONE)
        host.usbPrefs().edit().putBoolean("scanAdd", true).apply()
        val db = Room.inMemoryDatabaseBuilder(host, Local::class.java).build()
        lateinit var screen: Screen
        ui.runOnIdle {
            host.setContent {
                val scope = rememberCoroutineScope()
                screen =
                    androidx.compose.runtime.remember {
                        Screen(db, scope, host).also { it.products = listOf(item) }
                    }
                stack { screen.ReaderStatus() }
            }
        }
        ui.runOnIdle {
            val scanner = HidScanner(host)
            var time = 100L
            fun send(reader: Reader, k: Int) {
                check(
                    scanner.route(
                        reader.id,
                        reader.descriptor,
                        KeyEvent(100L, time++, KeyEvent.ACTION_DOWN, k, 0),
                    ) { id, code ->
                        screen.scanFrom(code, id, reader.descriptor, time)
                    }
                )
            }
            for (c in "0012") for (dev in listOf(pen, ball)) send(
                dev,
                KeyEvent.KEYCODE_NUMPAD_0 + (c - '0'),
            )
            send(pen, KeyEvent.KEYCODE_ENTER)
            send(ball, KeyEvent.KEYCODE_TAB)
            check(screen.cart[11L] == 1)
        }
        click("Sumar 1")
        ui.runOnIdle {
            check(screen.cart[11L] == 2)
            screen.scanFrom("0012", 2, "a", 400)
            screen.scanFrom("0012", 2, "a", 410)
            check(screen.cart[11L] == 4)
            screen.scanFrom("0012", 3, "b", 430)
            val held = checkNotNull(screen.heldRead)
            screen.products = listOf(item.copy(stock = 4))
            screen.confirmSecond(held)
            check(screen.cart[11L] == 4)
            screen.clearBasket()
            screen.scanFrom("0012", 3, "b", 450)
            screen.scanFrom("0012", 2, "a", 1050)
            check(screen.cart[11L] == 2)
            screen.scanFrom("0012", 3, "b", 1080)
            val second = checkNotNull(screen.heldRead)
            screen.confirmSecond(second)
            screen.confirmSecond(second)
            check(screen.cart[11L] == 3)
            screen.clearBasket()
            host.usbPrefs().edit().putInt("guardMs", 0).putString("act:a", "Consultar").apply()
            screen.scanFrom("0012", 2, "a", 3000)
            check(screen.cart.isEmpty() && screen.scanned == "0012")
            screen.scanFrom("0012", 3, "b", 3010)
            screen.scanFrom("0012", 4, "c", 3020)
            check(screen.cart[11L] == 2)
            screen.go("Inventario")
            screen.scanFrom("0012", 3, "b", 4000)
            check(screen.cart[11L] == 2 && screen.scanned == "0012")
            screen.go("Caja")
            screen.products = listOf(item, item.copy(id = 12, sku = "OTHER"))
            screen.scanFrom("0012", 3, "b", 4500)
            check(screen.cart[11L] == 2 && screen.cart[12L] == null && screen.scanned == "0012")
        }
        db.close()
    }
}

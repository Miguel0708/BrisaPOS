package ni.brisa

import android.content.Intent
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
class Update432Test {
    @get:Rule val ui = createAndroidComposeRule<Main>()
    private fun shop() = Room.inMemoryDatabaseBuilder(ui.activity, Local::class.java)
        .allowMainThreadQueries().build()

    @Test fun terminal() {
        check(isH10("POS H10", "android") && isH10("H10Pro", "") && !isH10("H100", "other"))
        check(namedScanner("2D Barcode Reader"))
        val config = TerminalConfig("Mensaje")
        check(config.decode(Intent(SCAN_ACTION).putExtra("barcode", "001234\r\n")) == "001234")
        check(config.decode(Intent("other").putExtra("barcode", "111")) == null)
        check(config.decode(Intent(SCAN_ACTION).putExtra("barcode", "bad\ncode")) == null)
        check(config.decode(Intent(SCAN_ACTION).putExtra("barcode", "2".repeat(121))) == null)
        val custom = config.copy(action = "com.pos.DATA", extra = "scan")
        check(custom.decode(Intent(custom.action).putExtra("scan","00231".toByteArray())) == "00231")
        val host = ui.activity
        TerminalConfig("Teclado").save(host)
        val scans = mutableListOf<String>()
        ui.runOnIdle {
            host.onScan = { scans.add(it) }
            host.dispatchKeyEvent(KeyEvent(100, "0000987\n", -1, 0))
            host.onScan = null
        }
        check(scans == listOf("0000987"))
    }

    @Test fun cashierCanSaveLayoutButCannotManageCloud() {
        val db = shop()
        val dao = db.store()
        dao.saveUser(null, "ana", "12345678", true)
        dao.saveUser("ana", "caja", "clave123", false)
        val clerk = dao.account("caja")!!
        check(runCatching { verifyAdmin(dao, clerk, "clave123") }.isFailure)
        val host = ui.activity
        lateinit var screen: Screen
        ui.runOnIdle {
            host.setContent {
                val scope = rememberCoroutineScope()
                screen = androidx.compose.runtime.remember {
                    Screen(db, scope, host).apply { user = clerk; ready = true; tab = "Configuración" }
                }
                screen.Root()
            }
        }
        ui.onNodeWithText("Nube").assertDoesNotExist()
        ui.onNodeWithText("Factura").performScrollTo().performClick()
        ui.onNodeWithText("Amplia").performScrollTo().performClick()
        ui.onAllNodes(hasSetTextAction())[0].performScrollTo().performTextReplacement("Mi sucursal")
        ui.onNodeWithText("Guardar factura").performScrollTo().performClick()
        ui.waitUntil(15000) { screen.detail.isEmpty() && !screen.busy }
        check(invoiceStyle(host).name == "Mi sucursal" && invoiceStyle(host).spacing == 2)
        check(dao.sales().isEmpty())
    }

    @Test fun linkedCloudAndLocalRoles() {
        val db = shop()
        val dao = db.store()
        dao.saveUser(null, "ana", "12345678", true)
        dao.saveUser("ana", "caja", "clave123", false)
        val owner = dao.account("ana")!!
        check(runCatching { verifyAdmin(dao, owner, "incorrecta") }.isFailure)
        verifyAdmin(dao, owner, "12345678")
        val host = ui.activity
        host.getSharedPreferences("brisa.drive32",0).edit().putString("sealed","test").commit()
        host.getSharedPreferences("team40",0).edit().putString("hub","shop").commit()
        val vault = CloudVault(host)
        vault.pause(true)
        check(CloudVault(host).paused)
        lateinit var screen: Screen
        ui.runOnIdle {
            host.setContent {
                val scope = rememberCoroutineScope()
                screen = androidx.compose.runtime.remember {
                    Screen(db, scope, host).apply { user = owner }
                }
                stack { screen.CloudPanel() }
            }
        }
        ui.waitForIdle()
        check(screen.team.linked && screen.cloud.paused)
        check(!screen.team.login("caja", "clave123").admin)
        check(runCatching { screen.team.adopt() }.isFailure)
        for (label in listOf("Reanudar sincronización", "Desconectar nube", "Trabajar sin nube", "Cambiar de nube"))
            ui.onNodeWithText(label).assertExists()
        ui.onNodeWithText("Desconectar nube").performScrollTo().performClick()
        ui.onNodeWithText("Confirmar · Desconectar nube").assertIsNotEnabled()
        ui.onAllNodes(hasSetTextAction())[0].performScrollTo().performTextInput("12345678")
        ui.onNodeWithText("Confirmar · Desconectar nube").assertIsEnabled().performScrollTo().performClick()
        ui.waitUntil(30000) {
            ui.onAllNodesWithText("Vincular este teléfono").fetchSemanticsNodes().isNotEmpty() ||
                screen.cloud.controlError.isNotBlank()
        }
        check(!screen.cloud.working && !screen.cloud.configured) { screen.cloud.controlError }
        check(!CloudVault(host).paused && !screen.team.linked)
        check(dao.accounts().size == 2 && dao.login("ana", "12345678").admin)
        vault.clear(true)
        check(CloudVault(host).offline && !CloudVault(host).configured)
        vault.clear(false)
        check(!CloudVault(host).offline)
    }

    @Test fun changingCloudDoesNotMixBusinessesOrDuplicateStock() {
        class Sheet : CloudTransport {
            var file: CloudFile? = null
            var writes = 0
            override fun read() = file
            override fun write(bytes: ByteArray, etag: String?): Boolean {
                file = CloudFile(bytes, (++writes).toString())
                return true
            }
        }
        val first = shop()
        val other = shop()
        val sheet = Sheet()
        val another = Sheet()
        for (db in listOf(first, other)) db.store().saveUser(null, "ana", "12345678", true)
        val dao = first.store()
        dao.save("ana", Product("Té", "Bebidas", "T1", "001", 200, 500, 10, 2))
        prepareDestination(first, sheet, "ana", SyncMode.CREATE)
        prepareDestination(other, another, "ana", SyncMode.CREATE)
        val before = dao.replica()
        check(runCatching { prepareDestination(first, another, "ana", SyncMode.JOIN) }.isFailure)
        check(dao.replica() == before && another.writes == 1)
        dao.charge("ana","t1",mapOf(1L to 2),"Tarjeta",0,1000)
        val target = Sheet()
        prepareDestination(first, target, "ana", SyncMode.CREATE)
        prepareDestination(first, target, "ana", SyncMode.JOIN)
        check(dao.sales().size == 1 && dao.product(1)!!.stock == 8 && target.writes == 1)
        check(SharedBook.parse(target.file!!.bytes).items.values.single().stock == 8)
    }
}

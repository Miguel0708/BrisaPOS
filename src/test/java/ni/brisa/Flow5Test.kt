package ni.brisa

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class Flow5Test {
    @get:Rule val ui = createAndroidComposeRule<Main>()

    fun wait(label: String) =
        ui.waitUntil(20000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }

    fun click(label: String) {
        wait(label)
        ui.onNodeWithText(label).performScrollTo().performClick()
    }

    fun tab(label: String) {
        wait(label)
        ui.onNodeWithText(label).performClick()
    }

    fun type(i: Int, v: String) {
        ui.onAllNodes(hasSetTextAction())[i].performScrollTo().performTextReplacement(v)
    }

    fun back() {
        ui.onNodeWithContentDescription("Volver").performClick()
    }

    @Test
    fun holdCountAndCredit() {
        wait("Crear y entrar")
        type(0, "tienda")
        type(1, "12345678")
        click("Crear y entrar")
        wait("Mi turno")
        click("Mi turno")
        wait("Registrar apertura")
        type(0, "100")
        click("Registrar apertura")
        wait("Esperado · " + money(10000))
        back()
        tab("Inventario")
        ui.onNodeWithText("Nuevo producto", substring = true).performScrollTo().performClick()
        type(0, "Pan")
        type(1, "General")
        type(2, "B1")
        type(3, "0021")
        type(4, "8")
        type(5, "25")
        type(6, "7")
        click("Guardar producto")
        wait("Ajustar")
        click("Conteo físico")
        ui.waitUntil(10000) { ui.activity.onScan != null }
        ui.runOnIdle { repeat(4) { ui.activity.onScan!!.invoke("0021") } }
        click("Revisar conteo")
        click("Confirmar correcciones")
        wait("4 disponibles")
        tab("Caja")
        click("＋ Agregar")
        click("En espera · 0")
        type(0, "M")
        click("Guardar y liberar Caja")
        wait("En espera · 1")
        click("En espera · 1")
        click("Recuperar en Caja")
        tab("Cobrar")
        click("Crédito")
        type(0, "Ana")
        click("Confirmar venta")
        wait("Nueva venta")
        click("Nueva venta")
        wait("3 disponibles")
        tab("Ventas")
        click("Cuentas")
        click("Movimientos y abonos")
        type(1, "10")
        click("Registrar cobro")
        wait(money(1500))
        back()
        click("Panel principal")
        wait("Rendimiento por cajero")
        wait("Más vendidos")
    }
}

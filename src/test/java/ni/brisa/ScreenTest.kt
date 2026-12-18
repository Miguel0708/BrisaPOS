package ni.brisa

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ScreenTest {
    @get:Rule val ui = createAndroidComposeRule<Main>()

    private fun waitFor(label: String) {
        try { ui.waitUntil(30000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() } } catch(e:Exception){println(ui.onRoot().printToString());throw e}
    }

    private fun type(index: Int, value: String) {
        ui.onAllNodes(hasSetTextAction())[index].performScrollTo().performTextInput(value)
    }

    @Test
    fun firstSale() {
        waitFor("Crear y entrar")
        type(0, "tienda")
        type(1, "12345678")
        ui.onNodeWithText("Crear y entrar").performClick()
        waitFor("Inventario")
        ui.onNodeWithText("Inventario").performClick()
        ui.onNodeWithText("Nuevo producto", substring = true).performClick()
        type(0, "Café")
        type(1, "Bebidas")
        type(2, "C1")
        type(4, "10")
        type(5, "25")
        ui.onAllNodes(hasSetTextAction())[6].performScrollTo().performTextReplacement("8")
        ui.onNodeWithText("Guardar producto").performScrollTo().performClick()
        waitFor("Ajustar")
        ui.onNodeWithText("Caja").performClick()
        ui.onNodeWithText("＋ Agregar").performScrollTo().performClick()
        ui.onNodeWithText("Cotizar").performClick()
        waitFor("Imprimir cotización")
        waitFor("C$ 25.00")
        ui.onNodeWithText("Editar carrito").performScrollTo().performClick()
        waitFor("8 disponibles")
        ui.onNodeWithText("Cotizar").performClick()
        waitFor("Pasar al cobro")
        ui.onNodeWithText("Pasar al cobro").performScrollTo().performClick()
        ui.onNodeWithText("Importe exacto").performClick()
        ui.onNodeWithText("Confirmar venta").performClick()
        waitFor("Nueva venta")
        ui.onNodeWithText("Nueva venta").performClick()
        waitFor("7 disponibles")
        ui.onNodeWithText("Ventas").performClick()
        waitFor("Cerrar el día")
        ui.onNodeWithText("Salidas de dinero ·",substring=true).performScrollTo().performClick()
        waitFor("Pago de salarios")
        ui.onNodeWithText("Pago de salarios").performScrollTo().performClick()
        type(0,"5")
        ui.onNodeWithText("Guardar salida").performScrollTo().performClick()
        ui.onNodeWithText("Confirmar salida").performClick()
        waitFor("Cerrar el día")
        ui.onNodeWithText("Cerrar el día").performScrollTo().performClick()
        waitFor("Recuento en C$")
        type(0, "10")
        type(1, "4")
        type(2, "3")
        type(3, "2")
        type(4, "1")
        waitFor("Caja cuadrada")
        ui.onNodeWithText("Cerrar el día").performScrollTo().performClick()
        ui.onNodeWithText("Confirmar cierre").performClick()
        waitFor("Ver cierre del día")
        ui.onNodeWithText("Ver cierre del día").performScrollTo().performClick()
        waitFor("Caja cuadrada")
        ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
    }

    @Test
    fun cashierWithTwoCurrenciesAndScanner() {
        waitFor("Crear y entrar")
        type(0, "tienda")
        type(1, "12345678")
        ui.onNodeWithText("Crear y entrar").performClick()
        waitFor("Inventario")
        ui.onNodeWithText("Ajustes").performClick()
        ui.onNodeWithText("Tipo de cambio").performScrollTo().performClick()
        type(0, "36.50")
        ui.onNodeWithText("Guardar tipo de cambio").performClick()
        waitFor("US$ 1 = C$ 36.5000")
        ui.onNodeWithText("Nube").performScrollTo().performClick()
        waitFor("Vincular este teléfono")
        ui.onNodeWithContentDescription("Volver").performClick()
        ui.onNodeWithText("Impresoras y USB").performScrollTo().performClick()
        waitFor("Lector de códigos")
        waitFor("Impresora de facturas")
        waitFor("Imprimir con Android · 58 mm")
        waitFor("Imprimir prueba")
        ui.onNodeWithContentDescription("Volver").performClick()
        ui.onNodeWithText("Inventario").performClick()
        ui.onNodeWithText("Importar Excel (.xlsx)").performClick()
        waitFor("Elegir libro")
        ui.onNodeWithContentDescription("Volver").performClick()
        ui.waitUntil(10000) { ui.activity.onScan != null }
        ui.runOnIdle { requireNotNull(ui.activity.onScan).invoke("0000123") }
        ui.onNodeWithText("Registrar código", substring = true).performScrollTo().performClick()
        waitFor("Leer etiqueta con IA")
        type(0, "Cacao")
        type(1, "Bebidas")
        type(4, "10")
        type(5, "73")
        ui.onAllNodes(hasSetTextAction())[6].performScrollTo().performTextReplacement("5")
        ui.onNodeWithText("Guardar producto").performScrollTo().performClick()
        waitFor("Ajustar")
        ui.onNodeWithText("Caja").performClick()
        ui.waitUntil(10000) { ui.activity.onScan != null }
        ui.runOnIdle { requireNotNull(ui.activity.onScan).invoke("0000123") }
        for (dollar in listOf(false, true)) {
            ui.onNodeWithText("＋ Agregar").performScrollTo().performClick()
            ui.onNodeWithText("Cobrar", substring = true).performClick()
            if (dollar) {
                ui.onNodeWithText("US$ · Dólares").performClick()
                waitFor("US$ 2.00")
            }
            ui.onNodeWithText("Importe exacto").performScrollTo().performClick()
            ui.onNodeWithText("Confirmar venta").performScrollTo().performClick()
            waitFor("Imprimir recibo")
            ui.onNodeWithText("Nueva venta").performClick()
            waitFor(if (dollar) "3 disponibles" else "4 disponibles")
        }
        ui.onNodeWithText("Ventas").performClick()
        waitFor("C$ 146.00")
        waitFor("Dólares   US$ 2.00")
    }

    @Test
    fun receiveDiscountReprintAndReturn() {
        fun click(text:String) {
            waitFor(text)
            ui.onNodeWithText(text).performScrollTo().performClick()
        }
        fun back() = ui.onNodeWithContentDescription("Volver").performClick()
        waitFor("Crear y entrar")
        type(0,"tienda")
        type(1,"12345678")
        click("Crear y entrar")
        waitFor("Inventario")
        ui.onNodeWithText("Inventario").performClick()
        click("Recepción de mercadería")
        type(0,"El Norte")
        type(1,"A01")
        click("Añadir producto")
        type(2,"Café")
        click("Crear como producto nuevo")
        type(3,"C012")
        type(4,"20")
        type(5,"5")
        type(6,"8")
        click("Revisar recepción")
        waitFor("Confirmar recepción")
        ui.onNodeWithText("Confirmar recepción").performClick()
        waitFor("Factura A01")
        back()
        waitFor("5 disponibles")
        ui.onNodeWithText("Caja").performClick()
        click("＋ Agregar")
        click("Descuentos")
        type(0,"10")
        click("Aplicar a todo el carrito")
        waitFor("C$ 18.00")
        click("Volver al carrito")
        ui.onNodeWithText("Cobrar").performClick()
        type(0,"Marta")
        click("Importe exacto")
        click("Confirmar venta")
        waitFor("Cliente · Marta")
        click("Nueva venta")
        waitFor("4 disponibles")
        ui.onNodeWithText("Ventas").performClick()
        click("Ganancias por fecha y producto")
        waitFor("Ganancia · C$ 10.00")
        back()
        click("Registro de clientes")
        waitFor("Marta")
        back()
        click("Facturas, reimpresión y devoluciones")
        click("Ver y reimprimir")
        waitFor("Imprimir recibo")
        click("Devolver producto")
        waitFor("Motivo")
        type(1,"Cambio")
        click("Devolver C$ 18.00")
        waitFor("Confirmar devolución")
        ui.onNodeWithText("Confirmar devolución").performClick()
        waitFor("Devolución #2 · Factura #1")
        back()
        waitFor("Facturas")
        back()
        ui.onNodeWithText("Inventario").performClick()
        waitFor("5 disponibles")
    }
}

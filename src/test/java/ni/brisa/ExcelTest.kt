package ni.brisa

import androidx.room.Room
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExcelTest {
    private val header =
        """
        <row r="1">
          <c r="A1" t="s"><v>0</v></c>
          <c r="B1" t="str"><v>Nombre</v></c>
          <c r="C1" t="str"><v>Código de barras</v></c>
          <c r="D1" t="str"><v>Precio de venta C$</v></c>
          <c r="F1" t="str"><v>Existencias</v></c>
        </row>
    """
    private val row =
        """
        <row r="2">
          <c r="A2" t="inlineStr"><is><t>0007</t></is></c>
          <c r="B2" t="s"><v>1</v></c>
          <c r="C2" t="str"><v>001234</v></c>
          <c r="D2" t="str"><v>C$ 1.200,50</v></c>
          <c r="F2"><v>20.0</v></c>
        </row>
    """

    private fun book(data: String): InventoryBook {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            fun part(path: String, content: String) {
                zip.putNextEntry(ZipEntry("xl/$path"))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
            part(
                "_rels/workbook.xml.rels",
                "\uFEFF" +
                    """<Relationships>
                <Relationship Id="a" Target="worksheets/inv.xml"/>
                <Relationship Id="b" Target="/xl/worksheets/extra.xml"/>
            </Relationships>""",
            )
            part(
                "workbook.xml",
                """<x:workbook xmlns:x="urn:example" xmlns:r="urn:rel">
                <x:sheets><x:sheet r:id="a" name="Inventario"/><x:sheet r:id="b" name="Tienda"/></x:sheets>
            </x:workbook>""",
            )
            part(
                "sharedStrings.xml",
                """<sst><si><t>SKU</t></si><si><r><t>Café</t></r><r><t> &amp; té</t></r></si></sst>""",
            )
            part("worksheets/inv.xml", "<worksheet><sheetData>$header$data</sheetData></worksheet>")
            part(
                "worksheets/extra.xml",
                "<worksheet><sheetData>$header$row</sheetData></worksheet>",
            )
        }
        return InventoryBook(bytes.toByteArray().inputStream())
    }

    @Test
    fun multipleSheetsAndInvalidCells() {
        val workbook = book(row + row.replace("r=\"2\"", "r=\"3\""))
        check(workbook.names == listOf("Inventario", "Tienda"))
        val duplicate = workbook.review("Inventario", emptyList())
        check(duplicate.problems.single().contains("Fila 3"))
        val item = workbook.review("Tienda", emptyList()).rows.single().after
        check(item.name == "Café & té" && item.sku == "0007" && item.code == "001234")
        check(item.price == 120050L && item.stock == 20)
        for (cell in listOf("-1", "3.023", "US$ 1.23", "<f>1+1</f>")) {
            val data =
                if (cell.startsWith("<f>")) row.replace("<v>C$ 1.200,50</v>", cell + "<v>2</v>")
                else row.replace("C$ 1.200,50", cell)
            val invalid = book(data).review("Inventario", emptyList())
            check(invalid.problems.size == 1 && invalid.rows.isEmpty())
        }
    }

    @Test
    fun rolesStockAndRollback() {
        val context = RuntimeEnvironment.getApplication()
        val db =
            Room.inMemoryDatabaseBuilder(context, Local::class.java)
                .allowMainThreadQueries()
                .build()
        try {
            val d = db.store()
            d.saveUser(null, "admin", "clave123", true)
            d.saveUser("admin", "caja", "clave123", false)
            val plan = book(row).review("Inventario", emptyList())
            check(runCatching { db.applyExcel("caja", plan, false, false) }.isFailure)
            check(d.products().isEmpty())
            db.applyExcel("admin", plan, false, false)
            val original = d.products().single()
            val updated = book(row.replace("20.0", "8").replace("1.200,50", "99"))
            val preview = updated.review("Inventario", d.products())
            check(preview.changes(false, true).isEmpty())
            db.applyExcel("admin", preview, true, false)
            check(d.products().single().let { it.price == 9900L && it.stock == 20 })
            val second = updated.review("Inventario", d.products())
            db.applyExcel("admin", second, true, true)
            check(d.products().single().stock == 8)
            check(
                d.history(original.id).first().let {
                    it.delta == -12 && it.reason.contains("Excel")
                }
            )
            // A concurrent change to the second SKU must roll back the first insert.
            val batch =
                book(
                        row.replace("0007", "0009").replace("001234", "1009") +
                            row.replace("20.0", "14")
                    )
                    .review("Inventario", d.products())
            check(batch.problems.isEmpty())
            d.adjust("admin", original.id, "Entrada", 1, "Compra")
            check(runCatching { db.applyExcel("admin", batch, true, true) }.isFailure)
            check(d.products().single().stock == 9)
        } finally {
            db.close()
        }
    }

    @Test
    fun templateWhenAvailable() {
        val template =
            listOf(File("build/plantilla/Inventario-Brisa.xlsx"))
                .firstOrNull { it.isFile }
        org.junit.Assume.assumeNotNull(template)
        val preview =
            template!!.inputStream().use { InventoryBook(it) }.review("Inventario", emptyList())
        check(preview.problems.isEmpty() && preview.rows.size == 3)
        val item = preview.rows.first().after
        check(item.sku == "0001" && item.code == "0000000000017")
        check(item.stock == 20 && item.minimum == 5 && item.cost == 7550L && item.price == 11000L)
    }
}

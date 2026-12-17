package ni.brisa

import android.util.Xml
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader
import java.math.BigDecimal
import java.text.Normalizer
import java.util.zip.ZipInputStream
import kotlinx.coroutines.*
import org.xmlpull.v1.XmlPullParser

private const val MAX_ROWS = 2000
private const val LIMIT = 24 * 1024 * 1024
private const val BAD_BOOK = "Elige un libro .xlsx válido, sin contraseña."

private fun unpack(input: InputStream): Map<String, ByteArray> {
    val parts = mutableMapOf<String, ByteArray>()
    var budget = LIMIT
    var count = 0
    ZipInputStream(input.buffered()).use { zip ->
        val buffer = ByteArray(16384)
        while (true) {
            val name = zip.nextEntry?.name ?: break
            require(++count <= 1024) {
                "Demasiados archivos en el libro. Copia el inventario a un libro nuevo."
            }
            val keep =
                name == "xl/workbook.xml" ||
                    name == "xl/_rels/workbook.xml.rels" ||
                    name == "xl/sharedStrings.xml" ||
                    (name.startsWith("xl/worksheets/") && name.endsWith(".xml"))
            val output = if (keep) ByteArrayOutputStream() else null
            while (true) {
                val n = zip.read(buffer)
                if (n == -1) break
                budget -= n
                require(budget >= 0) {
                    "El libro supera 24 MB descomprimido. Divide los datos en varios libros."
                }
                output?.write(buffer, 0, n)
            }
            if (output != null) require(parts.put(name, output.toByteArray()) == null) { BAD_BOOK }
        }
    }
    return parts
}

// Do not evaluate formulas, process external relations or expand custom XML entities.
private inline fun ByteArray.tags(visit: (XmlPullParser, Int) -> Unit) {
    val source = toString(Charsets.UTF_8).removePrefix("\uFEFF")
    require(!source.contains("<!DOCTYPE", true) && !source.contains('\u0000')) { BAD_BOOK }
    val xml = Xml.newPullParser()
    xml.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    xml.setInput(StringReader(source))
    while (true) {
        val event = xml.next()
        if (event == XmlPullParser.END_DOCUMENT) break
        require(xml.depth < 96) { BAD_BOOK }
        visit(xml, event)
    }
}

private fun XmlPullParser.attr(key: String): String? =
    (0 until attributeCount)
        .firstOrNull { getAttributeName(it) == key }
        ?.let { getAttributeValue(it) }

private fun ByteArray.strings(): List<String> {
    val result = ArrayList<String>()
    val text = StringBuilder()
    var phonetic = false
    tags { xml, event ->
        if (event == XmlPullParser.START_TAG) {
            when (xml.name) {
                "si" -> text.clear()
                "rPh" -> phonetic = true
                "t" -> if (!phonetic) text.append(xml.nextText())
            }
        } else if (event == XmlPullParser.END_TAG) {
            when (xml.name) {
                "si" -> {
                    require(result.size < 100000) { "Demasiadas cadenas en el libro." }
                    result.add(text.toString())
                }
                "rPh" -> phonetic = false
            }
        }
    }
    return result
}

private fun column(address: String): Int {
    val letters = address.takeWhile { it in 'A'..'Z' }
    require(letters.length in 1..3) { BAD_BOOK }
    return letters.fold(0) { acc, c -> acc * 26 + (c - 'A') + 1 }
}

private data class Cell(val text: String, val invalid: Boolean)

private fun ByteArray.rows(strings: List<String>, visit: (Int, Map<Int, Cell>) -> Unit) {
    var line = 0
    var col = 0
    var type = ""
    var invalid = false
    var inCell = false
    val value = StringBuilder()
    val cells = mutableMapOf<Int, Cell>()
    tags { xml, event ->
        if (event == XmlPullParser.START_TAG) {
            when (xml.name) {
                "row" -> {
                    cells.clear()
                    col = 0
                    line = xml.attr("r")?.toIntOrNull() ?: (line + 1)
                }
                "c" -> {
                    col = xml.attr("r")?.let(::column) ?: (col + 1)
                    require(col in 1..16384 && !cells.containsKey(col)) { BAD_BOOK }
                    type = xml.attr("t").orEmpty()
                    invalid = type == "e"
                    inCell = true
                    value.clear()
                }
                "f" -> invalid = true
                "v",
                "t" -> if (inCell) value.append(xml.nextText())
            }
        } else if (event == XmlPullParser.END_TAG) {
            when (xml.name) {
                "c" -> {
                    inCell = false
                    var raw = value.toString().trim()
                    if (type == "s" && raw.isNotEmpty()) {
                        raw =
                            strings.getOrNull(raw.toIntOrNull() ?: -1)?.trim()
                                ?: throw IllegalArgumentException(
                                    "Fila $line · referencia de texto inválida"
                                )
                    } else if (
                        (type.isEmpty() || type == "n") &&
                            raw.length in 1..60 &&
                            (raw.contains('.') || raw.contains('e', true))
                    ) {
                        val n = raw.toBigDecimalOrNull()
                        if (n != null && n.scale() in -30..30)
                            raw = n.stripTrailingZeros().toPlainString()
                    }
                    if (invalid || raw.isNotBlank()) cells[col] = Cell(raw, invalid)
                }
                "row" -> if (cells.isNotEmpty()) visit(line, cells)
            }
        }
    }
}

private enum class Field {
    SKU,
    NAME,
    CATEGORY,
    BARCODE,
    COST,
    PRICE,
    STOCK,
    MIN,
}

private fun label(s: String): Field? {
    val key =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace("us$", "usd")
            .replace(Regex("[^a-z0-9]"), "")
    return when (key) {
        "sku",
        "codigo",
        "codigointerno",
        "codigodeproducto",
        "codigoproducto",
        "referencia",
        "ref" -> Field.SKU
        "nombre",
        "producto",
        "nombreproducto",
        "nombredelproducto",
        "descripcion",
        "articulo" -> Field.NAME
        "categoria",
        "rubro",
        "familia" -> Field.CATEGORY
        "codigodebarras",
        "codigobarras",
        "codigodebarra",
        "barcode",
        "ean",
        "ean13",
        "upc" -> Field.BARCODE
        "costo",
        "costoc",
        "costonio",
        "costoencompra",
        "costounitario",
        "costounitarioc",
        "costodecompra",
        "preciocompra" -> Field.COST
        "precio",
        "precioc",
        "precionio",
        "precioventa",
        "precioventac",
        "preciodeventa",
        "preciodeventac",
        "preciodeventanio",
        "preciounitario",
        "preciocordobas",
        "precioventanio" -> Field.PRICE
        "existencias",
        "existencia",
        "existenciasiniciales",
        "cantidad",
        "stock",
        "stockactual",
        "inventario",
        "unidades",
        "saldo" -> Field.STOCK
        "minimo",
        "stockminimo",
        "existenciaminima",
        "nivelminimo",
        "nivelminimodestock",
        "min",
        "minimodestock" -> Field.MIN
        else -> null
    }
}

private fun decimal(value: String): BigDecimal? {
    val raw = value.uppercase().removePrefix("C$").removePrefix("NIO").trim()
    // Unformatted decimals and grouped amounts in either convention.
    val normalized =
        when {
            raw.matches(Regex("""\d+([.,]\d{1,2})?""")) -> raw.replace(',', '.')
            raw.matches(Regex("""\d{1,3}(,\d{3})+\.\d{1,2}""")) -> raw.replace(",", "")
            raw.matches(Regex("""\d{1,3}(\.\d{3})+,\d{1,2}""")) ->
                raw.replace(".", "").replace(',', '.')
            else -> return null
        }
    return normalized.toBigDecimalOrNull()
}

private fun productFor(values: Map<Field, String>, sku: String, old: Product?): Product {
    fun amount(f: Field, title: String, previous: Long): Long {
        val v = values[f] ?: return previous
        val n = decimal(v)?.movePointRight(2)
        require(n != null && n <= BigDecimal(999999999)) { "$title inválido" }
        return n.longValueExact()
    }
    fun count(f: Field, title: String, previous: Int): Int {
        val v = values[f] ?: return previous
        val n = v.toIntOrNull()
        require(n != null && n in 0..999999) { "$title debe ser un entero de 0 a 999999" }
        return n
    }
    val base = old ?: Product("", "General", sku, "", 0, 0, 0, 0)
    val name = values[Field.NAME] ?: base.name
    val price = amount(Field.PRICE, "Precio C$", base.price)
    require(name.isNotBlank()) { "Falta el nombre" }
    require(price > 0) { "Indica un precio C$ mayor que cero" }
    return base.copy(
        name = name,
        category = values[Field.CATEGORY] ?: base.category,
        code = values[Field.BARCODE] ?: base.code,
        cost = amount(Field.COST, "Costo C$", base.cost),
        price = price,
        stock = count(Field.STOCK, "Existencias", base.stock),
        minimum = count(Field.MIN, "Stock mínimo", base.minimum),
    )
}

internal data class ExcelRow(val line: Int, val before: Product?, val after: Product)

internal data class ExcelPlan(
    val sheet: String,
    val rows: List<ExcelRow>,
    val problems: List<String>,
) {
    fun changes(update: Boolean, adjust: Boolean): List<ExcelRow> =
        rows.mapNotNull { row ->
            val old = row.before ?: return@mapNotNull row
            if (!update) return@mapNotNull null
            val item = if (adjust) row.after else row.after.copy(stock = old.stock)
            if (old == item) null else row.copy(after = item)
        }
}

internal class InventoryBook(input: InputStream) {
    private val parts = unpack(input)
    private val sheets = linkedMapOf<String, String>()
    private val shared = parts["xl/sharedStrings.xml"]?.strings().orEmpty()
    val names
        get() = sheets.keys.toList()

    init {
        val targets = mutableMapOf<String, String>()
        (parts["xl/_rels/workbook.xml.rels"] ?: throw IllegalArgumentException(BAD_BOOK)).tags {
            xml,
            event ->
            if (
                event == XmlPullParser.START_TAG &&
                    xml.name == "Relationship" &&
                    xml.attr("TargetMode") != "External"
            ) {
                val target = xml.attr("Target").orEmpty()
                val path =
                    if (target.startsWith('/')) target.drop(1)
                    else "xl/" + target.removePrefix("./")
                if (path.startsWith("xl/worksheets/") && path in parts)
                    targets[xml.attr("Id").orEmpty()] = path
            }
        }
        (parts["xl/workbook.xml"] ?: throw IllegalArgumentException(BAD_BOOK)).tags { xml, event ->
            if (
                event == XmlPullParser.START_TAG &&
                    xml.name == "sheet" &&
                    (xml.attr("state") ?: "visible") == "visible"
            ) {
                val name = xml.attr("name").orEmpty()
                val path = targets[xml.attr("id").orEmpty()]
                if (path != null && name.isNotBlank()) sheets[name] = path
            }
        }
        require(sheets.isNotEmpty()) { "El libro no tiene hojas de datos visibles." }
    }

    fun review(sheet: String, catalog: List<Product>): ExcelPlan {
        val bySku = catalog.associateBy { it.sku.lowercase() }
        val used = mutableMapOf<String, Long>()
        for (p in catalog) {
            used[p.sku.lowercase()] = p.id
            if (p.code.isNotBlank()) used[p.code.lowercase()] = p.id
        }
        val seen = hashMapOf<String, Int>()
        val mapping = mutableMapOf<Int, Field>()
        val rows = mutableListOf<ExcelRow>()
        val errors = mutableListOf<String>()
        parts.getValue(sheets.getValue(sheet)).rows(shared) { line, cells ->
            if (mapping.isEmpty()) {
                val headers = cells.mapNotNull { (index, c) -> label(c.text)?.let { index to it } }
                if (headers.none { it.second == Field.SKU }) return@rows
                require(
                    headers.size >= 2 && headers.distinctBy { it.second }.size == headers.size
                ) {
                    "Revisa los encabezados. Usa una columna por campo y un único SKU."
                }
                mapping.putAll(headers)
                return@rows
            }
            if (cells.keys.none { it in mapping }) return@rows
            require(rows.size + errors.size < MAX_ROWS) {
                "Divide la hoja en grupos de hasta $MAX_ROWS productos."
            }
            try {
                val values = mutableMapOf<Field, String>()
                for ((index, field) in mapping) {
                    val cell = cells[index] ?: continue
                    require(!cell.invalid) { "Sustituye las fórmulas y errores por valores." }
                    require(cell.text.length <= 120) { "Texto de más de 120 caracteres" }
                    values[field] = cell.text
                }
                val sku = values[Field.SKU] ?: throw IllegalArgumentException("Falta el SKU")
                val old = bySku[sku.lowercase()]
                require(old?.archived != true) { "El SKU $sku está archivado" }
                val product = productFor(values, sku, old)
                for (key in
                    setOf(sku.lowercase(), product.code.lowercase()).filter { it.isNotBlank() }) {
                    require(used[key] == null || used[key] == old?.id) {
                        "SKU o código $key ya asignado"
                    }
                    require(key !in seen) { "$key repetido en la fila ${seen[key]}" }
                    seen[key] = line
                }
                rows.add(ExcelRow(line, old, product))
            } catch (e: IllegalArgumentException) {
                errors.add("Fila $line · ${e.message}")
            }
        }
        require(mapping.isNotEmpty()) {
            "No se encontró la columna SKU. Revisa el encabezado o elige otra hoja."
        }
        require(rows.isNotEmpty() || errors.isNotEmpty()) { "No hay filas para importar." }
        return ExcelPlan(sheet, rows, errors)
    }
}

internal fun Local.applyExcel(
    actor: String,
    plan: ExcelPlan,
    update: Boolean,
    adjustStock: Boolean,
) {
    val changes = plan.changes(update, adjustStock)
    require(plan.problems.isEmpty() && changes.isNotEmpty()) { "Revisa la hoja antes de importar" }
    runInTransaction(
        Runnable {
            val dao = store()
            val account = dao.account(actor)
            require(account != null && account.admin && account.active) { "Acceso denegado" }
            for ((line, old, item) in changes) {
                if (old == null) {
                    dao.save(actor, item)
                } else {
                    require(dao.product(old.id) == old) {
                        "Cambió el SKU ${old.sku}. Vuelve a abrir el libro."
                    }
                    val metadata = item.copy(stock = old.stock)
                    if (metadata != old) dao.save(actor, metadata)
                    if (old.stock != item.stock) {
                        dao.adjust(
                            actor,
                            old.id,
                            "Corrección",
                            item.stock,
                            "Excel · ${plan.sheet} · fila $line",
                        )
                    }
                }
            }
        }
    )
}

@Composable
private fun ExcelToggle(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onChange, enabled = enabled)
    }
}

@Composable
fun Screen.ExcelImport() {
    if (!admin) return
    val localScope = rememberCoroutineScope()
    var book by remember { mutableStateOf<InventoryBook?>(null) }
    var sheet by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var warning by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf<ExcelPlan?>(null) }
    var update by remember(sheet, book) { mutableStateOf(false) }
    var adjustStock by remember(sheet, book) { mutableStateOf(false) }
    val template =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            )
        ) { uri ->
            if (uri != null)
                localScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            host.assets.open("Inventario-Brisa.xlsx").use { input ->
                                checkNotNull(host.contentResolver.openOutputStream(uri, "wt"))
                                    .use { output -> input.copyTo(output) }
                            }
                        }
                        msg("Plantilla de ejemplo guardada")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        warning = "No se pudo guardar la plantilla. Elige otra ubicación."
                    }
                }
        }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                localScope.launch {
                    book = null
                    plan = null
                    warning = ""
                    loading = true
                    try {
                        val parsed =
                            withContext(Dispatchers.IO) {
                                host.contentResolver.openInputStream(uri)?.use { InventoryBook(it) }
                                    ?: throw IllegalArgumentException(BAD_BOOK)
                            }
                        sheet = parsed.names.first()
                        book = parsed
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        warning =
                            if (e is IllegalArgumentException) e.message ?: BAD_BOOK else BAD_BOOK
                        loading = false
                    }
                }
        }

    LaunchedEffect(book, sheet) {
        val file = book ?: return@LaunchedEffect
        loading = true
        warning = ""
        plan = null
        try {
            plan = withContext(Dispatchers.IO) { file.review(sheet, d.products()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            warning = if (e is IllegalArgumentException) e.message ?: BAD_BOOK else BAD_BOOK
        } finally {
            loading = false
        }
    }

    panel {
        title("Inventario desde Excel")
        note(
            "Usa un archivo .xlsx con SKU, nombre y precio de venta en C$. Formatea el SKU y el código de barras como texto para conservar ceros iniciales."
        )
        note(
            "Opcionales · Categoría, código de barras, costo C$, existencias y stock mínimo. Hasta $MAX_ROWS productos por hoja."
        )
        action(if (book == null) "Elegir libro" else "Cambiar libro", !loading && !busy) {
            picker.launch(
                arrayOf(
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/zip",
                    "application/octet-stream",
                )
            )
        }
        TextButton({ template.launch("Inventario-Brisa.xlsx") }, enabled = !busy && !loading) {
            Text("Guardar plantilla de ejemplo")
        }
        book?.let { file ->
            if (!busy && !loading)
                choices(file.names, sheet) { selected ->
                    if (selected != sheet) {
                        plan = null
                        sheet = selected
                    }
                }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (warning.isNotEmpty()) note(warning, amber)
    }

    val preview = plan ?: return
    if (preview.problems.isNotEmpty()) {
        panel {
            title("Revisa ${preview.problems.size} filas")
            note("Corrige el libro y vuelve a abrirlo. No se ha guardado ningún cambio.")
            preview.problems.take(12).forEach { note(it, amber) }
            if (preview.problems.size > 12) note("Y ${preview.problems.size - 12} más.")
        }
        return
    }
    val changes = remember(preview, update, adjustStock) { preview.changes(update, adjustStock) }
    val newCount = changes.count { it.before == null }
    val cartConflict = changes.any { it.before?.id?.let { id -> id in cart } == true }
    panel {
        title("Revisar · ${preview.sheet}")
        if (preview.rows.any { it.before != null }) {
            ExcelToggle("Actualizar productos con el mismo SKU", update, !busy) {
                update = it
                if (!it) adjustStock = false
            }
            if (update) {
                note("Las celdas en blanco conservan el valor anterior.")
                ExcelToggle("Reemplazar saldos de existencias", adjustStock, !busy) {
                    adjustStock = it
                }
                if (adjustStock)
                    note(
                        "Las cantidades serán el saldo final. Se registrará cada diferencia como corrección.",
                        amber,
                    )
            }
        }
        note(
            "Nuevos · $newCount    Cambios · ${changes.size - newCount}    Omitidos · ${preview.rows.size - changes.size}"
        )
        note(
            "En productos nuevos, los valores opcionales vacíos se completan con General, cero o un código de barras vacío."
        )
        if (cartConflict)
            note("Termina o vacía el carrito antes de modificar sus productos.", amber)
    }
    if (changes.isEmpty()) return
    var page by remember(changes) { mutableStateOf(0) }
    val limit = 6
    panel {
        changes.drop(page * limit).take(limit).forEach { entry ->
            val item = entry.after
            val from = entry.before
            Text("${item.sku} · ${item.name}")
            note("${item.category}  ·  ${item.code.ifEmpty { "Sin código" }}")
            note("Costo ${money(item.cost)}  ·  Venta ${money(item.price)}")
            val delta = if (from == null) "Nuevo" else "Antes ${from.stock} →"
            note("$delta  ${item.stock} uds.  ·  Mínimo ${item.minimum}")
            HorizontalDivider()
        }
        if (changes.size > limit)
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ page-- }, enabled = page > 0) { Text("Anterior") }
                note("${page+1} / ${(changes.size+limit-1)/limit}")
                TextButton({ page++ }, enabled = (page + 1) * limit < changes.size) {
                    Text("Siguiente")
                }
            }
    }
    action("Confirmar importación · ${changes.size}", !busy && !cartConflict) {
        val allowUpdate = update
        val replaceStock = adjustStock
        task {
            db.applyExcel(me, preview, allowUpdate, replaceStock)
            query = ""
            scanned = ""
            onlyLow = false
            archived = false
            detail = ""
        }
    }
}

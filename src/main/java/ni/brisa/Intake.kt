package ni.brisa

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.util.UUID

internal data class Incoming(
    val name: String = "",
    val price: String = "",
    val qty: String = "",
    val match: Product? = null,
    val newItem: Boolean = false,
    val sku: String = "",
    val retail: String = "",
    val raw: String = "",
    val key: String = UUID.randomUUID().toString(),
) {
    fun intake(): Intake? {
        val n = qty.toIntOrNull() ?: return null
        val c = cents(price)
        if (n !in 1..999999 || c !in 1..999999999L) return null
        val p =
            match
                ?: if (
                    newItem &&
                        sku.isNotBlank() &&
                        name.isNotBlank() &&
                        cents(retail) in 1..999999999L
                )
                    Product(
                        name.trim(),
                        "General",
                        sku.trim(),
                        "",
                        c,
                        cents(retail),
                        0,
                        0,
                        syncId = key,
                    )
                else return null
        return Intake(p, n, c)
    }
}

internal fun readIntake(text: String, products: List<Product>): Pair<String, List<Incoming>> {
    val raw = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val heading = Regex("""(?i)^(?:proveedor|raz[oó]n social|empresa)\s*[:\-]?\s*""")
    val vendor =
        raw.firstOrNull { heading.containsMatchIn(it) }?.replaceFirst(heading, "")
            ?: raw.firstOrNull {
                    it.count(Char::isLetter) > 2 &&
                        invoiceLines(it).isEmpty() &&
                        !Regex("""(?i)^(factura|fecha|ruc|tel|cant|c[oó]digo|\d)""")
                            .containsMatchIn(it)
                }
                .orEmpty()
    val rows =
        raw.filterNot { it == vendor || heading.containsMatchIn(it) }
            .flatMap { invoiceLines(it) }
            .map { draft ->
                val first =
                    Regex("""^(\d{1,6})\s+(?:[xX×]\s*)?""")
                        .find(draft.original)
                        ?.groupValues
                        ?.get(1)
                val last = Regex("""\s+(\d{1,6})$""").find(draft.item)
                val name =
                    if (first == null && last != null) draft.item.substringBeforeLast(" ")
                    else draft.item
                val amount = first ?: last?.groupValues?.get(1).orEmpty()
                val match =
                    products.singleOrNull {
                        !it.archived &&
                            (canonical(it.name) == canonical(name) ||
                                name.equals(it.sku, true) ||
                                name.equals(it.code, true))
                    }
                val usd = Regex("""(?i)US\s*\$|USD""").containsMatchIn(draft.original)
                Incoming(name, if (usd) "" else draft.price, amount, match, raw = draft.original)
            }
    return vendor.take(120) to rows
}

@Composable
fun Screen.intakePanel() {
    var mode by remember { mutableStateOf("Recibir") }
    var vendor by remember { mutableStateOf("") }
    var ref by remember { mutableStateOf("") }
    var raw by remember { mutableStateOf("") }
    var token by remember { mutableStateOf(UUID.randomUUID().toString()) }
    val lines = remember { mutableStateListOf<Incoming>() }
    var confirm by remember { mutableStateOf(false) }
    choices(listOf("Recibir", "Historial"), mode) { mode = it }
    if (mode == "Historial") {
        var search by remember { mutableStateOf("") }
        field("Proveedor, fecha, producto o factura", search) { search = it }
        val all =
            deliveries.map {
                listOf(
                    date(it.at),
                    it.vendor,
                    it.ref,
                    it.actor,
                    it.rows,
                    "Esta caja",
                    it.at.toString(),
                )
            } +
                cloud.peers
                    .filter { it.optString(1) == "Recepción" }
                    .map { a ->
                        listOf(
                            date(a.getLong(7)),
                            a.getString(5),
                            a.getString(8),
                            a.getString(3),
                            a.getString(9),
                            "Caja " + a.getString(0),
                            a.getLong(7).toString(),
                        )
                    }
        val result =
            all.sortedByDescending { it[6] }
                .filter { row -> row.any { it.contains(search.trim(), true) } }
        if (result.isEmpty()) note("Sin recepciones para mostrar.")
        paged(result) { r ->
            panel {
                title(r[1])
                note(r[0] + " · " + r[3] + " · " + r[5])
                if (r[2].isNotBlank()) Text("Factura " + r[2])
                val parts = unpackParts(r[4])
                parts.forEach { Text(it.label()) }
                HorizontalDivider()
                Text("Costo total · " + money(parts.sumOf { it.net }))
            }
        }
        return
    }
    panel {
        VisionInput(invoice = true) { data ->
            raw = data.name
            val (provider, entries) = readIntake(raw, products)
            if (vendor.isBlank()) vendor = provider
            lines.addAll(entries)
        }
        if (raw.isNotBlank()) {
            var show by remember { mutableStateOf(false) }
            TextButton({ show = !show }) {
                Text(if (show) "Ocultar lectura" else "Revisar texto leído")
            }
            if (show) Text(raw)
            if (lines.isEmpty()) note("No se detectaron productos. Agrega las filas manualmente.")
        }
        field("Proveedor", vendor) { vendor = it }
        field("N.º de factura o referencia", ref) { ref = it }
        note(
            "Verifica nombres, cantidades y costos en C$. Una referencia ayuda a evitar recepciones repetidas."
        )
    }
    lines.forEachIndexed { i, line ->
        key(line.key) {
            panel {
                title("Producto ${i+1}")
                if (line.raw.isNotBlank()) note(line.raw)
                val found = line.match
                if (found != null) {
                    Text(found.name + " · " + found.sku)
                    note("Existencias · ${found.stock}   Costo actual · " + money(found.cost))
                    TextButton({ lines[i] = line.copy(match = null) }) { Text("Cambiar producto") }
                } else {
                    field("Buscar nombre, SKU o código", line.name) {
                        lines[i] = line.copy(name = it)
                    }
                    val results =
                        products
                            .filter { p ->
                                !p.archived &&
                                    listOf(p.name, p.sku, p.code).any {
                                        it.contains(line.name.trim(), true)
                                    }
                            }
                            .take(4)
                    if (!line.newItem)
                        results.forEach { p ->
                            OutlinedButton({ lines[i] = line.copy(match = p) }) {
                                Text("${p.name} · ${p.sku}")
                            }
                        }
                    TextButton({ lines[i] = line.copy(newItem = !line.newItem) }) {
                        Text(if (line.newItem) "Buscar existente" else "Crear como producto nuevo")
                    }
                    if (line.newItem) {
                        note("Se creará en General con el nombre escrito arriba.")
                        field("SKU nuevo", line.sku) { lines[i] = line.copy(sku = it) }
                        field("Precio de venta C$", line.retail, true) {
                            lines[i] = line.copy(retail = it)
                        }
                    }
                }
                field("Unidades recibidas", line.qty, true) { lines[i] = line.copy(qty = it) }
                field("Costo unitario C$", line.price, true) { lines[i] = line.copy(price = it) }
                line.intake()?.let { Text("Importe · " + money(it.quantity * it.cost)) }
                TextButton({ lines.removeAt(i) }) { Text("Quitar fila") }
            }
        }
    }
    OutlinedButton({ lines.add(Incoming()) }, Modifier.fillMaxWidth()) { Text("Añadir producto") }
    val batch = lines.mapNotNull { it.intake() }
    if (lines.isNotEmpty())
        panel(true) {
            note("${batch.size} de ${lines.size} filas completas", mint)
            title(
                "${batch.sumOf {it.quantity.toLong()}} uds. · " +
                    money(batch.sumOf { it.quantity * it.cost })
            )
            note(
                "Actualiza existencias y costo unitario. Conserva los precios de venta de artículos existentes. No descuenta dinero de caja.",
                mint,
            )
        }
    action(
        "Revisar recepción",
        !busy && vendor.isNotBlank() && batch.isNotEmpty() && batch.size == lines.size,
    ) {
        confirm = true
    }
    if (confirm)
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("¿Ingresar mercadería?") },
            text = {
                Text(
                    "$vendor · $ref\n${batch.size} productos · ${batch.sumOf {it.quantity.toLong()}} unidades\nCosto · ${money(batch.sumOf {it.quantity*it.cost})}\nSe registrarán los precios del proveedor y se sumarán las unidades."
                )
            },
            dismissButton = { TextButton({ confirm = false }) { Text("Volver") } },
            confirmButton = {
                Button(
                    {
                        confirm = false
                        val actor = me
                        val code = token
                        val provider = vendor
                        val number = ref
                        task {
                            d.receive(actor, code, provider, number, batch)
                            lines.clear()
                            raw = ""
                            ref = ""
                            vendor = ""
                            token = UUID.randomUUID().toString()
                            mode = "Historial"
                        }
                    },
                    enabled = !busy,
                ) {
                    Text("Confirmar recepción")
                }
            },
        )
}

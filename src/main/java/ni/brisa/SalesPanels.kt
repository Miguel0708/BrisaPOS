package ni.brisa

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.*

private fun LocalDate.shortDate() = format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))

private fun Screen.chooseDate(value: LocalDate, change: (LocalDate) -> Unit) {
    DatePickerDialog(
            host,
            { _, y, m, d -> change(LocalDate.of(y, m + 1, d)) },
            value.year,
            value.monthValue - 1,
            value.dayOfMonth,
        )
        .apply {
            datePicker.maxDate = System.currentTimeMillis()
            show()
        }
}

@Composable
internal fun Screen.discountPanel() {
    var queryText by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    val bp = cents(value)
    val ok = bp in 0..10000
    fun set(id: Long) {
        if (bp == 0L) discounts.remove(id) else discounts[id] = bp.toInt()
    }
    panel(true) {
        note("TOTAL CON DESCUENTOS", mint)
        title(money(total))
        note("Ahorro · " + money(items.sumOf { it.price * (cart[it.id] ?: 0) } - total), mint)
    }
    panel {
        field("Porcentaje de descuento", value, true) { value = it }
        choices(listOf("5", "10", "15", "20", "25", "50"), value) { value = it }
        note(
            "De 0 a 100 %. Se aplica sobre el precio original de esta compra. El total a cobrar debe ser positivo."
        )
        action("Aplicar a todo el carrito", ok && cart.isNotEmpty()) {
            cart.keys.toList().forEach(::set)
        }
        if (discounts.isNotEmpty())
            TextButton({ discounts.clear() }) { Text("Quitar todos los descuentos") }
        OutlinedButton({ back() }, Modifier.fillMaxWidth()) { Text("Volver al carrito") }
    }
    field("Buscar nombre, SKU o código", queryText) { queryText = it }
    val matches =
        products
            .filter { p ->
                !p.archived &&
                    listOf(p.name, p.sku, p.code).any { it.contains(queryText.trim(), true) }
            }
            .sortedByDescending { it.id in cart.keys }
    if (matches.isEmpty()) note("No hay coincidencias.")
    paged(matches) { p ->
        val qty = cart[p.id] ?: 0
        panel {
            title(p.name)
            note("${p.sku} · ${money(p.price)} por unidad · $qty en carrito")
            if (ok)
                Text(
                    "Importe con ${percent(bp.toInt())} · " +
                        money(discounted(p.price, maxOf(qty, 1), bp.toInt()))
                )
            discounts[p.id]?.let {
                Text("Aplicado · " + percent(it), fontWeight = FontWeight.Bold)
                TextButton({ discounts.remove(p.id) }) { Text("Quitar descuento") }
            }
            FilledTonalButton(
                {
                    if (qty == 0) cart[p.id] = 1
                    set(p.id)
                },
                enabled = ok && p.stock > 0,
            ) {
                Text(if (qty == 0) "Agregar una unidad y aplicar" else "Aplicar a este producto")
            }
        }
    }
}

@Composable
internal fun <T> Screen.paged(rows: List<T>, body: @Composable (T) -> Unit) {
    var page by remember(rows.size) { mutableIntStateOf(0) }
    if (rows.size > 20) paging(rows.size, page) { page = it }
    for (row in rows.drop(20 * page).take(20)) body(row)
}

@Composable
internal fun Screen.showBills(list: List<Sale>, route: String) {
    paged(list.sortedWith(compareByDescending<Sale> { it.date }.thenByDescending { it.id })) { s ->
        panel {
            note(date(s.date) + " · " + s.actor)
            title(s.caption())
            if (s.client.isNotEmpty()) Text(s.client)
            Text(s.method + " · " + money(s.total, s.currency))
            if (s.currency == "USD") note("Equivalente · " + money(s.totalNio))
            OutlinedButton({
                ticket = s
                returnTo = route
                detail = "Comprobante"
            }) {
                Text("Ver y reimprimir")
            }
        }
    }
}

@Composable
internal fun Screen.historyPanel() {
    var kind by remember { mutableStateOf("Todas") }
    var whenDay by remember { mutableStateOf<LocalDate?>(null) }
    field("N.º, cliente, fecha, hora o producto", historySearch) { historySearch = it }
    choices(listOf("Todas", "Ventas", "Devoluciones", "C$", "US$"), kind) { kind = it }
    Row {
        OutlinedButton({ chooseDate(whenDay ?: day) { whenDay = it } }) {
            Text(whenDay?.shortDate() ?: "Elegir fecha")
        }
        TextButton({
            historySearch = ""
            kind = "Todas"
            whenDay = null
        }) {
            Text("Limpiar")
        }
    }
    val q = canonical(historySearch).removePrefix("#")
    val list =
        sales.filter { s ->
            (whenDay == null || s.dayOf() == whenDay) &&
                (q.isEmpty() ||
                    s.id.toString() == q ||
                    s.origin != 0L && s.origin.toString() == q ||
                    listOf(s.client, date(s.date), s.dayOf().shortDate(), s.detail).any {
                        q in canonical(it)
                    }) &&
                when (kind) {
                    "Ventas" -> !s.returned()
                    "Devoluciones" -> s.returned()
                    "C$" -> s.currency == "NIO"
                    "US$" -> s.currency == "USD"
                    else -> true
                }
        }
    note("${list.size} movimientos de esta caja · Más recientes primero")
    showBills(list, "Facturas")
}

@Composable
internal fun Screen.clientsPanel() {
    field("Buscar por nombre", historySearch) { historySearch = it }
    note(
        "Se agrupan los nombres iguales de esta caja. Para distinguir homónimos, escribe también sus apellidos."
    )
    val groups =
        sales
            .filter { it.client.isNotBlank() && canonical(historySearch) in canonical(it.client) }
            .groupBy { canonical(it.client) }
    if (groups.isEmpty()) note("Sin clientes con ese nombre. Puedes ingresar uno al cobrar.")
    paged(groups.values.toList()) { list ->
        val name = list.first().client
        var open by remember(name) { mutableStateOf(false) }
        panel {
            title(name)
            Text("${list.count {!it.returned()}} compras · " + money(list.sumOf { it.totalNio }))
            note("Último movimiento · " + date(list.first().date))
            TextButton({ open = !open }) { Text(if (open) "Ocultar compras" else "Ver compras") }
        }
        if (open) showBills(list, "Clientes")
    }
}

@Composable
internal fun Screen.refundPanel(s: Sale) {
    var opened by remember(s.id) { mutableStateOf(false) }
    val history = sales.filter { it.origin == s.id }
    if (history.isNotEmpty())
        panel {
            title("Devoluciones registradas")
            history.forEach {
                Text(date(it.date) + " · " + money(-it.total, it.currency) + "\n" + it.detail)
            }
        }
    OutlinedButton({ opened = !opened }, Modifier.fillMaxWidth()) {
        Text(if (opened) "Cancelar devolución" else "Devolver producto")
    }
    if (!opened) return
    val rows by
        produceState<List<Part>?>(null, s.id) {
            value = withContext(Dispatchers.IO) { d.originalRows(s) }
        }
    val parts = rows ?: return
    if (parts.isEmpty()) {
        note("Esta factura antigua no permite comprobar el precio y la cantidad originales.", amber)
        return
    }
    val past = history.flatMap { unpackParts(it.parts) }
    val actor = me
    note(
        "Se reintegra el producto al inventario y se registra el reembolso en la caja de hoy. Entrega o transfiere el dinero por el medio original."
    )
    for (row in parts) key(row.product) {
        val previous = past.filter { it.product == row.product }.sumOf { it.qty }
        val left = row.qty - previous
        panel {
            title(row.name)
            note("Vendidas · ${row.qty}   Devueltas · $previous   Pendientes · $left")
            if (left > 0) {
                var q by remember { mutableStateOf("1") }
                var reason by remember { mutableStateOf("") }
                var confirm by remember { mutableStateOf(false) }
                val token = remember { UUID.randomUUID().toString() }
                field("Cantidad a devolver", q, true) { q = it }
                field("Motivo", reason) { reason = it }
                val count = q.toIntOrNull() ?: 0
                if (count in 1..left) {
                    val amount = money(row.portion(previous, count).paid, s.currency)
                    action("Devolver $amount", !busy && reason.isNotBlank()) { confirm = true }
                    if (confirm)
                        AlertDialog(
                            onDismissRequest = { confirm = false },
                            title = { Text("¿Confirmar devolución?") },
                            text = {
                                Text(
                                    "$count × ${row.name}\n$amount · ${s.method}\nFactura #${s.id}\n$reason"
                                )
                            },
                            dismissButton = {
                                TextButton({ confirm = false }) { Text("Cancelar") }
                            },
                            confirmButton = {
                                Button(
                                    {
                                        confirm = false
                                        val memo = reason.trim()
                                        task {
                                            ticket =
                                                d.refund(
                                                    actor,
                                                    token,
                                                    s.id,
                                                    row.product,
                                                    count,
                                                    previous,
                                                    memo,
                                                )
                                            detail = "Comprobante"
                                        }
                                    },
                                    enabled = !busy,
                                ) {
                                    Text("Confirmar devolución")
                                }
                            },
                        )
                } else note("Cantidad inválida.", amber)
            }
        }
    }
}

@Composable
internal fun Screen.cutsPanel() {
    var text by remember { mutableStateOf("") }
    field("Buscar fecha o responsable", text) { text = it }
    val matches =
        closures.filter { c ->
            listOf(c.day, LocalDate.parse(c.day).shortDate(), c.actor).any {
                it.contains(text.trim(), true)
            }
        }
    if (matches.isEmpty()) note("Sin cortes para mostrar en esta caja.")
    paged(matches) { c ->
        panel {
            title(LocalDate.parse(c.day).shortDate() + " · " + c.balance())
            note("Cerró ${c.actor} · ${date(c.at)}")
            Text("Ventas netas · " + money(c.expected))
            Text("Efectivo · ${money(c.cash)}   Depósitos · ${money(c.deposits())}")
            Text("Gastos · " + money(c.spent))
            OutlinedButton({
                day = LocalDate.parse(c.day)
                returnTo = "Historial de cortes"
                detail = "Cierre de caja"
            }) {
                Text("Ver corte")
            }
        }
    }
}

@Composable
internal fun Screen.marginPanel() {
    var start by remember { mutableStateOf(day.withDayOfMonth(1)) }
    var end by remember { mutableStateOf(day) }
    var search by remember { mutableStateOf("") }
    var all by remember { mutableStateOf(false) }
    if (cloud.connected)
        choices(
            listOf("Esta caja", "Todas las cajas"),
            if (all) "Todas las cajas" else "Esta caja",
        ) {
            all = it == "Todas las cajas"
        }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ chooseDate(start) { start = it } }, Modifier.weight(1f)) {
            Text("Desde\n" + start.shortDate())
        }
        OutlinedButton({ chooseDate(end) { end = it } }, Modifier.weight(1f)) {
            Text("Hasta\n" + end.shortDate())
        }
    }
    choices(listOf("Hoy", "7 días", "Este mes"), "") { label ->
        end = LocalDate.now()
        start =
            when (label) {
                "Hoy" -> end
                "7 días" -> end.minusDays(6)
                else -> end.withDayOfMonth(1)
            }
    }
    if (start > end) {
        note("La fecha inicial debe ser anterior o igual a la final.", amber)
        return
    }
    val remote = if (all) cloud.peers else emptyList()
    val localSales = sales
    val localCosts = expenses
    key(start, end, remote, localSales, localCosts) {
        val summary by
            produceState<Summary?>(null) {
                value =
                    withContext(Dispatchers.Default) {
                        val other =
                            remote
                                .filter { it.optString(1) == "Venta" }
                                .map { a ->
                                    Sale(
                                        "",
                                        a.getString(3),
                                        a.getString(5),
                                        a.getLong(8),
                                        0,
                                        "",
                                        a.getLong(2),
                                        totalNio = a.getLong(4),
                                        parts = a.optString(12, ""),
                                        origin = a.optLong(13, 0),
                                    )
                                }
                        val costs =
                            remote
                                .filter { it.optString(1) == "Gasto" }
                                .map { Expense(it.getString(2), "", "", it.getLong(4), "") }
                        summarize(localSales + other, localCosts + costs, start, end)
                    }
            }
        val s = summary
        if (s == null) LinearProgressIndicator()
        else {
            panel(true) {
                note(
                    if (all) "TODAS LAS CAJAS · ÚLTIMA SINCRONIZACIÓN" else "ESTA CAJA · CÓRDOBAS",
                    mint,
                )
                title("Ventas netas · " + money(s.net))
                Text("Costo de productos con registro · " + money(s.products.sumOf { it.cost }))
                Text(
                    "Ganancia bruta" +
                        (if (s.missing > 0) " parcial" else "") +
                        " · " +
                        money(s.gross)
                )
                Text("Salidas registradas · " + money(s.spent))
                if (s.missing == 0) {
                    HorizontalDivider()
                    title("Después de salidas · " + money(s.gross - s.spent))
                }
            }
            if (s.missing > 0)
                note(
                    "${s.missing} movimientos sin costo histórico. Se incluyen en ventas, pero se excluyen de las ganancias.",
                    amber,
                )
            note(
                "La ganancia bruta resta el costo al vender. Incluye descuentos y devoluciones. Las salidas se restan solo en el resumen."
            )
            title("Ganancias por producto")
            field("Buscar producto", search) { search = it }
            val list = s.products.filter { it.name.contains(search.trim(), true) }
            if (list.isEmpty()) note("Sin partidas con costo registrado para este filtro.")
            paged(list) { r ->
                panel {
                    title(r.name)
                    note("${r.units} uds. netas · Ventas ${money(r.revenue)}")
                    Text("Costo · " + money(r.cost))
                    Text(
                        "Ganancia · " + money(r.gain),
                        fontWeight = FontWeight.Bold,
                        color = if (r.gain < 0) amber else ink,
                    )
                }
            }
        }
    }
}

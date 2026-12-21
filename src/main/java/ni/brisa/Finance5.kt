package ni.brisa

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.UUID

@Composable
internal fun Screen.cashTools() {
    val shut = log5.cut(me, todayKey()) != null || closures.any { it.day == todayKey() }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton({ detail = "Mi turno" }, Modifier.weight(1f), enabled = !busy) {
            Text(if (shut) "Turno cerrado" else "Mi turno")
        }
        OutlinedButton({ detail = "En espera" }, Modifier.weight(1f), enabled = !busy) {
            Text("En espera · " + pending5.size)
        }
    }
    if (resuming.isNotBlank())
        note(
            "Venta recuperada. Se conserva hasta el cobro. Vaciar el carrito la deja en espera.",
            amber,
        )
}

@Composable
internal fun Screen.waitPanel() {
    var label by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf("") }
    panel {
        title("Dejar una venta en espera")
        note("Sin cobro ni reserva de inventario. Al recuperar se aplican los precios actuales.")
        if (cart.isNotEmpty() && resuming.isEmpty()) {
            field("Nombre o referencia", label) { label = it }
            action("Guardar y liberar Caja", !busy && label.isNotBlank()) {
                val row =
                    Wait5(
                        UUID.randomUUID().toString(),
                        me,
                        label.trim(),
                        pendingRows(cart, discounts),
                    )
                task {
                    d.hold(me, row)
                    clearBasket()
                    detail = ""
                }
            }
        } else if (cart.isNotEmpty())
            note("Cobra o vacía el carrito antes de recuperar otra venta.")
    }
    if (pending5.isEmpty()) note("No hay ventas en espera para tu usuario.")
    paged(pending5) { row ->
        panel {
            title(row.label)
            note(date(row.at))
            val rows = row.contents()
            val items = products.associateBy { it.id }
            rows.forEach { (id, n, bp) ->
                val p = items[id]
                Text(
                    "$n × ${p?.name?:"Producto ausente"}" + if (bp > 0) " · −${percent(bp)}" else ""
                )
            }
            val ok =
                rows.all { (id, n, _) -> items[id]?.let { !it.archived && it.stock >= n } == true }
            if (!ok) note("Revisa las existencias antes de recuperar.", amber)
            action("Recuperar en Caja", ok && !busy && cart.isEmpty()) {
                if (cart.isEmpty()) {
                    rows.forEach { (id, n, bp) ->
                        cart[id] = n
                        if (bp > 0) discounts[id] = bp
                    }
                    resuming = row.uid
                    detail = ""
                    query = ""
                    scanned = ""
                }
            }
            if (deleting != row.uid)
                TextButton({ deleting = row.uid }, enabled = !busy && resuming != row.uid) {
                    Text("Descartar")
                }
            else
                Row {
                    TextButton({ deleting = "" }) { Text("Cancelar") }
                    TextButton(
                        {
                            task {
                                d.discard(me, row.uid)
                                deleting = ""
                            }
                        },
                        enabled = !busy,
                    ) {
                        Text("Confirmar descarte")
                    }
                }
        }
    }
}

@Composable
internal fun Screen.shiftPanel() {
    val key = todayKey()
    val total = shiftTotals(me, key, sales, expenses, log5)
    val mine = log5.filter { it.actor == me }
    val closed = mine.cut(me, key)
    val opened = mine.any { it.kind == "Apertura" && it.day == key }
    var start by remember(key) { mutableStateOf("") }
    var end by remember(key) { mutableStateOf("") }
    var confirm by remember(key) { mutableStateOf(false) }
    panel(true) {
        note("$key · $me", mint)
        title("Esperado · " + money(total.expected))
        Text("Fondo inicial   " + money(total.opening))
        Text("Ventas netas   " + money(total.sales))
        tenders.forEach { method ->
            val rows = sales.filter { it.actor == me && it.dayOf().toString() == key }
            Text("   $method   " + money(rows.sumOf { it.byMethod(method) }))
        }
        Text("+ Abonos recibidos   " + money(total.income))
        Text("− Pagos a cuentas   " + money(total.out))
        Text("− Gastos   " + money(total.spent))
    }
    if (closed != null || closures.any { it.day == key })
        note("Cierre registrado. Las ventas se habilitan el próximo día.")
    else {
        if (!opened)
            panel {
                title("Apertura de caja")
                note("Registra una vez el fondo en córdobas. Si se omite se considera cero.")
                field("Fondo inicial · C$", start, true) { start = it }
                action("Registrar apertura", !busy && cents(start) in 0..MAX_COUNT) {
                    val value = cents(start)
                    task { d.shift(me, key, true, value, total) }
                }
            }
        panel {
            title("Cierre de mi turno")
            note(
                "Solo cierra tus operaciones de hoy en esta caja. Convierte los dólares a córdobas."
            )
            field("Efectivo contado · C$", end, true) {
                end = it
                confirm = false
            }
            val n = cents(end)
            if (n in 0..MAX_COUNT) Text("Diferencia · " + money(n - total.expected))
            action(
                if (confirm) "Confirmar cierre de mi turno" else "Cerrar mi turno",
                !busy && n in 0..MAX_COUNT,
            ) {
                if (confirm)
                    task {
                        d.shift(me, key, false, n, total)
                        confirm = false
                    }
                else confirm = true
            }
        }
    }
    title("Historial de turnos")
    paged(log5.filter { it.kind == "Corte" && (admin || it.actor == me) }) {
        panel {
            note(it.day + " · " + it.actor)
            Text(it.memo)
            Text("Contado · " + money(it.amount))
        }
    }
}

@Composable
internal fun Screen.accountsPanel() {
    if (!admin) return
    var kind by remember { mutableStateOf(debtTypes.first()) }
    var adding by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf("") }
    choices(debtTypes, kind) {
        kind = it
        adding = false
        selected = ""
    }
    var others by remember { mutableStateOf(false) }
    if (cloud.connected)
        choices(listOf("Esta caja", "Otras cajas"), if (others) "Otras cajas" else "Esta caja") {
            others = it == "Otras cajas"
        }
    if (others && cloud.connected) {
        val remote = cloud.peers
        val debts = remote.filter { it.optString(1) == kind }
        note(
            "Solo consulta · Datos de la última sincronización. Los nombres y abonos se gestionan en la caja de origen."
        )
        if (debts.isEmpty()) note("No se han recibido cuentas de otras cajas.")
        paged(debts) { row ->
            val paid =
                remote.filter {
                    it.optString(1) in settlements &&
                        it.optString(7) == row.optString(5) &&
                        it.optString(0) == row.optString(0)
                }
            panel {
                title("Caja " + row.optString(0) + " · " + row.optString(5).take(8))
                note(row.optString(2) + " · " + row.optString(6))
                Text("Saldo · " + money(row.optLong(4) - paid.sumOf { it.optLong(4) }))
                paid.forEach {
                    note(it.optString(2) + " · " + it.optString(1) + " " + money(it.optLong(4)))
                }
            }
        }
        return
    }
    val rows = log5.filter { it.kind == kind }
    panel(true) {
        note("SALDO DE ESTA CAJA · " + kind.uppercase(), mint)
        title(money(rows.sumOf { log5.balanceOf(it) }))
        Text("Los abonos mueven efectivo. No duplican ventas ni gastos.")
    }
    note(
        "Registra los abonos en la caja que originó la cuenta. Las ventas a crédito se incluyen automáticamente."
    )
    OutlinedButton({ adding = !adding }, Modifier.fillMaxWidth()) {
        Text(if (adding) "Cancelar" else "Nueva cuenta")
    }
    if (adding)
        panel {
            var name by remember { mutableStateOf("") }
            var value by remember { mutableStateOf("") }
            var ref by remember { mutableStateOf("") }
            val uid = remember { UUID.randomUUID().toString() }
            field(if (kind == "Por cobrar") "Cliente" else "Proveedor", name) { name = it }
            field("Importe · C$", value, true) { value = it }
            field("Referencia", ref) { ref = it }
            val n = cents(value)
            val type = kind
            action("Guardar cuenta", !busy && n in 1..MAX_COUNT && name.isNotBlank()) {
                task {
                    d.debt(me, type, name, n, ref, uid)
                    adding = false
                }
            }
        }
    field("Buscar nombre o referencia", filter) { filter = it }
    paged(
        rows
            .filter { (it.label + " " + it.memo).contains(filter.trim(), true) }
            .sortedBy { log5.balanceOf(it) == 0L }
    ) { row ->
        key(row.uid) {
            val balance = log5.balanceOf(row)
            panel {
                title(row.label)
                note(row.day + " · " + row.memo)
                Text("Original " + money(row.amount) + " · Saldo " + money(balance))
                TextButton({ selected = if (selected == row.uid) "" else row.uid }) {
                    Text(if (selected == row.uid) "Ocultar" else "Movimientos y abonos")
                }
                if (selected == row.uid) {
                    log5
                        .filter { it.ref == row.uid && it.kind in settlements }
                        .forEach {
                            note(
                                date(it.at) +
                                    " · " +
                                    it.actor +
                                    " · " +
                                    it.kind +
                                    " " +
                                    money(it.amount)
                            )
                        }
                    if (balance > 0)
                        key(balance) {
                            var amount by remember { mutableStateOf("") }
                            val token = remember { UUID.randomUUID().toString() }
                            val n = cents(amount)
                            field("Abono en efectivo · C$", amount, true) { amount = it }
                            action(
                                if (kind == "Por cobrar") "Registrar cobro" else "Registrar pago",
                                !busy && n in 1..balance,
                            ) {
                                task {
                                    d.settle(me, row.uid, n, balance, token)
                                    selected = ""
                                }
                            }
                        }
                }
            }
        }
    }
}

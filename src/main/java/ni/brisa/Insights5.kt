package ni.brisa

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import org.json.JSONArray

fun JSONArray.peerSale() =
    Sale(
        "",
        getString(3),
        getString(5),
        getLong(8),
        optLong(10),
        "",
        getLong(2),
        totalNio = getLong(4),
        parts = optString(12, ""),
        origin = optLong(13, 0),
        currency = getString(7),
    )

@Composable
fun Screen.dashboard5() {
    var all by remember { mutableStateOf(false) }
    var monthly by remember { mutableStateOf(false) }
    if (cloud.connected)
        choices(
            listOf("Esta caja", "Todas las cajas"),
            if (all) "Todas las cajas" else "Esta caja",
        ) {
            all = it == "Todas las cajas"
        }
    val remote = if (all) cloud.peers else emptyList()
    val rows =
        remember(sales, remote) {
            sales + remote.filter { it.optString(1) == "Venta" }.map { it.peerSale() }
        }
    val costs =
        remember(expenses, remote) {
            expenses +
                remote
                    .filter { it.optString(1) == "Gasto" }
                    .map {
                        Expense(
                            it.getString(2),
                            it.getString(3),
                            it.getString(5),
                            it.getLong(4),
                            "",
                        )
                    }
        }
    val previous = day.minusDays(1)
    val current = remember(day, rows, costs) { summarize(rows, costs, day, day) }
    val before = remember(day, rows, costs) { summarize(rows, costs, previous, previous) }
    panel(true) {
        note("VENTAS · $day", mint)
        title(money(current.net))
        val diff = current.net - before.net
        Text("Día anterior · " + money(before.net))
        Text("Variación · " + (if (diff > 0) "+" else "") + money(diff))
        HorizontalDivider()
        if (current.missing == 0) {
            Text("Ganancia bruta · " + money(current.gross))
            Text("Gastos · " + money(current.spent))
            title("Después de gastos · " + money(current.gross - current.spent))
        } else note("Faltan costos históricos en ${current.missing} movimientos.", mint)
        if (all) note("Otras cajas según última sincronización.", mint)
    }
    panel {
        title("Ventas netas")
        choices(listOf("Semana", "Meses"), if (monthly) "Meses" else "Semana") {
            monthly = it == "Meses"
        }
        val bars =
            remember(rows, monthly, day) {
                val totals =
                    rows.groupBy { if (monthly) it.dayOf().withDayOfMonth(1) else it.dayOf() }
                (if (monthly) 5 downTo 0 else 6 downTo 0).map {
                    val key =
                        if (monthly) day.withDayOfMonth(1).minusMonths(it.toLong())
                        else day.minusDays(it.toLong())
                    key.format(DateTimeFormatter.ofPattern(if (monthly) "MM/yy" else "dd/MM")) to
                        totals[key].orEmpty().filter { it.dayOf() <= day }.sumOf { it.totalNio }
                }
            }
        val peak = bars.maxOf { abs(it.second) }.coerceAtLeast(1)
        for ((label, n) in bars) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                note(label)
                Text(money(n))
            }
            Box(Modifier.fillMaxWidth().height(7.dp).background(Color(0xffe4eeeb))) {
                Box(
                    Modifier.fillMaxWidth(abs(n).toFloat() / peak)
                        .fillMaxHeight()
                        .background(if (n < 0) amber else ink)
                )
            }
        }
    }
    val start = if (monthly) day.withDayOfMonth(1).minusMonths(5) else day.minusDays(6)
    val period = remember(rows, costs, start, day) { summarize(rows, costs, start, day) }
    note("$start — $day · Incluye devoluciones")
    title("Más vendidos")
    if (period.missing > 0) note("Listado parcial por movimientos sin detalle histórico.", amber)
    val top = period.products.filter { it.units > 0 }.sortedByDescending { it.units }.take(10)
    if (top.isEmpty()) note("Sin unidades vendidas en este período.")
    top.forEachIndexed { i, p -> Text("${i+1}. ${p.name} · ${p.units} uds. · ${money(p.revenue)}") }
    title("Rendimiento por cajero")
    rows
        .filter { it.dayOf() in start..day }
        .groupBy { it.actor }
        .toList()
        .sortedByDescending { it.second.sumOf { s -> s.totalNio } }
        .forEach { (actor, list) ->
            panel {
                val n = list.count { !it.returned() }
                val net = list.sumOf { it.totalNio }
                title(actor)
                Text("$n ventas · ${money(net)}")
                note(
                    "Devoluciones · ${list.size-n} · Promedio neto " +
                        if (n > 0) money(net / n) else "—"
                )
            }
        }
}

private data class AuditLine(val at: Long, val actor: String, val text: String)

@Composable
fun Screen.audit5() {
    var query by remember { mutableStateOf("") }
    field("Usuario, producto o acción", query) { query = it }
    note("Actividad local · Los cambios recibidos de otras cajas se identifican como Nube.")
    val report =
        remember(log5, moves5, products, expenses, closures) {
            val items = products.associateBy { it.id }
            (log5.map {
                    AuditLine(
                        it.at,
                        it.actor,
                        it.kind +
                            " · " +
                            it.label +
                            " " +
                            it.memo +
                            if (it.amount > 0) " " + money(it.amount) else "",
                    )
                } +
                    moves5.map {
                        AuditLine(
                            it.date,
                            it.actor,
                            it.reason + " · " + items[it.product]?.name + " · " + it.delta + " uds.",
                        )
                    } +
                    expenses.map {
                        AuditLine(it.at, it.actor, it.category + " · " + money(it.amount))
                    } +
                    closures.map { AuditLine(it.at, it.actor, "Cierre del día · " + it.day) })
                .sortedByDescending { it.at }
        }
    paged(report.filter { (it.actor + " " + it.text).contains(query.trim(), true) }) { row ->
        panel {
            note(date(row.at) + " · " + row.actor)
            Text(row.text)
        }
    }
}

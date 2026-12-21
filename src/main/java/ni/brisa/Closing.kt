package ni.brisa

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.time.format.DateTimeFormatter

const val MAX_COUNT = 999_999_999_999_999L

@Entity
data class DayClose(
    @PrimaryKey val day: String,
    val actor: String,
    val at: Long,
    val tickets: Int,
    val expected: Long,
    val cash: Long,
    val bac: Long,
    val lafise: Long,
    val banpro: Long,
    val wallet: Long,
    val pending: Long,
    @ColumnInfo(defaultValue = "0") val spent: Long = 0,
    @ColumnInfo(defaultValue = "0") val adjustment: Long = 0,
) {
    fun deposits() = bac + lafise + banpro + wallet

    fun counted() = cash + deposits()

    fun balance(): String {
        val delta = counted() + pending + spent - expected - adjustment
        return when {
            delta < 0 -> "Faltan " + money(-delta)
            delta > 0 -> "Sobran " + money(delta)
            else -> "Caja cuadrada"
        }
    }

    fun amounts() = listOf(cash, bac, lafise, banpro, wallet, pending)
}

val MIGRATION_2_3 =
    object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE DayClose (day TEXT NOT NULL PRIMARY KEY, actor TEXT NOT NULL,
            at INTEGER NOT NULL, tickets INTEGER NOT NULL, expected INTEGER NOT NULL,
            cash INTEGER NOT NULL, bac INTEGER NOT NULL, lafise INTEGER NOT NULL,
            banpro INTEGER NOT NULL, wallet INTEGER NOT NULL, pending INTEGER NOT NULL)"""
            )
        }
    }

fun reconcile(actor: String, day: String, rows: List<Sale>, amounts: List<Long>) =
    DayClose(
        day,
        actor,
        System.currentTimeMillis(),
        rows.count { !it.returned() },
        rows.fold(0L) { a, s -> Math.addExact(a, s.totalNio) },
        amounts[0],
        amounts[1],
        amounts[2],
        amounts[3],
        amounts[4],
        amounts[5],
    )

@Composable
fun Screen.closingPanel() {
    val key = day.toString()
    val label = day.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))
    val saved = closures.find { it.day == key }
    val rows = sales.filter { stamp(it.date).toLocalDate() == day }
    val names =
        listOf(
            "Efectivo en caja",
            "BAC",
            "LAFISE",
            "Banpro",
            "Billetera móvil",
            "Tarjeta sin depositar",
        )
    val logos = listOf(0, R.drawable.bac, R.drawable.lafise, R.drawable.banpro, 0, 0)
    val inputs = remember(key) { mutableStateListOf("", "", "", "", "", "") }
    var confirm by remember(key) { mutableStateOf(false) }
    val amounts =
        saved?.amounts() ?: inputs.mapIndexed { i, v -> if (i > 0 && v.isBlank()) 0L else cents(v) }
    val card = rows.filter { it.method == "Tarjeta" }.sumOf { it.totalNio }.coerceAtLeast(0)
    val valid = amounts.all { it in 0..MAX_COUNT } && amounts.last() <= card
    val outgoing = dailyExpenses()
    val flow = log5.daily(key).cashFlow()
    val entry =
        saved
            ?: reconcile(me, key, rows, amounts)
                .copy(
                    spent = outgoing.sumOf { it.amount },
                    adjustment = flow - rows.sumOf { it.byMethod(CREDIT) },
                )
    val due = cashDue(rows, entry.spent) + flow
    panel(true) {
        note("$label · ${entry.tickets} ventas en este dispositivo", mint)
        title("Ventas netas · ${money(entry.expected)}")
        if (rows.any { it.returned() })
            note(
                "Devoluciones ya restadas · " +
                    money(-rows.filter { it.returned() }.sumOf { it.totalNio }),
                mint,
            )
        tenders.forEach { m -> Text("$m   ${money(rows.sumOf { it.byMethod(m) })}") }
        if (saved != null) note("Cerró ${saved.actor} · ${date(saved.at)}", mint)
    }
    panel {
        title("Dinero en efectivo")
        Text("Venta neta   ${money(entry.expected)}")
        Text("Fondo + cobros − pagos   " + money(flow))
        Text("− Gastos   ${money(entry.spent)}")
        categories.forEach { c ->
            val subtotal = outgoing.filter { it.category == c }.sumOf { it.amount }
            if (subtotal > 0) note("$c · ${money(subtotal)}")
        }
        tenders.drop(1).forEach { m -> Text("− $m   " + money(rows.sumOf { it.byMethod(m) })) }
        HorizontalDivider()
        title("Total efectivo esperado · " + money(due))
        if (valid) {
            Text("Efectivo en caja   " + money(entry.cash))
            val delta = entry.cash - due
            Text(
                when {
                    delta < 0 -> "Faltan " + money(-delta) + " en efectivo"
                    delta > 0 -> "Sobran " + money(delta) + " en efectivo"
                    else -> "Efectivo cuadrado"
                }
            )
        }
    }
    panel {
        title("Recuento en C$")
        if (saved == null)
            note(
                "Incluye el fondo inicial y los abonos recibidos. Convierte los dólares a C$. Escribe 0 si no hay efectivo. Los demás campos vacíos cuentan como cero."
            )
        names.forEachIndexed { i, name ->
            if (i == 1) title("Depósitos recibidos")
            if (i == 5 && card == 0L) return@forEachIndexed
            if (i == 5)
                note("Incluye aquí solo pagos con tarjeta que aún no figuren en los depósitos.")
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (logos[i] != 0)
                    Image(
                        painterResource(logos[i]),
                        null,
                        Modifier.width(84.dp).height(38.dp).background(Color.White).padding(4.dp),
                    )
                if (saved == null) field("$name · C$", inputs[i], true) { inputs[i] = it }
                else Text("$name   ${money(amounts[i])}")
            }
        }
    }
    if (valid)
        panel(true) {
            note("TOTAL DE DEPÓSITOS", mint)
            title(money(entry.deposits()))
            Text("Efectivo + depósitos   ${money(entry.counted())}")
            Text(
                "Esperado sin gastos ni pendientes   ${money(entry.expected+entry.adjustment-entry.spent-entry.pending)}"
            )
            HorizontalDivider()
            title(entry.balance())
        }
    else
        note(
            if (amounts.last() > card) "El pendiente supera las ventas con tarjeta."
            else "Ingresa el efectivo y revisa los montos. Usa hasta dos decimales."
        )
    if (saved == null) action("Cerrar el día", valid && !busy) { confirm = true }
    if (confirm)
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("¿Cerrar el $label?") },
            text = {
                Text(
                    "Ventas ${money(entry.expected)}\nGastos ${money(entry.spent)}\nEfectivo esperado ${money(due)}\nEfectivo contado ${money(entry.cash)}\nEfectivo y depósitos ${money(entry.counted())}\n${entry.balance()}\n\nEl cierre es definitivo. No podrás registrar más ventas para esa fecha en este dispositivo."
                )
            },
            dismissButton = { TextButton({ confirm = false }) { Text("Revisar") } },
            confirmButton = {
                Button({
                    confirm = false
                    task {
                        d.closeDay(me, key, rows.map { it.id }, amounts)
                        detail = ""
                    }
                }) {
                    Text("Confirmar cierre")
                }
            },
        )
}

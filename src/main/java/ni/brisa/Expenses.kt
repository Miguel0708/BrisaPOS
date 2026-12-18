package ni.brisa

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.time.format.DateTimeFormatter

val categories =
    listOf(
        "Pago de salarios",
        "Pago de alquiler",
        "Pago al banco",
        "Gastos de producción",
        "Gastos de transporte",
        "Gastos de impuestos",
    )

@Entity
data class Expense(
    val day: String,
    val actor: String,
    val category: String,
    val amount: Long,
    val memo: String,
    val at: Long = System.currentTimeMillis(),
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
)

@Entity
data class Quote(
    val vendor: String,
    val item: String,
    val unit: String,
    val price: Long,
    val day: String,
    val ref: String,
    val actor: String,
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
)

val MIGRATION_3_4 =
    object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE DayClose ADD COLUMN spent INTEGER NOT NULL DEFAULT 0")
            db.execSQL(
                """CREATE TABLE Expense (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            day TEXT NOT NULL, actor TEXT NOT NULL, category TEXT NOT NULL, amount INTEGER NOT NULL,
            memo TEXT NOT NULL, at INTEGER NOT NULL)"""
            )
            db.execSQL(
                """CREATE TABLE Quote (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            vendor TEXT NOT NULL, item TEXT NOT NULL, unit TEXT NOT NULL, price INTEGER NOT NULL,
            day TEXT NOT NULL, ref TEXT NOT NULL, actor TEXT NOT NULL)"""
            )
        }
    }

fun cashDue(rows: List<Sale>, spent: Long) =
    rows.filter { it.method == "Efectivo" }.sumOf { it.totalNio } - spent

fun Screen.dailyExpenses() = expenses.filter { it.day == day.toString() }

@Composable
fun Screen.expensePanel() {
    val key = day.toString()
    val history = dailyExpenses()
    var category by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    var memo by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val amount = cents(value)
    panel(true) {
        note(day.format(DateTimeFormatter.ofPattern("dd/MM/yyyy")) + " · Salidas en efectivo", mint)
        title(money(history.sumOf { it.amount }))
        categories.forEach { c ->
            val total = history.filter { it.category == c }.sumOf { it.amount }
            if (total > 0) Text("$c · ${money(total)}")
        }
    }
    if (closures.none { it.day == key })
        panel {
            title("Registrar salida")
            note(
                "Incluye solo pagos en efectivo de esta caja. Un depósito de ventas no es un gasto."
            )
            categories.forEach { c -> FilterChip(category == c, { category = c }, { Text(c) }) }
            field("Monto en C$", value, true) { value = it }
            field("Nota o referencia", memo) { memo = it }
            action("Guardar salida", !busy && category.isNotEmpty() && amount in 1..MAX_COUNT) {
                confirm = true
            }
        }
    if (confirm)
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(category) },
            text = { Text("¿Descontar ${money(amount)} del efectivo del $key?") },
            dismissButton = { TextButton({ confirm = false }) { Text("Cancelar") } },
            confirmButton = {
                Button({
                    confirm = false
                    val expense = Expense(key, me, category, amount, memo.trim())
                    task {
                        d.spend(expense)
                        detail = ""
                    }
                }) {
                    Text("Confirmar salida")
                }
            },
        )
    if (history.isNotEmpty()) title("Movimientos del día")
    history.forEach { e ->
        panel {
            Text(e.category + " · " + money(e.amount))
            if (e.memo.isNotEmpty()) Text(e.memo)
            note(date(e.at) + " · " + e.actor)
        }
    }
}

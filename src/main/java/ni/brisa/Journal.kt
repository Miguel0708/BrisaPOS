package ni.brisa

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.time.LocalDate
import java.util.UUID
import org.json.JSONArray

const val MIXED = "Mixto"
const val CREDIT = "Crédito"
val paymentTypes = methods + listOf(MIXED, CREDIT)

fun todayKey() = LocalDate.now().toString()

@Entity
data class Entry5(
    val kind: String,
    val actor: String,
    val amount: Long = 0,
    val label: String = "",
    val ref: String = "",
    val memo: String = "",
    val day: String = todayKey(),
    val at: Long = System.currentTimeMillis(),
    @PrimaryKey val uid: String = UUID.randomUUID().toString(),
)

@Entity
data class Wait5(
    @PrimaryKey val uid: String,
    val actor: String,
    val label: String,
    val lines: String,
    val at: Long = System.currentTimeMillis(),
)

val MIGRATION_5_6 =
    object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE Entry5(kind TEXT NOT NULL,actor TEXT NOT NULL,amount INTEGER NOT NULL,label TEXT NOT NULL,ref TEXT NOT NULL,memo TEXT NOT NULL,day TEXT NOT NULL,at INTEGER NOT NULL,uid TEXT NOT NULL PRIMARY KEY)"""
            )
            db.execSQL(
                """CREATE TABLE Wait5(uid TEXT NOT NULL PRIMARY KEY,actor TEXT NOT NULL,label TEXT NOT NULL,lines TEXT NOT NULL,at INTEGER NOT NULL)"""
            )
            db.execSQL("ALTER TABLE DayClose ADD COLUMN adjustment INTEGER NOT NULL DEFAULT 0")
        }
    }

fun Sale.byMethod(type: String): Long =
    when {
        method == MIXED && type == "Efectivo" -> received
        method == MIXED && type == "Transferencia" -> totalNio - received
        method == CREDIT && type == "Efectivo" -> received
        method == CREDIT && type == CREDIT -> totalNio - received
        method == type -> totalNio
        else -> 0
    }

val tenders = methods + CREDIT

fun Sale.breakdown(): String =
    when (method) {
        MIXED -> "Efectivo " + money(received) + " · Transferencia " + money(totalNio - received)
        CREDIT ->
            if (!returned()) "Por cobrar " + money(totalNio)
            else
                "Reduce deuda " +
                    money(received - totalNio) +
                    " · Devolver efectivo " +
                    money(-received)
        else -> ""
    }

val debtTypes = listOf("Por cobrar", "Por pagar")
val settlements = listOf("Cobro", "Pago", "Nota de crédito")

fun List<Entry5>.balanceOf(row: Entry5) =
    row.amount - filter { it.kind in settlements && it.ref == row.uid }.sumOf { it.amount }

fun List<Entry5>.cashFlow() = sumOf {
    when (it.kind) {
        "Apertura",
        "Cobro" -> it.amount
        "Pago" -> -it.amount
        else -> 0L
    }
}

fun List<Entry5>.daily(key: String) = filter { it.day == key }

fun List<Entry5>.cut(actor: String, key: String) = firstOrNull {
    it.actor == actor && it.day == key && it.kind == "Corte"
}

fun Store.editable(actor: String, key: String) {
    require(closed(key) == null && journal().cut(actor, key) == null) {
        "Ya cerraste esta caja o tu turno para esa fecha."
    }
}

fun Store.audit(actor: String, description: String, ref: String = "", kind: String = "Cambio") {
    addEvent(Entry5(kind, actor, label = description, ref = ref))
}

fun Store.productChange(actor: String, p: Product, before: Product?) {
    if (before != null && before.price != p.price)
        audit(
            actor,
            "${p.sku} · ${p.name} · ${money(before.price)} → ${money(p.price)}",
            p.syncId,
            "Precio",
        )
    if (before != null && before.cost != p.cost)
        audit(actor, "${p.sku} · Costo ${money(before.cost)} → ${money(p.cost)}", p.syncId, "Costo")
    if (before == null || before.copy(stock = p.stock, price = p.price, cost = p.cost) != p) {
        val action =
            when {
                before == null -> "Alta"
                before.archived != p.archived -> if (p.archived) "Archivo" else "Reactivación"
                else -> "Edición"
            }
        audit(actor, "$action · ${p.sku} · ${p.name}", p.syncId)
    }
}

fun pendingRows(cart: Map<Long, Int>, discounts: Map<Long, Int>) =
    JSONArray(cart.map { (id, n) -> JSONArray(listOf(id, n, discounts[id] ?: 0)) }).toString()

fun Wait5.contents(): List<Triple<Long, Int, Int>> {
    val a = JSONArray(lines)
    return List(a.length()) { i ->
        a.getJSONArray(i).let { Triple(it.getLong(0), it.getInt(1), it.getInt(2)) }
    }
}

data class ShiftTotals(
    val sales: Long,
    val opening: Long,
    val income: Long,
    val out: Long,
    val spent: Long,
    val expected: Long,
)

fun shiftTotals(
    who: String,
    day: String,
    items: List<Sale>,
    costs: List<Expense>,
    log: List<Entry5>,
): ShiftTotals {
    val subset = log.daily(day).filter { it.actor == who }
    fun sum(kind: String) = subset.filter { it.kind == kind }.sumOf { it.amount }
    val sold = items.filter { it.actor == who && it.dayOf().toString() == day }
    val spent = costs.filter { it.actor == who && it.day == day }.sumOf { it.amount }
    return ShiftTotals(
        sold.sumOf { it.totalNio },
        sum("Apertura"),
        sum("Cobro"),
        sum("Pago"),
        spent,
        cashDue(sold, spent) + subset.cashFlow(),
    )
}

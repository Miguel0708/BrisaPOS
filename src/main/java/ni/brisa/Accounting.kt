package ni.brisa

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.math.RoundingMode
import java.time.LocalDate
import org.json.JSONArray

@Entity
data class Delivery(
    @PrimaryKey val token: String,
    val actor: String,
    val vendor: String,
    val ref: String,
    val rows: String,
    val at: Long = System.currentTimeMillis(),
    val day: String = stamp(at).toLocalDate().toString(),
)

val MIGRATION_4_5 =
    object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE Sale ADD COLUMN client TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE Sale ADD COLUMN origin INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE Sale ADD COLUMN parts TEXT NOT NULL DEFAULT ''")
            db.execSQL(
                """CREATE TABLE Delivery (token TEXT PRIMARY KEY NOT NULL, actor TEXT NOT NULL,
           vendor TEXT NOT NULL, ref TEXT NOT NULL, rows TEXT NOT NULL, at INTEGER NOT NULL, day TEXT NOT NULL)"""
            )
        }
    }

fun decimal(cents: Long) =
    cents.toBigDecimal().movePointLeft(2).stripTrailingZeros().toPlainString()

fun percent(bp: Int) = decimal(bp.toLong()) + " %"

fun proportion(amount: Long, n: Long, d: Long): Long {
    require(d > 0 && n in 0..d)
    return amount
        .toBigDecimal()
        .multiply(n.toBigDecimal())
        .divide(d.toBigDecimal(), 0, RoundingMode.HALF_UP)
        .longValueExact()
}

fun discounted(unit: Long, qty: Int, bp: Int): Long {
    require(bp in 0..10000 && qty >= 0)
    return proportion(Math.multiplyExact(unit, qty.toLong()), 10000L - bp, 10000L)
}

// Values in minor units. The cost and item identity are frozen at checkout.
data class Part(
    val product: Long,
    val key: String,
    val name: String,
    val qty: Int,
    val unit: Long,
    val cost: Long,
    val discount: Int = 0,
    val net: Long = discounted(unit, qty, discount),
    val paid: Long = net,
    val local: Long = net,
) {
    fun encode() =
        JSONArray(listOf(product, key, name, qty, unit, cost, discount, net, paid, local))

    fun label() =
        "$qty × $name · ${money(unit)} c/u" +
            (if (discount > 0) "  −${percent(discount)}" else "") +
            " = ${money(net)}"
}

fun packParts(rows: List<Part>) = JSONArray(rows.map { it.encode() }).toString()

fun unpackParts(value: String): List<Part> {
    if (value.isBlank()) return emptyList()
    val a = JSONArray(value)
    return (0 until a.length()).map {
        val r = a.getJSONArray(it)
        Part(
            r.getLong(0),
            r.getString(1),
            r.getString(2),
            r.getInt(3),
            r.getLong(4),
            r.getLong(5),
            r.getInt(6),
            r.getLong(7),
            r.getLong(8),
            r.getLong(9),
        )
    }
}

// A cumulative allocation keeps rounding residuals on the original ticket, even in USD.
fun allocate(rows: List<Part>, paid: Long, local: Long): List<Part> {
    val base = rows.fold(0L) { a, r -> Math.addExact(a, r.net) }
    var sum = 0L
    return rows.map { row ->
        val start = sum
        sum += row.net
        fun share(value: Long) = proportion(value, sum, base) - proportion(value, start, base)
        row.copy(paid = share(paid), local = share(local))
    }
}

fun Part.portion(previous: Int, n: Int): Part {
    require(n > 0 && previous >= 0 && n <= qty - previous) {
        "Se supera la cantidad pendiente de devolución."
    }
    fun split(v: Long) =
        proportion(v, (previous + n).toLong(), qty.toLong()) -
            proportion(v, previous.toLong(), qty.toLong())
    return copy(qty = n, net = split(net), paid = split(paid), local = split(local))
}

fun Sale.returned() = origin != 0L

fun Sale.caption() = if (returned()) "Devolución #$id · Factura #$origin" else "Factura #$id"

fun Sale.cleanDetail() = detail.replace(Regex(""" \[[^\n]*?] · """), " · ")

fun Sale.dayOf() = stamp(date).toLocalDate()

data class Intake(val product: Product, val quantity: Int, val cost: Long)

data class Margin(val name: String, val units: Long, val revenue: Long, val cost: Long) {
    val gain
        get() = revenue - cost
}

data class Summary(val net: Long, val spent: Long, val missing: Int, val products: List<Margin>) {
    val gross
        get() = products.sumOf { it.gain }
}

fun summarize(
    sales: List<Sale>,
    expenses: List<Expense>,
    start: LocalDate,
    end: LocalDate,
): Summary {
    require(!end.isBefore(start))
    val byKey = linkedMapOf<String, Margin>()
    var missing = 0
    var net = 0L
    for (s in sales) {
        if (s.dayOf() !in start..end) continue
        net += s.totalNio
        val rows = unpackParts(s.parts)
        if (rows.isEmpty() || rows.any { it.cost < 0 }) {
            missing++
            continue
        }
        val sign = if (s.returned()) -1L else 1L
        rows.forEach { r ->
            val before = byKey[r.key] ?: Margin(r.name, 0, 0, 0)
            byKey[r.key] =
                before.copy(
                    units = before.units + sign * r.qty,
                    revenue = before.revenue + sign * r.local,
                    cost = before.cost + sign * r.qty * r.cost,
                )
        }
    }
    val spent = expenses.filter { it.day in start.toString()..end.toString() }.sumOf { it.amount }
    return Summary(net, spent, missing, byKey.values.sortedByDescending { it.gain })
}

package ni.brisa

import androidx.room.Room
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import org.json.JSONArray
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Version5Test {
    private val dbName = "shop5.db"

    private fun db() =
        Room.databaseBuilder(RuntimeEnvironment.getApplication(), Local::class.java, dbName)
            .allowMainThreadQueries()
            .build()

    private fun init(d: Store) {
        d.saveUser(null, "admin", "12345678", true)
        d.saveUser("admin", "caja", "12345678", false)
        d.save("admin", Product("Pan", "General", "P1", "000001", 300, 1000, 20, 4))
    }

    @Test
    fun shiftsAndSplit() {
        val db = db()
        val d = db.store()
        init(d)
        val day = todayKey()
        fun drawer(who: String) = shiftTotals(who, day, d.sales(), d.expenses(), d.journal())
        d.shift("caja", day, true, 500, drawer("caja"))
        check(runCatching { d.shift("caja", day, true, 10, drawer("caja")) }.isFailure)
        val cart = mapOf(1L to 1)
        val row = Wait5("hold", "caja", "Primera", pendingRows(cart, mapOf(1L to 0)))
        d.hold("caja", row)
        check(d.sales().isEmpty() && d.product(1)!!.stock == 20 && d.waits("admin").isEmpty())
        check(runCatching { d.discard("admin", "hold") }.isFailure)
        db.close()
        val next = db()
        val a = next.store()
        check(a.waits("caja").single().contents().single() == Triple(1L, 1, 0))
        check(runCatching { a.charge("caja", "hold", cart, MIXED, 1000, 1000) }.isFailure)
        check(a.waits("caja").size == 1)
        val s = a.charge("caja", "hold", cart, MIXED, 350, 1000)
        check(a.charge("caja", "hold", cart, MIXED, 350, 1000) == s)
        check(a.waits("caja").isEmpty() && a.product(1)!!.stock == 19)
        check(s.byMethod("Efectivo") == 350L && s.byMethod("Transferencia") == 650L)
        val ticket = EscPos.ticket(s, 32).decodeToString()
        check("3.50" in ticket && "6.50" in ticket)
        val totals = shiftTotals("caja", day, a.sales(), a.expenses(), a.journal())
        check(totals.expected == 850L)
        a.shift("caja", day, false, 850, totals)
        check(runCatching { a.charge("caja", "x", cart, "Efectivo", 1000, 1000) }.isFailure)
        a.charge("admin", "y", cart, "Efectivo", 1000, 1000)
        a.closeDay("admin", day, a.sales().map { it.id }, listOf(1850L, 650L, 0L, 0L, 0L, 0L))
        check(a.closed(day)!!.balance() == "Caja cuadrada")
        check(
            ledger(a, "abcdefgh")
                .values
                .map { JSONArray(it) }
                .first { it.getString(1) == "Venta" && it.getString(5) == MIXED }
                .peerSale()
                .byMethod("Transferencia") == 650L
        )
        next.close()
    }

    @Test
    fun debtsMoneyAndRefunds() {
        val db = db()
        val d = db.store()
        init(d)
        val cart = mapOf(1L to 2)
        check(runCatching { d.charge("caja", "credit", cart, CREDIT, 0, 2000) }.isFailure)
        val s = d.charge("caja", "credit", cart, CREDIT, 0, 2000, customer = "Clara")
        check(d.product(1)!!.stock == 18 && cashDue(d.sales(), 0) == 0L)
        val debt = d.journal().single { it.kind == "Por cobrar" }
        check(runCatching { d.settle("caja", debt.uid, 1300, 2000, "ab") }.isFailure)
        d.settle("admin", debt.uid, 1300, 2000, "ab")
        check(runCatching { d.settle("admin", debt.uid, 1300, 2000, "ab2") }.isFailure)
        check(runCatching { d.settle("admin", debt.uid, 701, 700, "ab3") }.isFailure)
        val r = d.refund("admin", "refund", s.id, 1, 1, 0, "Roto")
        check(r.byMethod(CREDIT) == -700L && r.byMethod("Efectivo") == -300L)
        check(d.journal().balanceOf(debt) == 0L && d.product(1)!!.stock == 19)
        d.debt("admin", "Por pagar", "Casa", 800, "orig", "deuda")
        d.settle("admin", "deuda", 100, 800, "pago")
        check(d.journal().cashFlow() == 1200L && cashDue(d.sales(), 0) == -300L)
        check(ledger(d, "box").values.none { "Clara" in it || "Casa" in it })
        d.closeDay("admin", todayKey(), d.sales().map { it.id }, listOf(900L, 0L, 0L, 0L, 0L, 0L))
        check(d.closed(todayKey())!!.balance() == "Caja cuadrada")
        check(runCatching { d.settle("admin", "deuda", 100, 700, "pago2") }.isFailure)
        db.close()
    }

    @Test
    fun stockAndLabels() {
        val db = db()
        val d = db.store()
        init(d)
        val product = d.product(1)!!
        check(runCatching { d.physical("caja", mapOf(1L to (20 to 2))) }.isFailure)
        check(runCatching { d.physical("admin", mapOf(1L to (20 to 2), 3L to (1 to 0))) }.isFailure)
        check(d.product(1) == product)
        d.physical("admin", mapOf(1L to (20 to 2)))
        check(runCatching { d.physical("admin", mapOf(1L to (20 to 99))) }.isFailure)
        val counted = d.product(1)!!
        check(restock(counted, 30) == 12L && restock(counted, 0) == 3L)
        d.save("admin", counted.copy(price = 1300, cost = 320))
        d.expiry("admin", 1, "2030-01-01")
        check(d.journal().any { it.kind == "Precio" && it.actor == "admin" })
        check(d.journal().any { it.kind == "Costo" })
        check(ledger(d, "box").values.any { "2030-01-01" in it })
        val b = labelBitmap(product.code)
        check(b.width == 360 && (0 until b.width).any { b.getPixel(it, 50) == -16777216 })
        val job = RollReceipt(listOf(EscPos.Row(product.code, true, true)), b, 3)
        val data = EscPos.ticket(null, 32, internal58 = true, labelJob = job)
        val marker = listOf<Byte>(29, 118, 48, 0, 45, 0, 100, 0)
        val start = data.asList().windowed(marker.size).indexOf(marker)
        check(start >= 0 && data.decodeToString().contains(product.code))
        val pixels = IntArray(b.width * b.height) { i ->
            val byte = data[start + marker.size + i / 8].toInt()
            if ((byte and (128 shr (i % 8))) == 0) -1 else -16777216
        }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(b.width, b.height, pixels)))
        check(MultiFormatReader().decode(bitmap).text == product.code)
        check(runCatching { labelBitmap("CAFÉ") }.isFailure)
        db.close()
    }
}

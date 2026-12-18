package ni.brisa

import androidx.room.Room
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Shop42Test {
    private fun shop(): Local {
        val db =
            Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), Local::class.java)
                .allowMainThreadQueries()
                .build()
        db.store().saveUser(null, "ana", "12345678", true)
        return db
    }

    private val item = Product("Café", "Bebidas", "CAF-00", "", 600, 1250, 10, 1)

    @Test
    fun refundDiscountAndHistoricalCosts() {
        val db = shop()
        try {
            val d = db.store()
            d.saveUser("ana", "caja", "12345678", false)
            d.save("ana", item)
            val cuts = mapOf(1L to 1250)
            val cart = mapOf(1L to 3)
            val doc = estimate(d.products(), cart, "caja", 0, cuts)
            check(doc.total == 3281L)
            val s =
                d.charge(
                    "caja",
                    "A",
                    cart,
                    "Efectivo",
                    3500,
                    doc.total,
                    discounts = cuts,
                    customer = "  Ana   María ",
                )
            check(s.client == "Ana María")
            check("Ana María" !in ledger(d, "test").values.single())
            for (w in listOf(32, 48)) {
                val out = EscPos.ticket(s, w).decodeToString()
                check("Ana Maria" in out && "12.5 %" in out && "CAF-00" !in out)
                check("CAF-00" !in EscPos.ticket(null, w, estimate = doc).decodeToString())
            }
            check(d.product(1)!!.stock == 7 && d.sales().size == 1)
            d.save("ana", d.product(1)!!.copy(price = 2200, cost = 800))
            fun reverse(actor: String = "ana", token: String = "R", n: Int = 1, prev: Int = 0) =
                d.refund(actor, token, s.id, 1, n, prev, "Talla")
            check(runCatching { reverse("caja") }.isFailure)
            val ret = reverse()
            check(ret.total == -1094L && ret == reverse() && ret.origin == s.id)
            check(runCatching { reverse(token = "X") }.isFailure)
            check(runCatching { reverse(token = "Z", n = 3, prev = 1) }.isFailure)
            check(d.product(1)!!.stock == 8 && d.sales().size == 2)
            val day = s.dayOf()
            d.spend(Expense(day.toString(), "ana", "Gastos de impuestos", 100, ""))
            val summary = summarize(d.sales(), d.expenses(), day, day)
            check(summary.products.single() == Margin("Café", 2, 2187, 1200))
            check(summary.gross - summary.spent == 887L)
            check(summarize(d.sales(), d.expenses(), day.minusDays(2), day.minusDays(1)).net == 0L)
            d.closeDay("ana", day.toString(), d.sales().map { it.id }, listOf(2087, 0, 0, 0, 0, 0))
            check(d.closures().single().let { it.tickets == 1 && it.balance() == "Caja cuadrada" })
            check(runCatching { reverse(token = "Q", prev = 1) }.isFailure)
            check(d.product(1)!!.stock == 8)
        } finally {
            db.close()
        }
    }

    @Test
    fun splitRefundUsd() {
        val db = shop()
        try {
            val d = db.store()
            d.setRate("ana", 365000)
            d.save("ana", item)
            d.save("ana", Product("Té", "Bebidas", "T", "", 315, 999, 8, 1))
            val s = d.charge("ana", "A", mapOf(1L to 3, 2L to 2), "Tarjeta", 0, 5748, "USD", 365000)
            for ((id, qty) in listOf(1L to 3, 2L to 2)) repeat(qty) { n ->
                d.refund("ana", "$id-$n", s.id, id, 1, n, "Cambio")
            }
            check(d.sales().sumOf { it.total } == 0L && d.sales().sumOf { it.totalNio } == 0L)
            check(d.product(1)!!.stock == 10 && d.product(2)!!.stock == 8)
            check(
                summarize(d.sales(), emptyList(), s.dayOf(), s.dayOf()).products.all {
                    it.units == 0L && it.gain == 0L
                }
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun receivingMergeAndReadOnlyDownload() {
        val a = shop()
        val b = shop()
        try {
            val bucket =
                object : BusinessCloud {
                    var file: CloudFile? = null
                    var writes = 0
                    var peers = emptyMap<String, String>()

                    override fun read() = file

                    override fun write(bytes: ByteArray, etag: String?): Boolean {
                        check(file?.etag == etag)
                        file = CloudFile(bytes, (++writes).toString())
                        return true
                    }

                    override fun received(events: Map<String, String>) {
                        peers = events
                    }
                }
            val x = InventorySync(a, bucket)
            val y = InventorySync(b, bucket)
            val d = a.store()
            d.save("ana", item)
            x.run("ana", SyncMode.CREATE)
            y.run("ana", SyncMode.JOIN)
            val (vendor, rows) =
                readIntake(
                    "Proveedor: El Norte\n3 Café C$ 7.50 22.50\n2 Té 6.00 12.00\nTotal 34.50",
                    d.products(),
                )
            check(vendor == "El Norte" && rows.size == 2)
            val batch =
                listOf(
                    rows.first().intake()!!,
                    rows.last().copy(newItem = true, sku = "T", retail = "12").intake()!!,
                )
            check(
                runCatching {
                        d.receive(
                            "ana",
                            "bad",
                            vendor,
                            "1",
                            batch + Intake(item.copy(sku = "Q"), 0, 20),
                        )
                    }
                    .isFailure
            )
            check(d.products().single().stock == 10 && d.quotes().isEmpty())
            repeat(2) { d.receive("ana", "r", vendor, "1", batch) }
            check(d.deliveries().size == 1 && d.quotes().size == 2)
            check(runCatching { d.receive("ana", "r2", vendor, "1", batch) }.isFailure)
            check(d.product(1)!!.cost == 750L && d.product(1)!!.price == 1250L)
            b.store().adjust("ana", 1, "Salida", 1, "Muestra")
            x.run("ana")
            val count = bucket.writes
            check(y.download("ana"))
            check(bucket.writes == count && b.store().product(1)!!.stock == 12)
            check(bucket.peers.values.single().contains("El Norte"))
            y.run("ana")
            x.run("ana")
            check(d.product(1)!!.stock == 12 && b.store().products().size == 2)
            check(!x.download("ana"))
        } finally {
            a.close()
            b.close()
        }
    }

    @Test
    fun independentHidStreams() {
        val hid = HidScanner()
        val output = mutableListOf<String>()
        var time = 1L
        fun key(device: Int, ch: Char?) = hid.accept(device, time++, ch) { output.add(it) }
        for (i in 0..3) {
            key(41, "0012"[i])
            key(42, "9876"[i])
        }
        key(42, null)
        key(41, null)
        repeat(121) { key(41, 'X') }
        key(42, 'Z')
        key(41, null)
        key(42, null)
        check(output == listOf("9876", "0012", "Z"))
    }

    @Test
    fun encryptedFolderCopy() {
        val a = shop()
        val b = shop()
        try {
            val d = a.store()
            val replica = Replica(hub = java.util.UUID.randomUUID().toString())
            d.saveReplica(replica)
            b.store().saveReplica(Replica(hub = replica.hub))
            d.save("ana", item)
            val key = "a".repeat(64)
            val original = FolderFile.export(a, "ana", key)
            check(runCatching { FolderFile.merge(b, "ana", "wrong", original) }.isFailure)
            check(b.store().products().isEmpty())
            repeat(2) { FolderFile.merge(b, "ana", key, original) }
            check(b.store().products().single().stock == 10)
            b.store().adjust("ana", 1, "Salida", 1, "Prueba")
            d.adjust("ana", 1, "Entrada", 3, "Prueba")
            val updated = FolderFile.export(a, "ana", key)
            FolderFile.merge(b, "ana", key, updated)
            FolderFile.merge(b, "ana", key, original)
            check(b.store().product(1)!!.stock == 12)
            b.store().saveReplica(Replica(hub = java.util.UUID.randomUUID().toString()))
            check(runCatching { FolderFile.merge(b, "ana", key, updated) }.isFailure)
        } finally {
            a.close()
            b.close()
        }
    }

    @Test
    fun reopenWithReceiptsAndStock() {
        val ctx = RuntimeEnvironment.getApplication()
        fun open() =
            Room.databaseBuilder(ctx, Local::class.java, "reopen-42.db")
                .allowMainThreadQueries()
                .build()
        val db = open()
        try {
            val d = db.store()
            d.saveUser(null, "ana", "12345678", true)
            d.save("ana", item)
            d.receive("ana", "in", "Sur", "100", listOf(Intake(d.product(1)!!, 2, 800)))
            d.charge("ana", "s", mapOf(1L to 2), "Tarjeta", 0, 2500, customer = "Ana")
            d.refund("ana", "ret", 1, 1, 1, 0, "Cambio")
        } finally {
            db.close()
        }
        val again = open()
        try {
            val d = again.store()
            check(d.sales().size == 2 && d.sales().all { it.client == "Ana" })
            check(d.product(1)!!.stock == 11 && d.deliveries().single().ref == "100")
            check(d.refunds(1).single().totalNio == -1250L)
            check(unpackParts(d.receipt("s")!!.parts).single().cost == 800L)
        } finally {
            again.close()
        }
    }
}

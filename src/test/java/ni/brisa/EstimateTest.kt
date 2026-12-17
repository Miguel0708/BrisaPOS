package ni.brisa

import androidx.room.Room
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EstimateTest {
    @Test fun printOneOrManyThenPayOnlyOnce() {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),Local::class.java)
            .allowMainThreadQueries().build()
        try {
            val d = db.store()
            d.saveUser(null, "ana", "12345678", true)
            d.saveUser("ana", "caja", "12345678", false)
            d.save("ana", Product("Café", "Bebidas", "001", "", 500, 4510, 10, 2))
            d.save("ana", Product("Pan", "Panadería", "002", "", 100, 1025, 8, 1))
            val initial = d.products()
            val movements = initial.associate { it.id to d.history(it.id) }
            val cart = mapOf(1L to 2, 2L to 3)
            val one = estimate(initial, mapOf(1L to 1), "caja", 0)
            check(one.total == 4510L && one.dollars == null)
            val doc = estimate(initial, cart, "caja", 365000L)
            check(doc.total == 12095L && doc.units == 5L && doc.dollars == 331L)
            for (width in listOf(32,48)) for (quote in listOf(one,doc)) {
                val bytes = EscPos.ticket(null,width,InvoiceStyle("El Patio","8888"),quote)
                val out = bytes.decodeToString()
                check("COTIZACION" in out && "NO ES COMPROBANTE DE PAGO" in out)
                check("El Patio" in out && "Tel. 8888" in out && "Cafe [001]" in out)
                check("TOTAL COTIZADO "+money(quote.total) in out)
                check("Pago:" !in out && "Cambio:" !in out && "Comprobante #" !in out)
                if (quote == doc) check("3 x Pan [002]" in out && "C$ 30.75" in out && "US$ 3.31" in out)
                repeat(2) { EscPos.sendAll(bytes) { _,n -> n } }
            }
            check(initial == d.products() && d.sales().isEmpty() && d.closures().isEmpty())
            check(initial.all { movements[it.id] == d.history(it.id) })
            check(ledger(d, "test").isEmpty())
            fun pay() = d.charge("caja", "one-sale", cart, "Efectivo", 13000, doc.total)
            check(pay() == pay())
            check(d.sales().single().total == 12095L)
            check(d.product(1)!!.stock == 8 && d.product(2)!!.stock == 5)
        } finally { db.close() }
    }

    @Test fun stalePricesAndMissingProducts() {
        val p = Product("Papel","General","P","",30,80,5,1,id=10)
        val cart = mapOf(10L to 3)
        val doc = estimate(listOf(p),cart,"ana",0)
        check(doc.current(listOf(p),cart,0))
        for(changed in listOf(p.copy(price=90),p.copy(stock=1),p.copy(archived=true)))
            check(!doc.current(listOf(changed),cart,0))
        check(!doc.current(emptyList(),cart,0))
        check(runCatching { estimate(emptyList(),cart,"ana",0) }.isFailure)
        check(runCatching { estimate(listOf(p),emptyMap(),"ana",0) }.isFailure)
        check(runCatching { estimate(listOf(p),mapOf(10L to 6),"ana",0) }.isFailure)
    }
}

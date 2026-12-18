package ni.brisa

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Pos431Test {
    private val sale = Sale(token="K", id=21, actor="Ana", total=530, method="Efectivo",
        received=600, detail="2 × Cafe", client="Rosa")

    @Test fun defaultsAndUserChoice() {
        assertEquals(SUNMI, selectRoute(null, false, true, true))
        assertEquals(USB_PRINT, selectRoute(null, true, true, true))
        assertEquals(USB_PRINT, selectRoute(null, false, false, true))
        assertEquals(SYSTEM_PRINT, selectRoute(null, false, false, false))
        assertEquals(SUNMI, selectRoute(SUNMI, true, false, true))
        assertEquals("spp:AA", selectRoute("spp:AA", true, true, true))
        assertNull(runBlocking { RuntimeEnvironment.getApplication().probeSunmi() })
    }

    @Test fun narrowReceiptAndEstimateWithoutCutter() {
        val style = InvoiceStyle(name="Mi tienda", feed=2)
        val bytes = EscPos.ticket(sale, 32, style, internal58=true)
        assertArrayEquals(EscPos.ticket(sale, 32, style).dropLast(3).toByteArray(), bytes)
        val text = bytes.toString(Charsets.US_ASCII)
        for (part in listOf("Rosa", "2 x Cafe", "Comprobante #21", "TOTAL " + money(530),
                "Cambio: " + money(70), "Mi tienda")) assertTrue(text.contains(part))
        val doc = Estimate(listOf(EstimateLine(1,"AB","Muy largo ".repeat(10),2,265)), "Ana", 0)
        val rows = EscPos.rows(null, 32, style, doc)
        assertTrue(rows.all { it.text.length <= 32 })
        assertTrue(rows.any { it.text == "NO ES COMPROBANTE DE PAGO" })
        assertTrue(rows.any { it.bold && it.text == "TOTAL COTIZADO " + money(530) })
        assertTrue(EscPos.rows(null,32,style,null).any { it.text.contains("58 mm") })
    }

    @Test fun androidRollPaginatesWithoutMissingLines() {
        val rows = List(1000) { EscPos.Row(it.toString(), false, false) }
        val roll = RollReceipt(rows, null, 2)
        assertEquals(2284, roll.attributes().mediaSize!!.widthMils)
        val plan = roll.layout(164, 460)
        assertTrue(plan.pages > 1)
        val printed = (0 until plan.pages).flatMap {
            (plan.start(it) until minOf(rows.size, plan.start(it+1))).toList()
        }
        assertEquals(rows.indices.toList(), printed)
        assertEquals(1, RollReceipt(rows.take(8),null,1).layout(164,210).pages)
    }

    @Test fun sunmiChecksPaperAndDoesNotRetry() {
        var state = 4
        var accepts = true
        val jobs = mutableListOf<ByteArray>()
        val job = EscPos.ticket(sale, 32, internal58=true)
        fun send() = runBlocking {
            submit58(state, job) { data, complete ->
                jobs.add(data)
                complete(accepts)
            }
        }
        assertTrue(assertThrows(IOException::class.java) { send() }.message!!.contains("papel"))
        state = 5
        assertThrows(IOException::class.java) { send() }
        assertTrue(jobs.isEmpty())
        state = 1
        send()
        assertArrayEquals(job, jobs.single())
        accepts = false
        assertThrows(IOException::class.java) { send() }
        assertEquals(2, jobs.size)
    }
}

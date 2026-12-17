package ni.brisa

import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class UsbTest {
    private val base =
        Sale(
            token = "A",
            actor = "Ana",
            method = "Efectivo",
            total = 250,
            received = 500,
            detail = "1 × Café [017] · 2.50\n" + "A".repeat(90),
            id = 17,
        )

    @Test
    fun receiptUsesSaleCurrencyAndWidth() {
        val s = base.copy(currency = "USD", rate = 366243L, totalNio = 9156L)
        for (width in listOf(32, 48)) {
            val data = EscPos.ticket(s, width)
            assertArrayEquals(byteArrayOf(27, 64), data.take(2).toByteArray())
            assertArrayEquals(byteArrayOf(29, 86, 1), data.takeLast(3).toByteArray())
            val content = data.toString(Charsets.US_ASCII)
            assertTrue("Comprobante #17" in content)
            assertTrue("1 x Cafe [017]" in content)
            assertTrue("Cambio: " + money(250, "USD") in content)
            assertTrue("TOTAL " + money(250, "USD") in content)
            assertTrue(rateText(s.rate) in content)
            assertTrue(money(s.totalNio) in content)
            val runs = content.lines().filter { it.startsWith("AAA") }
            assertEquals("A".repeat(90), runs.joinToString(""))
            assertEquals(width, runs.maxOf { it.length })
        }
        val card = EscPos.ticket(base.copy(method = "Tarjeta"), 32).toString(Charsets.US_ASCII)
        assertTrue(money(250) in card)
        assertFalse("Cambio" in card || "Recibido" in card || "Equivalente" in card)
    }

    @Test
    fun printerControlCharactersAreRemovedFromUserText() {
        val injection = "\u001dV\u0000\u001b@\u0007"
        val poisoned = base.copy(actor = injection, detail = injection)
        val content = EscPos.ticket(poisoned, 32)
        assertEquals(1, content.count { it == 29.toByte() })
        assertEquals(0, content.count { it == 7.toByte() })
        assertEquals(
            EscPos.ticket(base, 32).count { it == 27.toByte() },
            content.count { it == 27.toByte() },
        )
    }

    @Test
    fun partialUsbWritesNeverRepeatBytesAndDisconnectIsAnError() {
        val data = ByteArray(11200) { (it % 253).toByte() }
        val written = ByteArrayOutputStream()
        EscPos.sendAll(data) { offset, count ->
            val accepted = minOf(count, 361)
            written.write(data, offset, accepted)
            accepted
        }
        assertArrayEquals(data, written.toByteArray())
        for (invalid in listOf(0, -1)) {
            assertThrows(IOException::class.java) {
                EscPos.sendAll(data) { offset, count -> if (offset > 0) invalid else count }
            }
        }
    }

    @Test
    fun hidKeepsLeadingZeroesAndRespectsDeviceTimeoutAndLengthBoundaries() {
        val hid = HidScanner()
        val codes = mutableListOf<String>()
        var time = 1L
        fun key(char: Char?, dev: Int = 1) {
            hid.accept(dev, time++, char) { codes.add(it) }
        }
        "0031009".forEach { key(it) }
        key(null)
        key(null)
        key('B')
        time += 500
        key('Z')
        key(null)
        key('1', 2)
        key('Q')
        key(null)
        repeat(121) { key('0') }
        key(null)
        key('X')
        hid.reset()
        key(null)
        assertEquals(listOf("0031009", "Z", "Q"), codes)
    }
}

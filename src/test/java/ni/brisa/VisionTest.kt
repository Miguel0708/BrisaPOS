package ni.brisa

import org.junit.Assert.assertEquals
import org.junit.Test

class VisionTest {
    @Test
    fun nationalPriceAndPrintedBarcode() {
        val result =
            parseLabel("SKU: A1\nCafé molido 250 g\nPrecio: C$ 1,250.90\nEAN 4 006381 333931")
        assertEquals(LabelData("Café molido 250 g", "1250.90", "4006381333931"), result)
    }

    @Test
    fun readsDollarPrefixAndPrefersDecodedCode() {
        val result =
            parseLabel(
                "OFERTA\nLeche entera US$ 2,35\nEAN 4006381333931",
                listOf("000234", "000234"),
            )
        assertEquals(LabelData("Leche entera", "2.35", "000234", true), result)
    }

    @Test
    fun internationalFormats() {
        assertEquals(
            LabelData("Queso ahumado", "1260.50", usd = true),
            parseLabel("Tienda\nProducto: Queso ahumado\n1.260,50 USD"),
        )
        assertEquals(LabelData("Pan", "24.00"), parseLabel("Pan\nNIO 24"))
        assertEquals(LabelData("Azúcar", "36.50"), parseLabel("Azúcar\nPrecio: 36,5"))
        assertEquals(LabelData("Aceite", "5.00", usd = true), parseLabel("Aceite\nUSD\n5.00"))
    }

    @Test
    fun rejectsInvalidOrAmbiguousNumbers() {
        assertEquals(LabelData(), parseLabel("4006381333932\n20%\nLote 456"))
        assertEquals("", parseLabel("1234567890123\nC$ 0.00\n1000 g").price)
        assertEquals("", parseLabel("C$ 1,23,45").price)
        assertEquals("", parseLabel("C$ 10\nC$ 15").price)
        assertEquals("", parseLabel("Pan", listOf("111", "222")).code)
        assertEquals("", parseLabel("", listOf("01\n23")).code)
    }
}

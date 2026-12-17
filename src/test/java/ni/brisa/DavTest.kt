package ni.brisa

import java.io.ByteArrayOutputStream
import java.io.InputStream
import okhttp3.ResponseBody.Companion.toResponseBody
import java.net.URL
import org.junit.Assert.*
import org.junit.Test

class DavTest {
    private val config =
        CloudConfig(
            "https://nube.example/dav/hogar/Brisa POS/",
            "duena",
            "solo-pruebas",
            "frase de ejemplo",
        )

    @Test
    fun validacionDeAcceso() {
        assertEquals(
            "https://nube.example/dav/hogar/Brisa%20POS/brisa-v2.bin",
            config.fileUrl().toString(),
        )
        assertFalse(config.toString().contains(config.password))
        assertFalse(config.toString().contains(config.phrase))
        for (url in
            listOf(
                "http://ejemplo.org/dav",
                "https://usr:pass@ejemplo.org",
                "https:///dav",
                "https://ejemplo.org/dav?param",
                "https://ejemplo.org/dav#fragmento",
                "https://ejemplo.org/%2e%2e/light",
                "https://ejemplo.org:65536",
            )) {
            assertThrows(IllegalArgumentException::class.java) { Dav(config.copy(folder = url)) }
        }
        assertThrows(IllegalArgumentException::class.java) { Dav(config.copy(phrase = "breve")) }
        assertThrows(IllegalArgumentException::class.java) { Dav(config.copy(user = "u:p")) }
    }

    @Test
    fun cifradoAutenticadoYTransportable() {
        val sender = InventoryCipher(config.phrase)
        val recipient = InventoryCipher(config.phrase)
        val original = "Café, 11 unidades, C$ 12.80".repeat(400).toByteArray()
        val wire = sender.seal(original, true)
        val next = sender.seal(original, false)
        assertFalse(wire.contentEquals(next))
        assertTrue(wire.size < original.size)
        assertArrayEquals(original, recipient.open(wire))
        assertArrayEquals(original, recipient.open(next))
        assertThrows(IllegalArgumentException::class.java) {
            InventoryCipher("otra frase de prueba").open(wire)
        }
        wire[wire.lastIndex] = (wire.last().toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java) { recipient.open(wire) }
        assertThrows(IllegalArgumentException::class.java) { sender.open(byteArrayOf(1, 2, 3)) }
    }

    private class Response(
        val status: Int,
        val tag: String? = null,
        val data: ByteArray = byteArrayOf(),
        val encoding: String? = null,
        val range: String? = null,
    ) {
        val body = ByteArrayOutputStream()
        lateinit var request: okhttp3.Request
        val requestMethod get() = request.method
        fun getRequestProperty(key:String) = request.header(key)
    }

    private fun mock(config: CloudConfig, next: (URL) -> Response): Dav {
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val reply = next(req.url.toUrl())
            reply.request = req
            req.body?.let { body ->
                val bytes = okio.Buffer()
                body.writeTo(bytes)
                reply.body.write(bytes.readByteArray())
            }
            okhttp3.Response.Builder().request(req).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(reply.status).message("test").body(reply.data.toResponseBody())
                .apply {
                    reply.tag?.let { header("ETag",it) }
                    reply.range?.let { header("Content-Range",it) }
                    reply.encoding?.let { header("Content-Encoding",it) }
                    if (reply.status == 302) header("Location","https://example.org/")
                }.build()
        }
        return Dav(config, client)
    }

    @Test
    fun creaDescargaYEvitaPisarseEntreTelefonos() {
        val sample = "Estado 1".toByteArray()
        val create = Response(201)
        val dav =
            mock(config) { url ->
                assertEquals(config.fileUrl().toString(), url.toString())
                create
            }
        assertTrue(dav.write(sample, null))
        assertEquals("PUT", create.requestMethod)
        assertEquals("*", create.getRequestProperty("If-None-Match"))
        assertNull(create.getRequestProperty("If-Match"))
        assertEquals("identity", create.getRequestProperty("Accept-Encoding"))
        assertTrue(create.getRequestProperty("Authorization")!!.startsWith("Basic "))
        assertEquals("close",create.getRequestProperty("Connection"))
        val tag = "\"revision1\""
        val server = Response(200, tag, create.body.toByteArray())
        val stale = Response(412)
        val retry = Response(204)
        val queue = mutableListOf(server, stale, retry)
        val other = mock(config) { queue.removeAt(0) }
        val remote = other.read()!!
        assertArrayEquals(sample, remote.bytes)
        assertEquals(tag, remote.etag)
        assertEquals("GET", server.requestMethod)
        assertFalse(other.write(sample, remote.etag))
        assertEquals(tag, stale.getRequestProperty("If-Match"))
        assertNull(stale.getRequestProperty("If-None-Match"))
        assertTrue(other.write(sample, "\"revision2\""))
        assertFalse(retry.body.toByteArray().contentEquals(stale.body.toByteArray()))
    }

    @Test
    fun rechazaRedireccionesEtiquetasDebilesYErrores() {
        assertNull(mock(config) { Response(404) }.read())
        for (status in listOf(206, 302, 401, 403, 429, 503)) {
            val response = Response(status)
            assertThrows(IllegalArgumentException::class.java) { mock(config) { response }.read() }
            assertEquals(config.fileUrl(),response.request.url.toUrl())
        }
        for (tag in listOf("W/\"v1\"", "*", "", "a\nb", "v1", "\"a\",\"b\"")) {
            val dav = mock(config) { Response(200, tag) }
            assertThrows(IllegalArgumentException::class.java) { dav.read() }
            assertThrows(IllegalArgumentException::class.java) { dav.write(byteArrayOf(), tag) }
        }
    }

    @Test fun reintentaLecturaInterrumpida() {
        var attempts = 0
        val dav = mock(config) {
            if (++attempts == 1) throw java.net.SocketException("interrumpida")
            Response(404)
        }
        assertNull(dav.read())
        assertEquals(2, attempts)
    }
    @Test fun diagnosticoPrivado() {
        val dav = mock(config) { throw java.net.UnknownHostException(config.password) }
        val ex = assertThrows(IllegalArgumentException::class.java) { dav.read() }
        assertTrue(ex.message!!.contains("Lectura · DNS"))
        assertFalse(ex.message!!.contains(config.password))
        val write = assertThrows(UnconfirmedWrite::class.java) { dav.write(byteArrayOf(1),null) }
        assertTrue(write.message!!.contains("Envío"))
    }

    @Test fun lecturaTrasProtocolException() {
        val plain = "inventario".toByteArray()
        val encrypted = InventoryCipher(config.phrase).seal(plain,true)
        val gzip = ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(gzip).use { it.write(encrypted) }
        val reply = Response(200, "\"rev\"", gzip.toByteArray(), "gzip")
        var tries = 0
        val service = mock(config) {
            if (++tries == 1) throw java.net.ProtocolException("unexpected end of stream")
            reply
        }
        assertArrayEquals(plain,service.read()!!.bytes)
        assertEquals(2,tries)
        assertNull(reply.request.header("Connection"))
    }

    @Test fun recuperarEOFConRangoCompleto() {
        val plain = "Café".toByteArray()
        val wire = InventoryCipher(config.phrase).seal(plain,true)
        val reply = Response(206, "\"v1\"", wire, range = "bytes 0-${wire.lastIndex}/${wire.size}")
        var calls = 0
        val api = mock(config) {
            if (++calls < 3) throw java.io.EOFException()
            reply
        }
        assertArrayEquals(plain, api.read()!!.bytes)
        assertEquals("bytes=0-",reply.request.header("Range"))
        assertEquals("identity",reply.request.header("Accept-Encoding"))
    }

    @Test fun noAceptaRangoIncompleto() {
        var calls = 0
        val service = mock(config) {
            if (++calls < 3) Response(200, "\"v1\"",byteArrayOf())
            else Response(206, "\"v1\"",ByteArray(100),range="bytes 0-99/391")
        }
        val error = assertThrows(IllegalArgumentException::class.java) { service.read() }
        assertTrue(error.message!!.contains("parte"))
        assertEquals(3,calls)
    }

    @Test fun cabeceraDeCompresionIncorrecta() {
        val plain = "cacao".toByteArray()
        val wire = InventoryCipher(config.phrase).seal(plain,true)
        val service = mock(config) { Response(200,"\"rev\"",wire,"gzip") }
        assertArrayEquals(plain,service.read()!!.bytes)
    }
}

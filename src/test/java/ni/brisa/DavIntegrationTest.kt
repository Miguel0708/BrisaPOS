package ni.brisa

import java.io.File
import java.net.Proxy
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class DavIntegrationTest {
    // El servidor temporal de prueba publica su CA y su puerto en este directorio.
    // Sin BRISA_DAV_TEST la prueba se omite. Solo se permite la interfaz de bucle local.
    @Test
    fun twoClientsOnRealWebDav() {
        val root = System.getenv("BRISA_DAV_TEST")
        assumeTrue(root != null)
        val dir = File(requireNotNull(root))
        val port = File(dir, "port").readText().trim().toInt()
        val ca =
            File(dir, "ca.pem").inputStream().use {
                CertificateFactory.getInstance("X.509").generateCertificate(it)
            }
        val trust =
            KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setCertificateEntry("brisa-test", ca)
            }
        val managers =
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(trust)
            }
        val tls = SSLContext.getInstance("TLS").apply { init(null, managers.trustManagers, null) }
        val config =
            CloudConfig(
                "https://127.0.0.1:$port/Brisa",
                "demo",
                File(dir, "password").readText().trim(),
                UUID.randomUUID().toString(),
            )
        fun client(c: CloudConfig) =
            Dav(c, okhttp3.OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                .sslSocketFactory(tls.socketFactory, managers.trustManagers.single() as javax.net.ssl.X509TrustManager))
        val a = client(config)
        val b = client(config)
        val first = """{"sku":"0012345","name":"Café Brisa","stock":21}""".toByteArray()
        val second = """{"sku":"0012345","name":"Café Brisa","stock":9,"rev":2}""".toByteArray()
        assertNull(a.read())
        assertTrue(a.write(first, null))
        val downloaded = requireNotNull(b.read())
        assertArrayEquals(first, downloaded.bytes)
        var calls = 0
        val retry = Dav(config, okhttp3.OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .sslSocketFactory(tls.socketFactory, managers.trustManagers.single() as javax.net.ssl.X509TrustManager)
            .addInterceptor { chain ->
                if (++calls < 3) throw java.io.EOFException()
                assertEquals("bytes=0-",chain.request().header("Range"))
                chain.proceed(chain.request())
            })
        assertArrayEquals(first, retry.read()!!.bytes)
        val raw = File(dir, "data/Brisa/brisa-v2.bin").readBytes()
        assertTrue(raw.decodeToString().startsWith("BRISA2.1"))
        assertFalse(raw.decodeToString().contains("0012345"))
        assertFalse(raw.decodeToString().contains("Café Brisa"))
        assertFalse(a.write(first, null))
        assertTrue(b.write(second, downloaded.etag))
        val current = requireNotNull(a.read())
        assertNotEquals(downloaded.etag, current.etag)
        assertArrayEquals(second, current.bytes)
        assertFalse(a.write(first, downloaded.etag))
        assertArrayEquals(second, requireNotNull(b.read()).bytes)
        val badPassword = client(config.copy(password = "wrong"))
        val wrongKey = client(config.copy(phrase = UUID.randomUUID().toString()))
        assertTrue(
            assertThrows(IllegalArgumentException::class.java) { badPassword.read() }
                .message
                .orEmpty()
                .contains("401")
        )
        assertTrue(
            assertThrows(IllegalArgumentException::class.java) { wrongKey.read() }
                .message
                .orEmpty()
                .contains("clave de inventario")
        )
    }
}

package ni.brisa

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Protocol
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLException
import org.json.JSONObject

data class CloudConfig(
    val folder: String,
    val user: String,
    val password: String,
    val phrase: String,
) {
    // No imprimir la configuración ni sus credenciales en trazas.
    override fun toString() = "CloudConfig(…)"

    internal fun fileUrl(): URL {
        require(user.isNotBlank() && ':' !in user && user.none { it.isISOControl() }) {
            "Revisa el usuario WebDAV"
        }
        require(password.isNotBlank() && password.none { it.isISOControl() }) {
            "Introduce la contraseña de aplicación WebDAV"
        }
        require(phrase.trim().length >= 12) {
            "Usa una clave de inventario de al menos 12 caracteres"
        }
        val urlError =
            "Usa la URL HTTPS directa de la carpeta WebDAV, sin credenciales, consultas ni fragmentos"
        return try {
            val uri = URI(folder.trim().replace(" ", "%20"))
            require(
                uri.scheme.equals("https", true) &&
                    !uri.host.isNullOrEmpty() &&
                    uri.rawUserInfo == null &&
                    uri.rawQuery == null &&
                    uri.rawFragment == null &&
                    (uri.port == -1 || uri.port in 1..65535) &&
                    uri.path.split('/').none { it == "." || it == ".." } &&
                    uri.path.none { it.isISOControl() || it == '\\' }
            )
            URL(uri.toASCIIString().trimEnd('/') + "/brisa-v2.bin")
        } catch (_: Exception) {
            throw IllegalArgumentException(urlError)
        }
    }
}

private const val MAX_PLAIN = 20 * 1024 * 1024
internal const val MAX_WIRE = MAX_PLAIN + 128 * 1024
private const val SALT_BYTES = 16
private const val IV_BYTES = 12
private const val GCM = "AES/GCM/NoPadding"
private const val TOO_LARGE = "El inventario de la nube supera el límite de 20 MiB"
private const val WRONG_KEY = "Revisa la clave de inventario. El archivo no se pudo autenticar."

internal fun InputStream.limitedBytes(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (true) {
        val n = read(buf)
        if (n < 0) return out.toByteArray()
        require(n <= limit - out.size()) { TOO_LARGE }
        out.write(buf, 0, n)
    }
}

// El archivo contiene firma de versión, sal, IV, GZIP cifrado y etiqueta GCM.
// La sal es del inventario. Cada escritura usa un IV nuevo incluso al reintentar.
internal class InventoryCipher(private val phrase: String) {
    private val random = SecureRandom()
    private val magic = "BRISA2.1".toByteArray()
    private val headerSize = magic.size + SALT_BYTES + IV_BYTES
    private var cached: Pair<ByteArray, SecretKey>? = null

    private fun key(salt: ByteArray): SecretKey {
        cached?.let { if (it.first.contentEquals(salt)) return it.second }
        val chars = phrase.toCharArray()
        val spec = PBEKeySpec(chars, salt, 600_000, 256)
        chars.fill('\u0000')
        val raw =
            try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        val result = SecretKeySpec(raw, "AES")
        raw.fill(0)
        cached = salt to result
        return result
    }

    @Synchronized
    fun seal(plain: ByteArray, creating: Boolean): ByteArray {
        require(plain.size <= MAX_PLAIN) { TOO_LARGE }
        val compressed = ByteArrayOutputStream()
        GZIPOutputStream(compressed).use { it.write(plain) }
        val salt =
            cached?.first?.takeUnless { creating } ?: ByteArray(SALT_BYTES).also(random::nextBytes)
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val header = magic + salt + iv
        val cipher = Cipher.getInstance(GCM)
        cipher.init(Cipher.ENCRYPT_MODE, key(salt), GCMParameterSpec(128, iv))
        cipher.updateAAD(header)
        return header + cipher.doFinal(compressed.toByteArray())
    }

    @Synchronized
    fun open(data: ByteArray): ByteArray {
        require(data.size <= MAX_WIRE) { TOO_LARGE }
        require(
            data.size >= headerSize + 16 && data.copyOfRange(0, magic.size).contentEquals(magic)
        ) {
            "El archivo remoto no es un inventario compatible de Brisa POS"
        }
        val salt = data.copyOfRange(magic.size, magic.size + SALT_BYTES)
        val iv = data.copyOfRange(headerSize - IV_BYTES, headerSize)
        val compressed =
            try {
                val cipher = Cipher.getInstance(GCM)
                cipher.init(Cipher.DECRYPT_MODE, key(salt), GCMParameterSpec(128, iv))
                cipher.updateAAD(data, 0, headerSize)
                cipher.doFinal(data, headerSize, data.size - headerSize)
            } catch (_: GeneralSecurityException) {
                throw IllegalArgumentException(WRONG_KEY)
            }
        return try {
            GZIPInputStream(compressed.inputStream()).use { it.limitedBytes(MAX_PLAIN) }
        } catch (_: IOException) {
            throw IllegalArgumentException("El inventario remoto está dañado")
        }
    }
}

private fun strongTag(tag: String?): String {
    require(
        tag != null &&
            tag.length in 2..1024 &&
            tag.first() == '"' &&
            tag.last() == '"' &&
            tag.substring(1, tag.lastIndex).all { it.code in 33..126 && it != '"' }
    ) {
        "Se requiere un servidor WebDAV con ETag fuerte para evitar sobrescribir cambios"
    }
    return tag
}

private fun httpError(status: Int): Nothing {
    val reason =
        when (status) {
            in 300..399 -> "Usa la URL WebDAV final sin redirecciones"
            401,
            403 -> "Revisa el usuario, la contraseña de aplicación y los permisos de la carpeta"
            404,
            405,
            409 -> "Comprueba que la carpeta WebDAV existe y admite escritura"
            413,
            507 -> "No hay espacio suficiente o el servidor limita el tamaño del inventario"
            423,
            429 -> "La nube está ocupada. Inténtalo de nuevo en unos segundos"
            else -> "El servidor WebDAV no completó la solicitud"
        }
    throw IllegalArgumentException("$reason (HTTP $status)")
}

/** Transporte bloqueante. Usar con Dispatchers.IO y conservar una instancia por conexión. */
internal class UnconfirmedWrite(reason: String) : IllegalArgumentException(reason)

class Dav internal constructor(config: CloudConfig, builder: OkHttpClient.Builder) : CloudTransport {
    constructor(config: CloudConfig) : this(config, OkHttpClient.Builder())

    private val url = config.fileUrl()
    private val cipher = InventoryCipher(config.phrase)
    private val auth = "Basic " + Base64.getEncoder()
        .encodeToString("${config.user}:${config.password}".toByteArray(Charsets.UTF_8))

    // Do not follow redirects with WebDAV credentials. Prefer HTTP/1.1 for
    // compatibility with servers that mishandle HTTP/2 streams on Android.
    private val negotiated = builder.followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS).build()
    private val standard = negotiated.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build()

    private fun base() = Request.Builder().url(url)
        .header("Authorization", auth)
        .header("Cache-Control", "no-cache, no-store")
        .header("User-Agent", "BrisaPOS/3.0 Android")
        .header("Accept", "*/*")

    private fun <T> request(req: Request, body: (Response) -> T): T {
        val reading = req.method == "GET"
        val stage = if (reading) "Lectura" else "Envío"
        for (attempt in 0..1) {
            var step = "cabeceras"
            try {
                val client = if (attempt == 0) standard else negotiated
                val call = if (attempt == 0) req.newBuilder()
                    .header("Accept-Encoding","identity").header("Connection","close").build() else req
                client.newCall(call).execute().use { response ->
                    step = "datos HTTP ${response.code}"
                    return body(response)
                }
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("$stage · " + e.message)
            } catch (_: SSLException) {
                throw IllegalArgumentException("$stage · Error HTTPS. Verifica fecha, hora y certificado del servidor.")
            } catch (e: IOException) {
                if (reading && req.header("Range") == null && attempt == 1 &&
                    (e is java.io.EOFException || e is java.net.ProtocolException)) throw RangeRetry()
                if (reading && attempt == 0 && req.header("Range") == null) {
                    Thread.sleep(700)
                    continue
                }
                val reason = when (e) {
                    is java.net.UnknownHostException -> "DNS · No se encontró el servidor. Prueba con otra red."
                    is java.net.ConnectException -> "No se pudo abrir la conexión al servidor."
                    is SocketTimeoutException -> "Se agotó el tiempo de espera."
                    is java.net.ProtocolException -> when {
                        e.message.orEmpty().contains("unexpected end", true) -> "Respuesta incompleta en $step."
                        e.message.orEmpty().contains("status line", true) -> "Estado HTTP inválido en $step."
                        else -> "Respuesta incompatible en $step."
                    }
                    is Incomplete -> "Descarga incompleta · ${e.progress}. Se conservó el inventario local."
                    is java.io.EOFException -> "La descarga se interrumpió en $step."
                    is java.net.SocketException -> "La conexión se interrumpió. Prueba con otra red."
                    else -> "Error de comunicación WebDAV."
                }
                val message = "$stage · $reason (" + e.javaClass.simpleName + ")"
                if (!reading) throw UnconfirmedWrite(message)
                throw IllegalArgumentException(message)
            } catch (_: Exception) {
                throw IllegalArgumentException("$stage · No se pudo completar la conexión segura.")
            }
        }
        error("Sin respuesta")
    }

    private class Incomplete(val progress: String) : java.io.EOFException()

    // Read a bounded body. Missing chunk terminators are recoverable only when
    // the complete encrypted envelope authenticates and any declared size matches.
    private fun receive(c: Response, expected: Long, tag: String): CloudFile {
        val payload = c.body ?: throw Incomplete("sin cuerpo HTTP ${c.code}")
        val size = payload.contentLength()
        require(size <= MAX_WIRE && expected <= MAX_WIRE) { TOO_LARGE }
        val bytes = ByteArrayOutputStream()
        val input = payload.byteStream()
        val buf = ByteArray(16384)
        var broken = false
        try {
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                require(n <= MAX_WIRE - bytes.size()) { TOO_LARGE }
                bytes.write(buf, 0, n)
            }
        } catch (e: IOException) {
            if (e is SSLException) throw e
            broken = true
        }
        val raw = bytes.toByteArray()
        val total = if (expected >= 0) expected else size
        val progress = "HTTP ${c.code} · ${raw.size} de ${if (total < 0) "?" else total.toString()} bytes"
        if (raw.isEmpty() || (size >= 0 && raw.size.toLong() != size) ||
            (expected >= 0 && raw.size.toLong() != expected)) throw Incomplete(progress)
        // Some intermediaries serve identity bytes with a stale gzip header.
        val wire = if (raw.size >= 2 && raw[0] == 31.toByte() && raw[1] == 139.toByte()) {
            try {
                GZIPInputStream(raw.inputStream()).use { it.limitedBytes(MAX_WIRE) }
            } catch (_: IOException) {
                throw Incomplete("$progress · gzip")
            }
        } else raw
        if (wire.size < 52) throw Incomplete(progress)
        return try {
            CloudFile(cipher.open(wire), tag)
        } catch (e: IllegalArgumentException) {
            if (broken) throw Incomplete(progress)
            throw e
        }
    }

    // Koofr exposes the primary drive at /dav/Koofr. Keep DAV for conditional
    // writes and verify that its version did not change during the alternate read.
    private fun koofrRead(path: String, length: Long, tag: String): CloudFile {
        val origin = "https://app.koofr.net"
        val mounts = base().url("$origin/api/v2/mounts").build()
        val drive = negotiated.newCall(mounts).execute().use { r ->
            require(r.code == 200) { "Unidades HTTP ${r.code}" }
            val json = r.body!!.byteStream().limitedBytes(1024*1024).decodeToString()
            val list = JSONObject(json).getJSONArray("mounts")
            (0 until list.length()).map { list.getJSONObject(it) }
                .singleOrNull { it.optBoolean("isPrimary") }?.getString("id")
                ?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]+")) }
                ?: throw IllegalArgumentException("No se identificó la unidad principal")
        }
        val endpoint = base().url("$origin/content/api/v2/mounts/$drive/files/get")
            .build().url.newBuilder().addQueryParameter("path",path).build()
        val download = base().url(endpoint).header("Accept-Encoding","identity").build()
        val result = negotiated.newCall(download).execute().use { r ->
            require(r.code == 200) { "Archivo HTTP ${r.code}" }
            receive(r,length,tag)
        }
        val check = base().head().header("Accept-Encoding","identity").build()
        standard.newCall(check).execute().use { r ->
            require(r.code == 200 && r.headers.values("ETag").singleOrNull() == tag) {
                "No se pudo confirmar la misma versión (HTTP ${r.code})"
            }
        }
        return result
    }

    private fun fetch(ranged: Boolean): CloudFile? {
        val req = base().get().header("Accept-Encoding", "identity")
        if (ranged) req.header("Range", "bytes=0-")
        return request(req.build()) { c ->
            when (val status = c.code) {
                404 -> null
                200, 206 -> {
                    val tag = strongTag(c.headers.values("ETag").singleOrNull())
                    var expected = -1L
                    if (status == 206) {
                        val range = Regex("bytes 0-([0-9]+)/([0-9]+)", RegexOption.IGNORE_CASE)
                            .matchEntire(c.header("Content-Range").orEmpty())
                        val end = range?.groupValues?.get(1)?.toLongOrNull()
                        expected = range?.groupValues?.get(2)?.toLongOrNull() ?: -1L
                        require(ranged && expected in 1..MAX_WIRE.toLong() && end == expected - 1) {
                            "El servidor solo entregó una parte del inventario. No se aplicaron cambios."
                        }
                    } else require(c.header("Content-Range") == null) {
                        "Respuesta parcial inesperada. No se aplicaron cambios."
                    }
                    try {
                        receive(c, expected, tag)
                    } catch (e: Incomplete) {
                        val target = req.build().url
                        if (!ranged || target.host != "app.koofr.net" || target.port != 443 ||
                            target.pathSegments.take(2) != listOf("dav","Koofr")) throw e
                        val path = target.pathSegments.drop(2).joinToString("/",prefix="/")
                        val length = if (expected >= 0) expected else c.body?.contentLength() ?: -1
                        c.close()
                        try {
                            koofrRead(path, length, tag)
                        } catch (err: Exception) {
                            val reason = when (err) {
                                is IllegalArgumentException -> err.message
                                is Incomplete -> err.progress
                                else -> "No se pudo leer la respuesta"
                            }
                            throw IllegalArgumentException("WebDAV · ${e.progress}. API Koofr · $reason. Se conservó el inventario local.")
                        }
                    }
                }
                else -> httpError(status)
            }
        }
    }

    override fun read(): CloudFile? {
        // A range from zero forces a fresh, explicitly sized response. Never
        // concatenate fragments from different versions or infer a missing file.
        return try {
            fetch(false)
        } catch (e: RangeRetry) {
            requireNotNull(fetch(true)) { "El archivo desapareció durante la lectura. Revisa la carpeta." }
        }
    }

    private class RangeRetry : Exception()

    override fun write(bytes: ByteArray, etag: String?): Boolean {
        val tag = etag?.let { strongTag(it) }
        val wire = cipher.seal(bytes, tag == null)
        val upload = base().put(wire.toRequestBody("application/octet-stream".toMediaType()))
        if (tag == null) upload.header("If-None-Match", "*")
        else upload.header("If-Match", tag)
        return request(upload.build()) { c ->
            when (val status = c.code) {
                200,
                201,
                204 -> true
                412 -> false
                else -> httpError(status)
            }
        }
    }
}

class CloudVault(context: Context) {
    private val prefs = context.getSharedPreferences("brisa.drive32", Context.MODE_PRIVATE)
    private val alias = "ni.brisa.drive.key.v1"

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun createKey(): SecretKey {
        val spec =
            KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
    }

    private fun <T> guarded(action: () -> T): T =
        try {
            action()
        } catch (_: Exception) {
            throw IllegalArgumentException(
                "No se pudo acceder al almacén seguro de Android. Vuelve a configurar la nube."
            )
        }

    fun load(): CloudConfig? = guarded {
        val saved = prefs.getString("sealed", null) ?: return@guarded null
        val bytes = Base64.getDecoder().decode(saved)
        val cipher = Cipher.getInstance(GCM)
        val key = keyStore().getKey(alias, null) as SecretKey
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV_BYTES))
        cipher.updateAAD(alias.toByteArray())
        val json =
            JSONObject(
                String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
            )
        CloudConfig(
            json.getString("folder"),
            json.getString("user"),
            json.getString("password"),
            json.getString("phrase"),
        )
    }

    fun save(config: CloudConfig, detachTeam: Boolean = false, validate: () -> Unit = {}) {
        validateDrive(config)
        val saved = guarded {
            val key = keyStore().getKey(alias, null) as? SecretKey ?: createKey()
            val plain =
                JSONObject()
                    .put("folder", config.folder)
                    .put("user", config.user)
                    .put("password", config.password)
                    .put("phrase", config.phrase)
                    .toString()
                    .toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance(GCM)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(alias.toByteArray())
            val iv = cipher.iv
            require(iv.size == IV_BYTES)
            Base64.getEncoder().encodeToString(iv + cipher.doFinal(plain))
        }
        validate()
        guarded {
            val edit = prefs.edit().putString("sealed", saved)
                .remove("paused").remove("offline")
            if (detachTeam) edit.putBoolean("localAccounts", true)
            check(edit.commit())
        }
    }

    val configured get() = prefs.contains("sealed")
    val paused get() = prefs.getBoolean("paused", false)
    val offline get() = prefs.getBoolean("offline", false)
    val localAccounts get() = prefs.getBoolean("localAccounts", false)

    fun useDirectory() {
        check(prefs.edit().remove("localAccounts").commit())
    }

    fun pause(value: Boolean) {
        require(configured) { "Vincula primero esta caja." }
        check(prefs.edit().putBoolean("paused", value).commit())
    }

    // A single durable edit disables both remote credentials and the legacy directory.
    // The Room accounts remain available with their existing salts, hashes and roles.
    fun clear(onlyLocal: Boolean = false) {
        check(prefs.edit().remove("sealed").remove("paused")
            .putBoolean("offline", onlyLocal).putBoolean("localAccounts", true).commit())
        runCatching { keyStore().deleteEntry(alias) }
    }
}

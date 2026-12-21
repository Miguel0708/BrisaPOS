package ni.brisa

import android.content.Context
import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.util.concurrent.TimeUnit
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

fun validateDrive(c: CloudConfig) {
    require(c.folder.matches(Regex("https://script[.]google[.]com/macros/s/[A-Za-z0-9_-]+/exec"))) {
        "Copia la URL de la aplicación web que termina en /exec."
    }
    require(c.password.matches(Regex("[a-f0-9]{64}"))) { "Revisa la clave de 64 caracteres." }
}

fun ledger(d: Store, device: String): Map<String, String> {
    val events = mutableMapOf<String, String>()
    fun add(type: String, key: String, vararg data: Any) {
        events["$device/$type/$key"] =
            JSONArray(listOf(device.take(8), type) + data.toList()).toString()
    }
    d.sales().forEach {
        // The cloud compares stored events byte for byte. Keep the 4.1 encoding for old tickets.
        if (it.parts.isBlank())
            add(
                "Venta",
                it.token,
                it.date,
                it.actor,
                it.totalNio,
                it.method,
                it.detail,
                it.currency,
                it.total,
                it.id,
                it.received,
                it.rate,
            )
        else
            add(
                "Venta",
                it.token,
                it.date,
                it.actor,
                it.totalNio,
                it.method,
                it.detail,
                it.currency,
                it.total,
                it.id,
                it.received,
                it.rate,
                it.parts,
                it.origin,
            )
    }
    d.deliveries().forEach {
        val lines = unpackParts(it.rows)
        add(
            "Recepción",
            it.token,
            it.day,
            it.actor,
            lines.sumOf { r -> r.net },
            it.vendor,
            lines.joinToString("\n") { r -> r.label() },
            it.at,
            it.ref,
            it.rows,
        )
    }
    d.expenses().forEach {
        add("Gasto", it.id.toString(), it.day, it.actor, it.amount, it.category, it.memo, it.at)
    }
    d.closures().forEach {
        add(
            "Cierre",
            it.day,
            it.day,
            it.actor,
            it.expected,
            it.balance(),
            it.at,
            it.cash,
            it.bac,
            it.lafise,
            it.banpro,
            it.wallet,
            it.spent,
            it.pending,
        )
    }
    d.journal().filter { it.kind in debtTypes+settlements+listOf("Apertura","Corte","Vencimiento") }.forEach{
        // Names and customer notes stay local. Reference by immutable account ID.
        val text=when{
            it.kind=="Corte" || it.kind=="Vencimiento" -> it.memo
            it.kind=="Por cobrar" && it.ref.isNotEmpty() -> it.memo
            else -> ""
        }
        add(it.kind,it.uid,it.day,it.actor,it.amount,it.uid,text,it.ref,it.at)
    }
    return events
}

internal class Drive(val c: CloudConfig, context: Context) : BusinessCloud {
    init {
        validateDrive(c)
    }

    private val app=context.applicationContext
    private val cache =
        context.applicationContext.getSharedPreferences("brisa.reports", Context.MODE_PRIVATE)
    private val client =
        OkHttpClient.Builder()
            .followRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(45, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .build()

    override fun received(events: Map<String, String>) {
        val value = JSONArray(events.values.map { JSONArray(it) }).toString()
        if (cache.getString(c.folder, null) != value)
            cache.edit().putString(c.folder, value).apply()
    }

    fun cached(): List<JSONArray> {
        val a = JSONArray(cache.getString(c.folder, "[]")!!)
        return (0 until a.length()).map { a.getJSONArray(it) }
    }

    internal fun call(body: JSONObject): JSONObject {
        val payload = body.put("key", c.password).put("station",app.tag5()).put("stationName",app.stationName()).toString()
        require(payload.length < 5000000) {
            "La base supera el límite de 5 millones de caracteres."
        }
        var req =
            Request.Builder()
                .url(c.folder)
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()
        repeat(3) {
            client.newCall(req).execute().use { r ->
                if (r.code in listOf(301, 302, 303)) {
                    val to = r.header("Location")?.let { req.url.resolve(it) }
                    require(
                        to != null &&
                            to.isHttps &&
                            to.port == 443 &&
                            to.host == "script.googleusercontent.com"
                    ) {
                        "Revisa el acceso de la implementación de Apps Script. Debe permitir acceso sin iniciar sesión."
                    }
                    req = Request.Builder().url(to).get().build()
                } else {
                    require(r.isSuccessful) {
                        "Google Drive · HTTP ${r.code}. Revisa la implementación."
                    }
                    val reply =
                        try {
                            JSONObject(r.body!!.string())
                        } catch (_: Exception) {
                            throw IllegalArgumentException(
                                "Google no devolvió datos de Brisa. Revisa permisos y URL /exec."
                            )
                        }
                    require(reply.optBoolean("ok")) {
                        reply.optString("error", "Revisa el script de Brisa.")
                    }
                    return reply
                }
            }
        }
        throw IllegalArgumentException("Demasiadas redirecciones de Google.")
    }

    override fun read(): CloudFile? {
        val r = call(JSONObject().put("op", "read"))
        if (r.optBoolean("empty")) return null
        return CloudFile(r.getJSONObject("book").toString().toByteArray(), r.getString("rev"))
    }

    override fun write(bytes: ByteArray, etag: String?): Boolean {
        try {
            return !call(
                    JSONObject()
                        .put("op", "write")
                        .put("rev", etag ?: "")
                        .put("book", JSONObject(bytes.decodeToString()))
                )
                .optBoolean("conflict")
        } catch (e: java.io.IOException) {
            throw UnconfirmedWrite("Envío sin confirmar. Comprueba Drive antes de repetir.")
        }
    }
}

@Composable
fun Screen.combinedReport() {
    val key = day.toString()
    val events =
        cloud.peers.filter {
            if (it.getString(1) == "Venta") stamp(it.getLong(2)).toLocalDate() == day
            else it.getString(2) == key
        }
    val local = sales.filter { stamp(it.date).toLocalDate() == day }
    val tickets = events.filter { it.getString(1) == "Venta" }
    val costs = events.filter { it.getString(1) == "Gasto" }
    panel(true) {
        note("$day · Local y otras cajas · ${cloud.badge}", mint)
        title("Ventas · " + money(local.sumOf { it.totalNio } + tickets.sumOf { it.getLong(4) }))
        tenders.forEach { method ->
            Text(
                method +
                    " · " +
                    money(
                        local.sumOf { it.byMethod(method) } + tickets.sumOf{it.peerSale().byMethod(method)}
                    )
            )
        }
        Text(
            "Gastos · " + money(dailyExpenses().sumOf { it.amount } + costs.sumOf { it.getLong(4) })
        )
        Text(
            "Cierres · " +
                (closures.count { it.day == key } + events.count { it.getString(1) == "Cierre" })
        )
    }
    note(
        "El total incluye este teléfono. Cada equipo cierra su efectivo por separado. Las otras cajas muestran su última sincronización."
    )
    title("Otras cajas")
    if (events.isEmpty()) note("Sin movimientos recibidos para esta fecha.")
    events
        .groupBy { it.getString(0) }
        .forEach { (id, list) ->
            title("Caja $id")
            list.forEach { a ->
                panel {
                    Text(a.getString(1) + " · " + money(a.getLong(4)) + " · " + a.getString(5))
                    note(a.getString(3))
                    if (a.getString(1) == "Cierre") {
                        listOf(
                                "Efectivo",
                                "BAC",
                                "LAFISE",
                                "Banpro",
                                "Billetera",
                                "Gastos",
                                "Tarjeta pendiente",
                            )
                            .forEachIndexed { i, n -> Text(n + " · " + money(a.getLong(7 + i))) }
                    } else {
                        Text(a.getString(6))
                        if(a.optString(1)=="Venta") Text(a.peerSale().breakdown())
                    }
                }
            }
        }
}

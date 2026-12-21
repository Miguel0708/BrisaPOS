package ni.brisa

import android.app.DatePickerDialog
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.ToneGenerator
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.oned.Code128Writer
import java.time.LocalDate
import kotlinx.coroutines.*

fun Screen.unknownCode(code: String) {
    msg("Código nuevo · $code")
    scope.launch(Dispatchers.Default) {
        val sound =
            runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 75) }.getOrNull()
                ?: return@launch
        try {
            sound.startTone(ToneGenerator.TONE_PROP_NACK, 200)
            delay(240)
        } finally {
            sound.release()
        }
    }
}

internal fun labelBitmap(code: String): Bitmap {
    require(code.length in 1..80 && code.all { it.code in 32..126 })
    val pixels =
        Code128Writer()
            .encode(
                code,
                BarcodeFormat.CODE_128,
                360,
                100,
                mapOf(com.google.zxing.EncodeHintType.MARGIN to 24),
            )
    require(pixels.width <= 360)
    return Bitmap.createBitmap(
        IntArray(360 * 100) { if (pixels[it % 360, it / 360]) -16777216 else -1 },
        360,
        100,
        Bitmap.Config.ARGB_8888,
    )
}

internal fun restock(p: Product, units: Long): Long {
    val target = maxOf(p.minimum.toLong() + 1, (units.coerceAtLeast(0) * 14 + 29) / 30)
    return (target - p.stock).coerceIn(0, 999999)
}

@Composable
internal fun Screen.expiryMap(): Map<String, String> {
    val remote = cloud.peers
    return remember(log5, remote) {
        val entries =
            remote
                .filter { it.optString(1) == "Vencimiento" }
                .map { Triple(it.optString(7), it.optLong(8), it.optString(6)) } +
                log5.filter { it.kind == "Vencimiento" }.map { Triple(it.ref, it.at, it.memo) }
        entries
            .groupBy { it.first }
            .mapValues { it.value.maxWith(compareBy({ v -> v.second }, { v -> v.third })).third }
            .filterValues { it.isNotBlank() }
    }
}

@Composable
internal fun Screen.stockLinks() {
    val dates = expiryMap()
    val limit = LocalDate.now().plusDays(30).toString()
    val count = products.count { !it.archived && (dates[it.syncId] ?: "9999-12-31") <= limit }
    if (count > 0) note("Vencidos o por vencer en 30 días · $count", amber)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton({ detail = "Control de stock" }, Modifier.weight(1f)) {
            Text("Control de stock")
        }
        OutlinedButton({ detail = "Conteo físico" }, Modifier.weight(1f)) { Text("Conteo físico") }
    }
}

@Composable
internal fun Screen.stock5() {
    val modes = listOf("Vencimientos", "Compras", "Precios", "Etiquetas")
    var mode by remember { mutableStateOf(modes[0]) }
    var search by remember { mutableStateOf("") }
    var selected by remember { mutableLongStateOf(-1) }
    val dates = expiryMap()
    val now = LocalDate.now()
    choices(modes, mode) {
        mode = it
        selected = -1
        search = ""
    }
    field("Nombre, SKU o código", search) { search = it }
    val list =
        products.filter {
            !it.archived &&
                listOf(it.sku, it.name, it.code).any { x -> x.contains(search.trim(), true) }
        }
    when (mode) {
        modes[0] -> {
            note(
                "Registra el vencimiento más próximo de cada producto. Actualízalo al retirar el lote."
            )
            paged(list.sortedBy { dates[it.syncId] ?: "9999-12-31" }) { p ->
                val value = dates[p.syncId]
                panel {
                    title(p.name)
                    note(p.sku)
                    note(
                        when {
                            value == null -> "Sin fecha"
                            value < now.toString() -> "Vencido · $value"
                            value <= now.plusDays(30).toString() -> "Por vencer · $value"
                            else -> "Vence · $value"
                        },
                        if (value != null && value <= now.plusDays(30).toString()) amber else muted,
                    )
                    Row {
                        TextButton(
                            {
                                val init =
                                    value?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                                        ?: now
                                DatePickerDialog(
                                        host,
                                        { _, y, m, d0 ->
                                            val date = LocalDate.of(y, m + 1, d0)
                                            if (admin && detail == "Control de stock")
                                                task { d.expiry(me, p.id, date.toString()) }
                                        },
                                        init.year,
                                        init.monthValue - 1,
                                        init.dayOfMonth,
                                    )
                                    .show()
                            },
                            enabled = !busy,
                        ) {
                            Text("Elegir fecha")
                        }
                        if (value != null)
                            TextButton({ task { d.expiry(me, p.id, "") } }, enabled = !busy) {
                                Text("Quitar fecha")
                            }
                    }
                }
            }
        }
        modes[1] -> {
            val sold =
                remember(sales, cloud.peers, now) {
                    val all =
                        sales +
                            cloud.peers.filter { it.optString(1) == "Venta" }.map { it.peerSale() }
                    val units = mutableMapOf<String, Long>()
                    all.filter { it.dayOf() in now.minusDays(29)..now }
                        .forEach { s ->
                            unpackParts(s.parts).forEach { r ->
                                units[r.key] =
                                    (units[r.key] ?: 0) + (if (s.returned()) -r.qty else r.qty)
                            }
                        }
                    units
                }
            val orders =
                list
                    .map { it to restock(it, sold[it.syncId] ?: 0) }
                    .filter { it.second > 0 }
                    .sortedByDescending { it.second }
            note(
                "Sugerencia para 14 días según ventas netas de los últimos 30 días y el mínimo más una unidad. Incluye las cajas sincronizadas. Verifica los vencimientos."
            )
            if (orders.isEmpty()) note("No hay faltantes para esta búsqueda.")
            paged(orders) { (p, q) ->
                panel {
                    title(p.name)
                    note(p.sku + " · En stock " + p.stock + " · Mínimo " + p.minimum)
                    Text("Comprar $q uds. · " + money(q * p.cost))
                }
            }
        }
        modes[2] -> {
            val rows =
                log5.filter {
                    it.kind in listOf("Precio", "Costo") &&
                        (it.label.contains(search, true) || list.any { p -> p.syncId == it.ref })
                }
            if (rows.isEmpty())
                note("Los cambios de precio y costo se registran desde la versión 5.0.")
            paged(rows) { x ->
                panel {
                    note(date(x.at) + " · " + x.actor)
                    Text(x.label)
                }
            }
        }
        else -> {
            note(
                "Code 128 · Elige una impresora compatible con imágenes o guarda un PDF con Android."
            )
            paged(list) { p ->
                panel {
                    title(p.name)
                    note(p.sku + " · " + money(p.price))
                    val code = p.code.ifBlank { p.sku }
                    if (selected != p.id) TextButton({ selected = p.id }) { Text("Ver etiqueta") }
                    else {
                        val b = remember(code) { runCatching { labelBitmap(code) }.getOrNull() }
                        if (b == null) note("Usa un código más corto sin acentos.", amber)
                        else {
                            Image(b.asImageBitmap(), "Código de barras")
                            Text(code)
                            val rows =
                                (code.chunked(30) + p.name.chunked(30) + money(p.price)).map {
                                    EscPos.Row(it, true, true)
                                }
                            PeripheralPanel(null, labelJob = RollReceipt(rows, b, 3))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Screen.count5() {
    val counted = remember { mutableStateMapOf<Long, Pair<Int, Int>>() }
    var find by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val catalog = products.filterNot { it.archived }
    fun put(p: Product, n: Int) {
        if (n !in 0..999999) return
        counted[p.id] = (counted[p.id]?.first ?: p.stock) to n
        confirm = false
    }
    val reader: (String) -> Unit = { code ->
        if (!busy && admin) {
            val exact = catalog.filter { it.sku.equals(code, true) || it.code.equals(code, true) }
            if (exact.size == 1) {
                val p = exact.first()
                put(p, (counted[p.id]?.second ?: 0) + 1)
                find = ""
            } else {
                find = code
                if (exact.isEmpty()) unknownCode(code) else msg("Elige el producto")
            }
        }
    }
    val live by rememberUpdatedState(reader)
    DisposableEffect(busy) {
        val handler: (String) -> Unit = { live(it) }
        if (!busy) scanHandler = handler
        onDispose { if (scanHandler === handler) scanHandler = null }
    }
    panel(true) {
        title("${counted.size} productos · ${counted.values.sumOf{it.second.toLong()}} unidades")
        note(
            "Una lectura suma una unidad. Solo se corrigen los artículos contados. Al salir se descarta el borrador.",
            mint,
        )
    }
    if (counted.isNotEmpty()) {
        action(if (confirm) "Confirmar correcciones" else "Revisar conteo", !busy) {
            if (!confirm) confirm = true
            else {
                val snapshot = counted.toMap()
                task {
                    d.physical(me, snapshot)
                    detail = ""
                }
            }
        }
    }
    if (!confirm) field("Buscar o escanear", find) { find = it }
    val shown =
        if (confirm) catalog.filter { it.id in counted }
        else
            catalog
                .filter { p -> listOf(p.name, p.sku, p.code).any { it.contains(find, true) } }
                .sortedByDescending { it.id in counted }
    paged(shown) { p ->
        key(p.id) {
            panel {
                val n = counted[p.id]
                title(p.name)
                note(p.sku + " · Registrado " + p.stock + " · Contado " + (n?.second ?: "—"))
                if (n != null && n.first != p.stock)
                    note("Cambió el stock. Quita y repite esta línea.", amber)
                if (!confirm)
                    Row {
                        TextButton({ put(p, (n?.second ?: 0) + 1) }) { Text("+ 1") }
                        TextButton({ put(p, (n?.second ?: 1) - 1) }) { Text("− 1") }
                        TextButton({ put(p, 0) }) { Text("Cero") }
                        if (n != null) TextButton({ counted.remove(p.id) }) { Text("Quitar") }
                    }
                else if (n != null) Text("Diferencia · ${n.second-n.first}")
            }
        }
    }
}

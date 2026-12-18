package ni.brisa

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.input.InputManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.Normalizer
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex

private const val SCANNER = "scanner"
private const val DISABLED = "off"
private const val AUTO = "auto"
private const val PRINTER = "printer"
private const val WIDTH = "columns"

private fun Context.usbPrefs() = getSharedPreferences("usb_devices", Context.MODE_PRIVATE)

private fun InputDevice.externalKeyboard(): Boolean =
    !isVirtual &&
        supportsSource(InputDevice.SOURCE_KEYBOARD) &&
        (if (android.os.Build.VERSION.SDK_INT >= 29) isExternal
        else vendorId != 0 || productId != 0)

/** HID scanners send ordinary key events and need no USB permission. */
class HidScanner(context: Context? = null) {
    private val prefs = context?.applicationContext?.usbPrefs()

    private class Scan {
        val buffer = StringBuilder()
        var last = 0L
        var overflow = false
    }

    private val inputs = mutableMapOf<Int, Scan>()

    fun reset() = inputs.clear()

    fun handle(e: KeyEvent, onCode: (String) -> Unit): Boolean {
        val device = e.device ?: return false
        if (!device.externalKeyboard()) return false
        val mode = prefs?.getString(SCANNER, AUTO) ?: AUTO
        if (mode == DISABLED || (mode != AUTO && mode != device.descriptor)) return false
        if (e.isCtrlPressed || e.isAltPressed || e.isMetaPressed) {
            inputs.remove(device.id)
            return false
        }
        val enter =
            e.keyCode == KeyEvent.KEYCODE_ENTER ||
                e.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
                e.keyCode == KeyEvent.KEYCODE_TAB
        val char =
            when (e.keyCode) {
                in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 ->
                    '0' + (e.keyCode - KeyEvent.KEYCODE_NUMPAD_0)
                else -> e.unicodeChar.takeIf { it in 32..65535 }?.toChar()
            }
        if (!enter && char == null) return false
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0)
            accept(device.id, e.eventTime, if (enter) null else char, onCode)
        return true
    }

    // Reject truncated identifiers instead of treating a suffix as another product.
    internal fun accept(device: Int, time: Long, char: Char?, onCode: (String) -> Unit) {
        val scan = inputs.getOrPut(device) { Scan() }
        if (time - scan.last !in 0L..400L) {
            scan.buffer.clear()
            scan.overflow = false
        }
        scan.last = time
        if (char == null) {
            inputs.remove(device)
            if (!scan.overflow)
                scan.buffer.toString().trim().takeIf { it.isNotEmpty() }?.let(onCode)
        } else if (scan.buffer.length < 120) scan.buffer.append(char) else scan.overflow = true
    }
}

// Portable ASCII avoids depending on firmware code pages. Strip escape characters from
// editable fields before adding any printer commands.
internal object EscPos {
    private fun safe(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace('×', 'x')
            .replace('·', '-')
            .replace(Regex("[^ -~]"), " ")

    fun ticket(
        s: Sale?,
        columns: Int,
        style: InvoiceStyle = InvoiceStyle(),
        estimate: Estimate? = null,
    ): ByteArray {
        require(s == null || estimate == null)
        require(columns == 32 || columns == 48)
        val out = ByteArrayOutputStream()
        fun command(vararg bytes: Int) = bytes.forEach { out.write(it) }
        fun line(text: String) {
            var remaining = safe(text).trim()
            while (remaining.length > columns) {
                val split = remaining.lastIndexOf(' ', columns).takeIf { it > 0 } ?: columns
                out.write(remaining.substring(0, split).toByteArray(Charsets.US_ASCII))
                out.write(10)
                remaining = remaining.substring(split).trimStart()
            }
            out.write(remaining.toByteArray(Charsets.US_ASCII))
            out.write(10)
        }
        val rule = "-".repeat(columns - 1)
        command(27, 64, 27, 97, 1, 27, 69, 1)
        out.write(style.raster(columns))
        line(style.name)
        command(27, 69, 0)
        if (style.address.isNotBlank()) line(style.address)
        if (style.phone.isNotBlank()) line("Tel. " + style.phone)
        if (estimate != null) {
            command(27, 69, 1)
            line("COTIZACION")
            command(27, 69, 0)
            line("NO ES COMPROBANTE DE PAGO")
            line(date(estimate.created))
            command(27, 97, 0)
            line("Atendio: " + estimate.actor)
            line(rule)
            line("Cant. x Producto")
            line("Precio unitario / Importe")
            line(rule)
            for ((i, row) in estimate.lines.withIndex()) {
                if (i > 0) line("")
                line("${row.quantity} x ${row.name}")
                if (row.discount > 0) line("Descuento " + percent(row.discount))
                val unit = "${money(row.unit)} c/u"
                val amount = "= ${money(row.subtotal)}"
                if (unit.length + 1 + amount.length <= columns) line("$unit $amount")
                else {
                    line(unit)
                    line(amount)
                }
            }
            line(rule)
            command(27, 69, 1)
            line("TOTAL COTIZADO " + money(estimate.total))
            command(27, 69, 0)
            estimate.dollars?.let {
                line("Equivalente: " + money(it, "USD"))
                line("1 USD = C$ " + rateText(estimate.rate))
            }
            command(27, 97, 1)
            line("Sin reserva de existencias")
        } else if (s == null) {
            line("Prueba de impresion USB")
            line(date(System.currentTimeMillis()))
            line(rule)
            line("$columns columnas")
        } else {
            fun amount(value: Long) = money(value, s.currency)
            line(if (s.returned()) "DEVOLUCION #" + s.id else "Comprobante #" + s.id)
            if (s.client.isNotBlank()) line("Cliente: " + s.client)
            line(date(s.date))
            command(27, 97, 0)
            line("Atendio: " + s.actor)
            line(rule)
            val rows = unpackParts(s.parts)
            if (rows.isNotEmpty() && !s.returned()) {
                rows.forEachIndexed { i, row ->
                    if (i > 0) line("")
                    line("${row.qty} x ${row.name}")
                    if (row.discount > 0) line("Descuento " + percent(row.discount))
                    val left = money(row.unit) + " c/u"
                    val right = money(row.net)
                    val space = columns - 1 - left.length - right.length
                    if (space > 0) line(left + " ".repeat(space) + right)
                    else {
                        line(left)
                        line("Importe " + right)
                    }
                }
                if (s.currency == "USD") line("Subtotal " + money(rows.sumOf { it.net }))
            } else {
                s.cleanDetail().lineSequence().forEachIndexed { i, row ->
                    if (i > 0 && !s.returned()) line("")
                    if (" c/u = " in row && " · " in row) {
                        line(row.substringBeforeLast(" · "))
                        line(row.substringAfterLast(" · "))
                    } else line(row)
                }
            }
            line(rule)
            command(27, 69, 1)
            line(if (s.returned()) "REEMBOLSO " + amount(-s.total) else "TOTAL " + amount(s.total))
            command(27, 69, 0)
            if (s.currency == "USD") {
                if (s.rate > 0) line("1 USD = C$ " + rateText(s.rate))
                line("Equivalente: " + money(s.totalNio))
            }
            line("Pago: " + s.method)
            if (!s.returned() && s.method == methods.first()) {
                line("Recibido: " + amount(s.received))
                line("Cambio: " + amount(s.received - s.total))
            }
            command(27, 97, 1)
            if (style.thanks.isNotBlank()) line(style.thanks)
        }
        command(27, 97, 0)
        repeat(style.feed.coerceIn(0, 5)) { command(10) }
        command(29, 86, 1)
        return out.toByteArray()
    }

    internal fun sendAll(bytes: ByteArray, send: (Int, Int) -> Int) {
        var offset = 0
        while (offset < bytes.size) {
            val part = minOf(4096, bytes.size - offset)
            val sent = send(offset, part)
            if (sent !in 1..part)
                throw IOException(
                    "La impresora no respondió. Revisa el papel y el cable antes de reintentar."
                )
            offset += sent
        }
    }
}

private data class Port(val usb: UsbInterface, val output: UsbEndpoint)

// Some thermal printers expose a vendor interface. Select these only on request.
private fun UsbDevice.printerPort(): Port? {
    val ports = (0 until interfaceCount).map(::getInterface)
    for (usb in ports.sortedBy { it.interfaceClass != UsbConstants.USB_CLASS_PRINTER }) {
        val printer = usb.interfaceClass == UsbConstants.USB_CLASS_PRINTER
        val generic =
            usb.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC &&
                usb.interfaceSubclass == 0 &&
                usb.interfaceProtocol == 0
        if ((!printer && !generic) || usb.alternateSetting != 0) continue
        for (i in 0 until usb.endpointCount) {
            val endpoint = usb.getEndpoint(i)
            if (
                endpoint.direction == UsbConstants.USB_DIR_OUT &&
                    endpoint.type == UsbConstants.USB_ENDPOINT_XFER_BULK
            )
                return Port(usb, endpoint)
        }
    }
    return null
}

private data class Printer(
    val address: String,
    val model: String,
    val title: String,
    val generic: Boolean,
)

private data class Reader(val descriptor: String, val label: String)

private data class Peripherals(val printers: List<Printer>, val keyboards: List<Reader>)

private fun UsbDevice.printer(): Printer? {
    val port = printerPort() ?: return null
    val model = "%04x:%04x".format(vendorId, productId)
    return Printer(
        deviceName,
        model,
        (productName?.takeIf { it.isNotBlank() } ?: "USB $model") + " · #$deviceId",
        port.usb.interfaceClass != UsbConstants.USB_CLASS_PRINTER,
    )
}

private fun Context.detectPeripherals(): Peripherals {
    val printers =
        runCatching {
                getSystemService(UsbManager::class.java)
                    ?.deviceList
                    ?.values
                    .orEmpty()
                    .mapNotNull { it.printer() }
                    .sortedBy { it.address }
            }
            .getOrDefault(emptyList())
    val keyboards =
        runCatching {
                val inputs =
                    getSystemService(InputManager::class.java)
                        ?: return@runCatching emptyList<Reader>()
                inputs.inputDeviceIds.toList().mapNotNull { id ->
                    inputs
                        .getInputDevice(id)
                        ?.takeIf { it.externalKeyboard() }
                        ?.let { Reader(it.descriptor, "${it.name} · HID $id") }
                }
            }
            .getOrDefault(emptyList())
    return Peripherals(printers, keyboards)
}

private fun UsbManager.connected(p: Printer): UsbDevice =
    deviceList[p.address]?.takeIf { it.printer() == p }
        ?: throw IOException("La impresora se desconectó. Conéctala y vuelve a intentar.")

// Android may return only the immutable intent. Never trust broadcast extras to establish
// the device or the grant. Ask UsbManager about the original selection again.
private suspend fun UsbManager.authorize(context: Context, p: Printer) {
    val device = connected(p)
    if (hasPermission(device)) return
    val action = context.packageName + ".USB_" + UUID.randomUUID()
    val intent =
        PendingIntent.getBroadcast(
            context,
            0,
            Intent(action).setPackage(context.packageName),
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
        )
    val done = CompletableDeferred<Unit>()
    val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == action) done.complete(Unit)
            }
        }
    ContextCompat.registerReceiver(
        context,
        receiver,
        IntentFilter(action),
        ContextCompat.RECEIVER_NOT_EXPORTED,
    )
    try {
        requestPermission(device, intent)
        withTimeoutOrNull(90000) { done.await() }
        if (!hasPermission(connected(p))) throw IOException("Autoriza el acceso USB para imprimir.")
    } finally {
        context.unregisterReceiver(receiver)
        intent.cancel()
    }
}

private val printLock = Mutex()

private suspend fun Context.printUsb(
    printer: Printer,
    sale: Sale?,
    columns: Int,
    estimate: Estimate?,
) {
    val usb =
        getSystemService(UsbManager::class.java) ?: throw IOException("USB host no disponible.")
    if (!printLock.tryLock()) throw IOException("Ya hay una impresión en curso.")
    try {
        usb.authorize(this, printer)
        withContext(Dispatchers.IO) {
            val device = usb.connected(printer)
            val port =
                device.printerPort() ?: throw IOException("Falta la salida de impresión USB.")
            val connection =
                usb.openDevice(device) ?: throw IOException("No se pudo abrir la impresora.")
            try {
                if (!connection.claimInterface(port.usb, !printer.generic))
                    throw IOException(
                        "La impresora está ocupada. Cierra otras aplicaciones de impresión."
                    )
                try {
                    val data = EscPos.ticket(sale, columns, invoiceStyle(this@printUsb), estimate)
                    EscPos.sendAll(data) { offset, count ->
                        connection.bulkTransfer(port.output, data, offset, count, 5000)
                    }
                } finally {
                    connection.releaseInterface(port.usb)
                }
            } finally {
                connection.close()
            }
        }
    } finally {
        printLock.unlock()
    }
}

@Composable fun Screen.UsbSettings() = PeripheralPanel(null)

@Composable fun Screen.PrintReceipt(s: Sale) = PeripheralPanel(s)

@Composable internal fun Screen.PrintEstimate(doc: Estimate) = PeripheralPanel(null, doc)

@Composable
private fun Screen.PeripheralPanel(s: Sale?, estimate: Estimate? = null) {
    val settings = s == null && estimate == null
    val context = host.applicationContext
    val prefs = remember { context.usbPrefs() }
    var hardware by remember { mutableStateOf(Peripherals(emptyList(), emptyList())) }
    // Hubs do not always send attachment broadcasts. Poll while a USB panel is visible.
    LaunchedEffect(host) {
        host.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                hardware = withContext(Dispatchers.IO) { context.detectPeripherals() }
                withContext(Dispatchers.IO) { delay(1800) }
            }
        }
    }
    var model by remember { mutableStateOf(prefs.getString(PRINTER, "")) }
    var address by remember { mutableStateOf("") }
    var columns by remember { mutableIntStateOf(prefs.getInt(WIDTH, 32)) }
    var status by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    val printers = hardware.printers
    val selected =
        printers.singleOrNull { it.address == address && it.model == model }
            ?: printers.singleOrNull { it.model == model }
            ?: printers.singleOrNull()?.takeIf { model.isNullOrEmpty() && !it.generic }
    val printScope = rememberCoroutineScope()
    panel {
        title(
            if (settings) "Impresora USB"
            else if (estimate != null) "Imprimir cotización" else "Imprimir recibo"
        )
        if (printers.isEmpty()) {
            note(
                "Conecta una impresora térmica ESC/POS al puerto USB OTG o a un hub con alimentación."
            )
        } else {
            if (settings || selected == null || printers.size > 1) {
                if (printers.any { it.generic })
                    note(
                        "Elige un dispositivo genérico solo si es tu impresora ESC/POS USB.",
                        amber,
                    )
                printers.forEach { printer ->
                    FilterChip(
                        selected == printer,
                        {
                            address = printer.address
                            model = printer.model
                            prefs.edit().putString(PRINTER, model).apply()
                            status = ""
                        },
                        { Text(printer.title + if (printer.generic) " · Genérico" else "") },
                        enabled = !sending,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else note(selected.title)
            choices(listOf("58 mm", "80 mm"), if (columns == 32) "58 mm" else "80 mm") {
                columns = if (it == "58 mm") 32 else 48
                prefs.edit().putInt(WIDTH, columns).apply()
            }
            action(
                if (sending) "Enviando…"
                else if (estimate != null) "Enviar cotización a impresora"
                else if (s == null) "Imprimir prueba" else "Imprimir #" + s.id,
                enabled = selected != null && !sending,
            ) {
                val destination = selected ?: return@action
                if (sending) return@action
                sending = true
                val width = columns
                status = "Acepta el permiso USB si Android lo solicita."
                printScope.launch {
                    try {
                        context.printUsb(destination, s, width, estimate)
                        status =
                            if (estimate != null) "Cotización enviada a la impresora."
                            else "Enviado a la impresora. Revisa el recibo."
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IOException) {
                        status = e.message ?: "No se pudo imprimir."
                    } catch (_: Exception) {
                        status = "No se pudo imprimir. Revisa la conexión USB y el permiso."
                    } finally {
                        sending = false
                    }
                }
            }
        }
        if (status.isNotBlank()) note(status)
    }
    if (settings) {
        var mode by remember { mutableStateOf(prefs.getString(SCANNER, AUTO)) }
        panel {
            title("Lector de códigos")
            note(
                "Modo teclado HID con sufijo Enter o Tab. Escanea en Caja o Inventario para buscar, o en Producto para llenar el código."
            )
            choices(
                listOf("Automático", "Apagado"),
                when (mode) {
                    AUTO -> "Automático"
                    DISABLED -> "Apagado"
                    else -> ""
                },
            ) {
                mode = if (it == "Apagado") DISABLED else AUTO
                prefs.edit().putString(SCANNER, mode).apply()
            }
            note(
                "${hardware.keyboards.size} dispositivos HID. Para dos lectores simultáneos conecta ambos al hub y elige Automático."
            )
            var add by remember { mutableStateOf(prefs.getBoolean("scanAdd", false)) }
            choices(listOf("Buscar", "Agregar en Caja"), if (add) "Agregar en Caja" else "Buscar") {
                add = it == "Agregar en Caja"
                prefs.edit().putBoolean("scanAdd", add).apply()
            }
            note(
                "Agregar en Caja suma una unidad por lectura. Buscar conserva las últimas lecturas en pantalla."
            )
            if (hardware.keyboards.isEmpty()) note("No hay teclados HID externos conectados.")
            if (mode == AUTO)
                note(
                    "Automático usa todos los teclados externos. Si usas otro teclado, selecciona el lector aquí."
                )
            else if (mode != DISABLED && hardware.keyboards.none { it.descriptor == mode })
                note("El lector seleccionado está desconectado.", amber)
            hardware.keyboards.forEach { reader ->
                FilterChip(
                    mode == reader.descriptor,
                    {
                        mode = reader.descriptor
                        prefs.edit().putString(SCANNER, mode).apply()
                    },
                    { Text(reader.label) },
                )
            }
        }
    }
}

internal fun Context.autoAdd() = usbPrefs().getBoolean("scanAdd", false)

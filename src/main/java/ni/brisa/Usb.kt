package ni.brisa

import android.app.PendingIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.TextButton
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

private const val PRINTER = "printer"
private const val WIDTH = "columns"



private fun InputDevice.externalKeyboard(): Boolean =
    !isVirtual &&
        supportsSource(InputDevice.SOURCE_KEYBOARD) &&
        (if (android.os.Build.VERSION.SDK_INT >= 29) isExternal
        else vendorId != 0 || productId != 0)

/** HID scanners send ordinary key events and need no USB permission. */
class HidScanner(private val context: Context? = null) {
    private var prefs = context?.applicationContext?.usbPrefs()
    fun forget(id:Int) {
        descriptors.remove(id)
        inputs.remove(id)
    }

    private class Scan {
        val buffer = StringBuilder()
        var last = 0L
        var overflow = false
    }

    private val inputs = mutableMapOf<Int, Scan>()

    fun reset() {
        prefs = context?.applicationContext?.usbPrefs()
        inputs.clear()
        descriptors.clear()
    }

    fun handle(e: KeyEvent, allowInternal: Boolean = true, onCode: (Int, String) -> Unit): Boolean {
        val device = e.device
        if (device != null && device.externalKeyboard())
            return route(device.id, device.descriptor, e, onCode)
        if (!allowInternal || context?.terminalConfig()?.mode != "Teclado") return false
        if (e.action == KeyEvent.ACTION_MULTIPLE) {
            val data = barcode(e.characters) ?: return false
            onCode(TERMINAL_ID, data)
            return true
        }
        if (device == null || !integratedKeyboard(device, e)) return false
        return route(device.id, device.descriptor, e, { _, data -> onCode(TERMINAL_ID, data) }, builtIn = true)
    }

    private val descriptors = mutableMapOf<Int, String>()

    internal fun route(
        id: Int,
        descriptor: String,
        e: KeyEvent,
        onCode: (Int, String) -> Unit,
    ): Boolean = route(id, descriptor, e, onCode, false)

    private fun route(
        id: Int, descriptor: String, e: KeyEvent, onCode: (Int, String) -> Unit, builtIn: Boolean,
    ): Boolean {
        if (descriptors.put(id, descriptor) != descriptor) inputs.remove(id)
        val current = prefs
        if (!builtIn && current != null && !ReaderChoice.load(current).accepts(descriptor)) {
            inputs.remove(id)
            return false
        }
        if (e.isCtrlPressed || e.isAltPressed || e.isMetaPressed) {
            inputs.remove(id)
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
            accept(id, e.eventTime, if (enter) null else char) { code -> onCode(id, code) }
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

    data class Row(val text: String, val centered: Boolean, val bold: Boolean)

    fun rows(s: Sale?, columns: Int, style: InvoiceStyle, estimate: Estimate?): List<Row> {
        require(s == null || estimate == null)
        require(columns == 32 || columns == 48)
        val rows = mutableListOf<Row>()
        var centered = true
        var bold = true
        fun line(text: String) {
            var remaining = safe(text).trim()
            while (remaining.length > columns) {
                val split = remaining.lastIndexOf(' ', columns).takeIf { it > 0 } ?: columns
                rows.add(Row(remaining.substring(0, split), centered, bold))
                remaining = remaining.substring(split).trimStart()
            }
            rows.add(Row(remaining, centered, bold))
        }
        val rule = "-".repeat(columns - 1)
        line(style.name)
        bold = false
        if (style.subtitle.isNotBlank()) line(style.subtitle)
        if (style.address.isNotBlank()) line(style.address)
        if (style.phone.isNotBlank()) line("Tel. " + style.phone)
        if (estimate != null) {
            bold = true
            line("COTIZACION")
            bold = false
            line("NO ES COMPROBANTE DE PAGO")
            line(date(estimate.created))
            centered = false
            line("Atendio: " + estimate.actor)
            line(rule)
            line("Cant. x Producto")
            line("Precio unitario / Importe")
            line(rule)
            for ((i, row) in estimate.lines.withIndex()) {
                if (i > 0) repeat(style.spacing) { line("") }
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
            bold = true
            line("TOTAL COTIZADO " + money(estimate.total))
            bold = false
            estimate.dollars?.let {
                line("Equivalente: " + money(it, "USD"))
                line("1 USD = C$ " + rateText(estimate.rate))
            }
            centered = true
            line("Sin reserva de existencias")
        } else if (s == null) {
            line("Prueba de impresion")
            line(date(System.currentTimeMillis()))
            line(rule)
            line(if (columns == 32) "58 mm - 32 columnas" else "80 mm - 48 columnas")
        } else {
            fun amount(value: Long) = money(value, s.currency)
            line(if (s.returned()) "DEVOLUCION #" + s.id else "Comprobante #" + s.id)
            if (s.client.isNotBlank()) line("Cliente: " + s.client)
            line(date(s.date))
            centered = false
            line("Atendio: " + s.actor)
            line(rule)
            val items = unpackParts(s.parts)
            if (items.isNotEmpty() && !s.returned()) {
                items.forEachIndexed { i, row ->
                    if (i > 0) repeat(style.spacing) { line("") }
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
                if (s.currency == "USD") line("Subtotal " + money(items.sumOf { it.net }))
            } else {
                s.cleanDetail().lineSequence().forEachIndexed { i, row ->
                    if (i > 0 && !s.returned()) repeat(style.spacing) { line("") }
                    if (" c/u = " in row && " · " in row) {
                        line(row.substringBeforeLast(" · "))
                        line(row.substringAfterLast(" · "))
                    } else line(row)
                }
            }
            line(rule)
            bold = true
            line(if (s.returned()) "REEMBOLSO " + amount(-s.total) else "TOTAL " + amount(s.total))
            bold = false
            if (s.currency == "USD") {
                if (s.rate > 0) line("1 USD = C$ " + rateText(s.rate))
                line("Equivalente: " + money(s.totalNio))
            }
            line("Pago: " + s.method)
            if(s.breakdown().isNotBlank()) line(s.breakdown())
            if (!s.returned() && s.method == methods.first()) {
                line("Recibido: " + amount(s.received))
                line("Cambio: " + amount(s.received - s.total))
            }
            centered = true
            if (style.thanks.isNotBlank()) line(style.thanks)
        }
        return rows
    }

    fun ticket(
        s: Sale?,
        columns: Int,
        style: InvoiceStyle = InvoiceStyle(),
        estimate: Estimate? = null,
        internal58: Boolean = false,
        labelJob:RollReceipt?=null,
    ): ByteArray {
        require(!internal58 || columns == 32)
        val rows = labelJob?.rows ?: rows(s, columns, style, estimate)
        val out = ByteArrayOutputStream()
        fun command(vararg bytes: Int) = bytes.forEach { out.write(it) }
        command(27, 64, 27, 97, 1, 27, 69, 1)
        out.write(if(labelJob!=null)style.raster(columns,labelJob.logo) else style.raster(columns))
        var center = true
        var emphasis = true
        for (row in rows) {
            if (center != row.centered) command(27, 97, if (row.centered) 1 else 0)
            if (emphasis != row.bold) command(27, 69, if (row.bold) 1 else 0)
            center = row.centered
            emphasis = row.bold
            out.write(safe(row.text).toByteArray(Charsets.US_ASCII))
            out.write(10)
        }
        command(27, 97, 0)
        repeat((labelJob?.feed?:style.feed).coerceIn(0, 5)) { command(10) }
        if (!internal58) command(29, 86, 1)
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
    return Peripherals(printers, attachedReaders())
}

internal fun Context.attachedReaders(): List<Reader> =
        runCatching {
                val inputs =
                    getSystemService(InputManager::class.java)
                        ?: return@runCatching emptyList<Reader>()
                inputs.inputDeviceIds.toList().mapNotNull { id ->
                    inputs
                        .getInputDevice(id)
                        ?.takeIf { it.externalKeyboard() }
                        ?.let { Reader(it.descriptor, "${it.name} · HID $id", id) }
                }
            }
            .getOrDefault(emptyList())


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

internal val printLock = Mutex()

private suspend fun Context.printUsb(
    printer: Printer,
    sale: Sale?,
    columns: Int,
    estimate: Estimate?,
    labelJob:RollReceipt?,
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
                    val data = EscPos.ticket(sale, columns, invoiceStyle(this@printUsb), estimate,labelJob=labelJob)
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
internal fun Screen.PeripheralPanel(s: Sale?, estimate: Estimate? = null,labelJob:RollReceipt?=null) {
    val settings = s == null && estimate == null && labelJob==null
    var profile by remember {mutableStateOf(host.equipment())}
    var printing by remember { mutableStateOf(false) }
    if(settings) EquipmentPanel(profile,!printing) {
        if(it!=profile && !printing) {
            host.activate(it)
            host.resetReaders()
            profile=it
        }
    }
    key(profile) { EquipmentDetail(s,estimate,profile,printing,labelJob){printing=it} }
}

@Composable
private fun Screen.EquipmentDetail(s: Sale?, estimate: Estimate?,profile:Equipment, sending:Boolean, labelJob:RollReceipt?, setSending:(Boolean)->Unit) {
    val settings = s==null && estimate==null && labelJob==null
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

    val printers = hardware.printers
    val selected =
        printers.singleOrNull { it.address == address && it.model == model }
            ?: printers.singleOrNull { it.model == model }
            ?: printers.singleOrNull()?.takeIf { model.isNullOrEmpty() && !it.generic }
    val printScope = rememberCoroutineScope()
    var saved by remember { mutableStateOf(prefs.getString(OUTPUT_KEY, null)) }
    var sunmi by remember { mutableStateOf<Int?>(null) }
    var checking by remember { mutableStateOf(true) }
    var refresh by remember { mutableIntStateOf(0) }
    var expanded by remember { mutableStateOf(settings) }
    var showBt by remember { mutableStateOf(saved?.startsWith(BT_PREFIX) == true) }
    var paired by remember { mutableStateOf(emptyList<PairedPrinter>()) }
    val requestBt = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) {
            showBt = true
            refresh++
        } else status = "Sin permiso para consultar impresoras Bluetooth vinculadas."
    }
    LaunchedEffect(host, refresh, showBt) {
        host.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            checking = true
            try {
                sunmi = context.probeSunmi()
                if (showBt) paired = withContext(Dispatchers.IO) { context.pairedPrinters() }
            } finally {
                checking = false
            }
        }
    }
    val route = preferredPrinter(profile,saved,!model.isNullOrEmpty(), sunmi != null,selected!=null)
    if(settings && profile==Equipment.PHONE) ReaderPanel(host,prefs,hardware.keyboards)
    if(settings && profile==Equipment.H10) terminalPanel()
    val bt = paired.find { it.key == route }
    val label = when (route) {
        SUNMI -> "Interna SUNMI · 58 mm"
        SYSTEM_PRINT -> "Imprimir con Android · 58 mm"
        USB_PRINT -> selected?.title ?: "Impresora USB desconectada"
        else -> bt?.let { it.title + " · 58 mm" } ?: "Bluetooth sin conexión"
    }
    val available = when (route) {
        USB_PRINT -> selected != null
        SUNMI -> sunmi != null
        SYSTEM_PRINT -> true
        else -> bt != null
    }
    fun choose(key: String) {
        saved = key
        prefs.edit().putString(OUTPUT_KEY, key).apply()
        status = ""
    }
    @Composable
    fun deviceChip(key: String, name: String, usb: Printer? = null) {
        FilterChip(
            route == key && (usb == null || usb == selected),
            {
                if (usb != null) {
                    address = usb.address
                    model = usb.model
                    prefs.edit().putString(PRINTER, model).apply()
                }
                choose(key)
            },
            { Text(name) },
            enabled = !sending && !checking,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    panel {
        title(if(labelJob!=null)"Impresora de etiquetas" else if (settings) "Impresora de facturas"
              else if (estimate != null) "Imprimir cotización" else "Imprimir recibo")
        if (checking) note("Buscando impresora interna…")
        else if (settings) {
            note(android.os.Build.MANUFACTURER + " · " + android.os.Build.MODEL)
            if (sunmi == null)
                note("Sin detección directa. Si el POS tiene un servicio de impresión, elige Android. También puedes revisar Bluetooth.")
            else note("Impresora interna detectada")
        }
        if (expanded || !available) {
            if (sunmi != null) deviceChip(SUNMI, "Interna SUNMI · 58 mm")
            deviceChip(SYSTEM_PRINT, "Imprimir con Android · 58 mm")
            if (printers.any { it.generic })
                note("Elige un dispositivo genérico solo si es tu impresora ESC/POS USB.", amber)
            printers.forEach {
                deviceChip(USB_PRINT, it.title + if (it.generic) " · Genérico" else "", it)
            }
            if (showBt && context.btAllowed()) {
                note(if (paired.isEmpty()) "Activa Bluetooth y vincula tu impresora en Android."
                    else "Vinculados · Elige solo tu impresora ESC/POS de 58 mm.")
                paired.forEach { deviceChip(it.key, it.title + " · 58 mm") }
            } else if (context.packageManager.hasSystemFeature("android.hardware.bluetooth")) {
                TextButton({
                    if (context.btAllowed()) showBt = true
                    else requestBt.launch(android.Manifest.permission.BLUETOOTH_CONNECT)
                }, enabled = !sending && !checking) { Text("Ver Bluetooth vinculado") }
            }
            TextButton({ status = ""; refresh++ }, enabled = !sending && !checking) {
                Text("Volver a detectar")
            }
        } else if (!checking) {
            note(label)
            TextButton({ expanded = true }, enabled = !sending) { Text("Cambiar impresora") }
        }
        if (!checking && !available) note("La impresora guardada no está disponible. Elige otra o vuelve a detectar.", amber)
        if (route == SUNMI) sunmi?.let { code ->
            val issue = printerIssue(code)
            if (issue != null) note(issue, amber)
            else if (settings) note("Lista · 32 columnas")
        }
        if (route == SYSTEM_PRINT && expanded)
            note("Android abrirá el selector de impresora. Elige el rollo de 58 mm si aparece.")
        if (route == USB_PRINT && available)
            choices(listOf("58 mm", "80 mm"), if (columns == 32) "58 mm" else "80 mm") {
                columns = if (it == "58 mm") 32 else 48
                prefs.edit().putInt(WIDTH, columns).apply()
            }
        action(
            if (sending) "Enviando…"
            else if(labelJob!=null)"Imprimir etiqueta" else if (estimate != null) "Enviar cotización a impresora"
            else if (s == null) "Imprimir prueba" else "Imprimir #" + s.id,
            enabled = available && !checking && !sending,
        ) {
            if (sending) return@action
            setSending(true)
            val width = columns
            status = if (route == USB_PRINT) "Acepta el permiso USB si Android lo solicita." else ""
            printScope.launch {
                try {
                    status = if (route == USB_PRINT) {
                        context.printUsb(requireNotNull(selected), s, width, estimate,labelJob)
                        "Enviado a la impresora USB. Revisa el papel."
                    } else host.print58(route, s, estimate,labelJob)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    status = e.message ?: "No se pudo imprimir."
                } catch (_: Exception) {
                    status = "Sin confirmación. Revisa la impresora y el papel antes de reintentar."
                } finally {
                    setSending(false)
                    if (route == SUNMI) refresh++
                }
            }
        }
        if (status.isNotBlank()) note(status)
    }
    if (settings) {
        if(profile!=Equipment.H10) terminalPanel()
        if(profile!=Equipment.PHONE) ReaderPanel(host, prefs, hardware.keyboards)
    }
}

internal fun preferredPrinter(profile:Equipment,saved:String?,previousUsb:Boolean,sunmi:Boolean,usb:Boolean):String =
    saved ?: when(profile) {
        Equipment.PHONE -> USB_PRINT
        Equipment.H10 -> if(sunmi) SUNMI else SYSTEM_PRINT
        Equipment.CURRENT -> selectRoute(null,previousUsb,sunmi,usb)
    }

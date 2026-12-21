package ni.brisa

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.sunmi.peripheral.printer.InnerPrinterCallback
import com.sunmi.peripheral.printer.InnerPrinterManager
import com.sunmi.peripheral.printer.InnerResultCallback
import com.sunmi.peripheral.printer.SunmiPrinterService
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.*

internal const val SUNMI = "sunmi58"
internal const val SYSTEM_PRINT = "android58"
internal const val USB_PRINT = "usb"
internal const val BT_PREFIX = "spp:"
internal const val OUTPUT_KEY = "print_route_431"
private const val UNCERTAIN = "Sin confirmación. Revisa el papel antes de volver a imprimir."

internal fun selectRoute(saved: String?, previousUsb: Boolean, sunmi: Boolean, usb: Boolean) =
    when {
        saved != null -> saved
        previousUsb -> USB_PRINT
        sunmi -> SUNMI
        usb -> USB_PRINT
        else -> SYSTEM_PRINT
    }

internal fun printerIssue(state: Int): String? = when (state) {
    1 -> null
    2 -> "La impresora se está iniciando."
    3 -> "No hay comunicación con la impresora."
    4 -> "Sin papel. Coloca un rollo de 58 mm."
    5 -> "Cabezal caliente. Deja enfriar la impresora."
    6 -> "Revisa la tapa de la impresora."
    7 -> "Cortador bloqueado."
    8 -> "El cortador se está recuperando."
    9 -> "Cierra la tapa de la impresora."
    10 -> "Hay un atasco de papel."
    11 -> "La impresora está en modo de etiquetas."
    else -> "Impresora no disponible (estado $state)."
}

private suspend fun <T> Context.withSunmi(job: suspend (SunmiPrinterService) -> T): T =
    withContext(Dispatchers.IO) {
        val manager = InnerPrinterManager.getInstance()
        val service = CompletableDeferred<SunmiPrinterService>()
        val connection = object : InnerPrinterCallback() {
            override fun onConnected(printer: SunmiPrinterService) {
                service.complete(printer)
            }
            override fun onDisconnected() {
                service.completeExceptionally(IOException("Se desconectó la impresora interna."))
            }
        }
        try {
            if (!manager.bindService(this@withSunmi, connection))
                throw IOException("No se pudo conectar con el servicio de impresión SUNMI.")
            val printer = withTimeoutOrNull(4500) { service.await() }
                ?: throw IOException("El servicio SUNMI no respondió.")
            job(printer)
        } finally {
            runCatching { manager.unBindService(this@withSunmi, connection) }
        }
    }

internal suspend fun Context.probeSunmi(): Int? = withContext(Dispatchers.IO) {
    val intent = Intent("woyou.aidlservice.jiuiv5.IWoyouService").setPackage("woyou.aidlservice.jiuiv5")
    if (packageManager.resolveService(intent, 0) == null) return@withContext null
    try {
        withSunmi { it.updatePrinterState().takeUnless { code -> code == 505 || code == 0 } }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        3
    }
}

// The SDK callback is a Binder object. Keep it at the hardware boundary so tests can
// simulate responses and failures without a printer service or Android Binder runtime.
internal suspend fun submit58(
    state: Int,
    bytes: ByteArray,
    dispatch: (ByteArray, (Boolean) -> Unit) -> Unit,
) {
    printerIssue(state)?.let { throw IOException(it) }
    if (bytes.size > 256 * 1024) throw IOException("Factura muy larga. Usa Imprimir con Android.")
    val done = CompletableDeferred<Boolean>()
    dispatch(bytes) { done.complete(it) }
    if (withTimeoutOrNull(10000) { done.await() } != true) throw IOException(UNCERTAIN)
}

private suspend fun sendSunmi(printer: SunmiPrinterService, bytes: ByteArray) {
    submit58(printer.updatePrinterState(), bytes) { data, complete ->
        printer.sendRAWData(data, object : InnerResultCallback() {
            override fun onRunResult(ok: Boolean) = complete(ok)
            override fun onRaiseException(code: Int, message: String?) = complete(false)
            override fun onPrintResult(code: Int, message: String?) = complete(code == 0)
            override fun onReturnString(value: String?) {}
        })
    }
}

internal fun Context.btAllowed() = Build.VERSION.SDK_INT < 31 ||
    checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

internal data class PairedPrinter(val key: String, val title: String)

@SuppressLint("MissingPermission")
private fun Context.adapter(): BluetoothAdapter? =
    if (btAllowed()) getSystemService(BluetoothManager::class.java)?.adapter else null

// Only list already bonded devices. Never auto-send a receipt to a device based on its name.
@SuppressLint("MissingPermission")
internal fun Context.pairedPrinters(): List<PairedPrinter> = runCatching {
    adapter()?.bondedDevices.orEmpty().map {
        PairedPrinter(BT_PREFIX + it.address, (it.name ?: "Bluetooth") + " · " + it.address.takeLast(5))
    }.sortedBy { it.title }
}.getOrDefault(emptyList())

@SuppressLint("MissingPermission")
private suspend fun Context.sendBluetooth(route: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
    val device = adapter()?.bondedDevices?.firstOrNull { BT_PREFIX + it.address == route }
        ?: throw IOException("Activa Bluetooth y verifica la vinculación de la impresora.")
    val spp = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
    device.createRfcommSocketToServiceRecord(spp).use { socket ->
        val timer = launch(Dispatchers.IO) {
            delay(15000)
            runCatching { socket.close() }
        }
        try {
            socket.connect()
            socket.outputStream.write(bytes)
            socket.outputStream.flush()
        } catch (_: IOException) {
            throw IOException("Falló la conexión Bluetooth. $UNCERTAIN")
        } finally {
            timer.cancel()
        }
    }
}

internal suspend fun Main.print58(route: String, sale: Sale?, estimate: Estimate?,labelJob:RollReceipt?=null): String {
    if (!printLock.tryLock()) throw IOException("Ya hay una impresión en curso.")
    try {
        val style = invoiceStyle(this)
        if (route == SYSTEM_PRINT) {
            val receipt = withContext(Dispatchers.Default) {
                labelJob ?: RollReceipt(EscPos.rows(sale, 32, style, estimate), style.logo(32), style.feed)
            }
            openPrintDialog(receipt)
            return "Elige la impresora de 58 mm en Android y confirma la impresión."
        }
        val bytes = withContext(Dispatchers.Default) {
            EscPos.ticket(sale, 32, style, estimate, internal58 = true,labelJob=labelJob)
        }
        when {
            route == SUNMI -> applicationContext.withSunmi { sendSunmi(it, bytes) }
            route.startsWith(BT_PREFIX) -> applicationContext.sendBluetooth(route, bytes)
            else -> throw IOException("Elige una impresora.")
        }
        return "Enviado a la impresora de 58 mm. Revisa el papel."
    } finally {
        printLock.unlock()
    }
}

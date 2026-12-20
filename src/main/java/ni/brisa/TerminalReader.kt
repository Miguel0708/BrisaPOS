package ni.brisa

import android.content.*
import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation

internal const val TERMINAL_ID = -432
internal const val SCAN_ACTION = "ni.brisa.SCAN"

internal fun isH10(model: String = Build.MODEL, product: String = Build.PRODUCT): Boolean =
    Regex("(?i)(?:^|[^a-z0-9])h[ _-]?10(?![0-9])").containsMatchIn("$model $product")

internal fun barcode(text: String?): String? = text?.trim()?.takeIf {
    it.length in 1..120 && it.none { c -> c.isISOControl() }
}

internal data class TerminalConfig(
    val mode: String,
    val action: String = SCAN_ACTION,
    val extra: String = "barcode",
) {
    fun decode(intent: Intent): String? {
        if (mode != "Mensaje" || intent.action != action) return null
        return runCatching {
            val text = intent.getStringExtra(extra)
                ?: intent.getByteArrayExtra(extra)?.let { bytes ->
                    if (bytes.size > 512) null else bytes.decodeToString(throwOnInvalidSequence = true)
                }
            barcode(text)
        }.getOrNull()
    }

    fun valid() = mode != "Mensaje" ||
        (action.matches(Regex("[A-Za-z0-9_.-]{3,120}")) && !action.startsWith("android.") && extra.isNotBlank())

    fun save(context: Context) {
        require(valid())
        context.readerPrefs().edit()
            .putString("mode", mode).putString("action", action).putString("extra", extra).apply()
    }
}

internal fun Context.terminalConfig(): TerminalConfig {
    val p = readerPrefs()
    val default = when (equipment()) {
        Equipment.PHONE -> "Apagado"
        Equipment.H10 -> "Teclado"
        Equipment.CURRENT -> if (isH10() || builtInScanner() != null) "Teclado" else "Apagado"
    }
    return TerminalConfig(p.getString("mode", default)!!,
        p.getString("action", SCAN_ACTION)!!, p.getString("extra", "barcode")!!)
}

// The scan service is optional. Listen only during a foreground test or on a scan screen.
@Composable
internal fun Main.terminalListener(config: TerminalConfig, enabled: Boolean, receive: (String) -> Unit) {
    val handler by rememberUpdatedState(receive)
    LaunchedEffect(config, enabled) {
        if (!enabled || config.mode != "Mensaje" || !config.valid()) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent != null && hasWindowFocus()) config.decode(intent)?.let(handler)
                }
            }
            try {
                ContextCompat.registerReceiver(this@terminalListener, receiver,
                    IntentFilter(config.action), ContextCompat.RECEIVER_EXPORTED)
            } catch (_: Exception) {
                return@repeatOnLifecycle
            }
            try { awaitCancellation() } finally { unregisterReceiver(receiver) }
        }
    }
}

internal fun namedScanner(name: String) =
    Regex("scanner|barcode|scan[-_ ]?engine|bar[-_ ]?code", RegexOption.IGNORE_CASE).containsMatchIn(name)

internal fun Context.builtInScanner(): String? {
    val inputs = getSystemService(android.hardware.input.InputManager::class.java) ?: return null
    return inputs.inputDeviceIds.asSequence().mapNotNull { inputs.getInputDevice(it) }
        .firstOrNull { !it.isVirtual && namedScanner(it.name) &&
            (Build.VERSION.SDK_INT < 29 || !it.isExternal) }?.name
}

internal fun integratedKeyboard(device: InputDevice, event: KeyEvent): Boolean =
    !device.isVirtual && event.flags and KeyEvent.FLAG_SOFT_KEYBOARD == 0 &&
        (device.supportsSource(InputDevice.SOURCE_KEYBOARD) || namedScanner(device.name))

@Composable
internal fun Screen.terminalPanel() {
    var config by remember { mutableStateOf(host.terminalConfig()) }
    var draft by remember { mutableStateOf(config) }
    var testing by remember { mutableStateOf(false) }
    var last by remember { mutableStateOf("") }
    var count by remember { mutableIntStateOf(0) }
    var raw by remember { mutableStateOf("") }
    fun record(value: String) {
        val result = barcode(value) ?: return
        last = result
        count++
        raw = ""
    }
    DisposableEffect(testing, config) {
        if (testing) host.terminalProbe = { record(it) }
        onDispose { host.terminalProbe = null }
    }
    host.terminalListener(config, testing) { record(it) }
    panel {
        title("Lector integrado · H10")
        val detected = remember { host.builtInScanner() }
        if (detected != null) note("Dispositivo detectado · $detected")
        note(if (isH10()) "Modelo H10 reconocido · Comprueba la lectura con el botón lateral."
            else "Activa esta opción si tu POS tiene lector integrado. Los lectores USB se configuran aparte.")
        choices(listOf("Teclado", "Mensaje", "Apagado"), draft.mode) {
            draft = draft.copy(mode = it)
            testing = false
        }
        if (draft.mode == "Mensaje") {
            note("Usa la acción y el campo de datos de la utilidad del lector. Activa solo un modo de salida en el H10. Otras apps del equipo pueden enviar mensajes.")
            field("Acción de Android", draft.action) { draft = draft.copy(action = it.trim()) }
            field("Campo del código", draft.extra) { draft = draft.copy(extra = it.trim()) }
        }
        if (draft.mode == "Teclado")
            note("En el H10 activa la salida por teclado con Enter o Tab. Si el lector pega texto, toca el campo de búsqueda antes de escanear.")
        if (draft != config) {
            action("Guardar lector integrado", draft.valid()) {
                draft.save(host)
                config = draft
                host.resetReaders()
                testing = false
                last = ""
                msg("Modo de lectura guardado")
            }
        } else if (config.mode != "Apagado") {
            OutlinedButton({
                testing = !testing
                count = 0
                last = ""
                raw = ""
            }, Modifier.fillMaxWidth()) {
                Text(if (testing) "Terminar prueba del POS" else "Probar lector integrado")
            }
            if (testing) {
                if (config.mode == "Teclado") {
                    OutlinedTextField(raw, { v ->
                        if (v.endsWith('\n') || v.endsWith('\r') || v.endsWith('\t')) record(v)
                        else if (v.length <= 120) raw = v
                    }, Modifier.fillMaxWidth(), label = { Text("Prueba de entrada de texto") },
                        singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { record(raw) }))
                    if (raw.isNotBlank()) TextButton({ record(raw) }) { Text("Comprobar texto") }
                }
                if (last.isEmpty()) note("Esperando lectura. La prueba no modifica el carrito.")
                else {
                    title(last)
                    note("Lecturas recibidas · $count")
                }
            }
        }
    }
}

package ni.brisa

import android.content.Context
import android.content.SharedPreferences
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// Empty suffix keeps all installations on their original settings until the operator opts in.
internal enum class Equipment(val label: String, val suffix: String) {
    CURRENT("Personalizado", ""),
    PHONE("Teléfono + hub", "_phone44"),
    H10("POS H10", "_h1044"),
}

internal fun Context.equipment() =
    getSharedPreferences("local_equipment44", 0).getString("current", null).let { value ->
        Equipment.values().firstOrNull { it.name == value } ?: Equipment.CURRENT
    }

internal fun Context.usbPrefs() = getSharedPreferences("usb_devices" + equipment().suffix, 0)

internal fun Context.readerPrefs() = getSharedPreferences("terminal432" + equipment().suffix, 0)

internal fun Context.activate(profile: Equipment) {
    val p = getSharedPreferences("usb_devices" + profile.suffix, 0)
    if (profile != Equipment.CURRENT && !p.contains("initialized")) {
        val phone = profile == Equipment.PHONE
        p.edit()
            .putBoolean("initialized", true)
            .putString("readerMode43", if (phone) ReaderMode.AUTO.name else ReaderMode.OFF.name)
            .putInt("guardMs", if (phone) 600 else 0)
            .putBoolean("scanAdd", false)
            .apply()
    }
    getSharedPreferences("local_equipment44", 0).edit().putString("current", profile.name).apply()
}

@Composable
internal fun EquipmentPanel(profile: Equipment, enabled: Boolean, switch: (Equipment) -> Unit) {
    panel {
        note("SOLO EN ESTE EQUIPO")
        title("Perfil de caja")
        note("Activo · " + profile.label, ink)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (item in listOf(Equipment.PHONE, Equipment.H10)) {
                FilterChip(
                    profile == item,
                    { switch(item) },
                    { Text(item.label) },
                    enabled = enabled,
                )
            }
        }
        note(
            when (profile) {
                Equipment.PHONE ->
                    "Conecta la pistola y la bolita por USB. Prueba ambos lectores y elige tu impresora externa."
                Equipment.H10 ->
                    "Prueba el botón del lector y la impresión de 58 mm. Si Android reconoce el lector como USB, activa el modo Automático."
                else ->
                    if (isH10())
                        "Modelo H10 detectado. Elige POS H10 para probar sus funciones internas."
                    else
                        "Conservas tus ajustes anteriores. Elige el perfil que corresponde a este equipo."
            }
        )
        note(
            "Cada perfil recuerda sus lectores e impresora. Cambiarlo no altera las ventas ni la nube."
        )
        if (profile != Equipment.CURRENT)
            TextButton({ switch(Equipment.CURRENT) }, enabled = enabled) {
                Text("Volver a ajustes personalizados")
            }
    }
}

internal fun SharedPreferences.alias(r: Reader) =
    getString("alias:" + r.descriptor, "").orEmpty().ifBlank { r.label }

internal fun SharedPreferences.addFrom(descriptor: String?): Boolean =
    when (descriptor?.let { getString("act:" + it, null) }) {
        "Consultar" -> false
        "Agregar" -> true
        else -> getBoolean("scanAdd", false)
    }

@Composable
internal fun ReaderOptions(prefs: SharedPreferences, group: List<Reader>, changed: () -> Unit) {
    val descriptor = group.first().descriptor
    val nameKey = "alias:" + descriptor
    val actionKey = "act:" + descriptor
    var name by
        remember(prefs, descriptor) { mutableStateOf(prefs.getString(nameKey, "").orEmpty()) }
    var mode by
        remember(prefs, descriptor) { mutableStateOf(prefs.getString(actionKey, "General")!!) }
    var open by remember(prefs, descriptor) { mutableStateOf(false) }
    TextButton({ open = !open }) {
        Text(
            (if (open) "Listo" else "Configurar") +
                " · " +
                name.ifBlank { group.first().label } +
                " · " +
                mode
        )
    }
    if (open) {
        if (group.size > 1)
            note(
                "Estos lectores comparten identificador. El nombre y la función se aplican al grupo. Cada lectura conserva su número HID."
            )
        fun rename(value: String) {
            name = value
            prefs.edit().putString(nameKey, value.trim()).apply()
            changed()
        }
        field("Nombre del lector", name) { if (it.length <= 28) rename(it) }
        choices(listOf("Pistola", "Bolita"), name) { rename(it) }
        note("Función en Caja")
        choices(listOf("General", "Consultar", "Agregar"), mode) {
            mode = it
            prefs.edit().putString(actionKey, it).apply()
            changed()
        }
        note(
            "General usa la opción de arriba. Consultar muestra el precio. Agregar suma una unidad. En Inventario siempre se busca."
        )
    }
}

@Composable
internal fun GuardOptions(prefs: SharedPreferences) {
    var ms by remember(prefs) { mutableIntStateOf(prefs.getInt("guardMs", 0)) }
    note("Doble lectura entre lectores")
    val values = listOf(0, 300, 600, 1000)
    val labels = listOf("Sin filtro", "0,3 s", "0,6 s", "1 s")
    choices(labels, labels[values.indexOf(ms).coerceAtLeast(0)]) {
        ms = values[labels.indexOf(it)]
        prefs.edit().putInt("guardMs", ms).apply()
    }
    note(
        "Si dos lectores agregan el mismo código en ese intervalo, solo se suma una unidad. Puedes confirmar la segunda. Repetir con el mismo lector sí suma."
    )
}

// Compare only successful cart additions. Never filter a lookup, a test or a second unit
// scanned deliberately with the same device. Device IDs can change on reconnect.
internal class ReadGuard {
    private data class Last(val device: Int, val at: Long, val quantity: Int)

    private val recent = mutableMapOf<Pair<Long, String>, Last>()

    fun clear() = recent.clear()

    fun repeated(id: Long, code: String, device: Int, time: Long, qty: Int, ms: Int): Boolean {
        if (ms <= 0) return false
        recent.entries.removeAll { time - it.value.at !in 0L..1000L }
        val key = id to code
        val previous = recent[key]
        if (
            previous != null &&
                previous.device != device &&
                previous.quantity == qty &&
                time - previous.at < ms
        )
            return true
        recent[key] = Last(device, time, qty + 1)
        return false
    }
}

internal data class HeldRead(val id: Long, val quantity: Int, val name: String)

private val okGreen = Color(0xff087752)

@Composable
internal fun Screen.ReaderStatus() {
    val prefs = remember { host.usbPrefs() }
    val choice = remember { ReaderChoice.load(prefs) }
    val profile = remember { host.equipment() }
    val terminal = remember { host.terminalConfig().mode }
    var live by remember { mutableStateOf(host.attachedReaders()) }
    DisposableEffect(host) {
        val manager = host.getSystemService(InputManager::class.java)
        val listener =
            object : InputManager.InputDeviceListener {
                fun refresh(id: Int) {
                    host.forgetReader(id)
                    live = host.attachedReaders()
                }

                override fun onInputDeviceRemoved(deviceId: Int) = refresh(deviceId)

                override fun onInputDeviceAdded(deviceId: Int) = refresh(deviceId)

                override fun onInputDeviceChanged(deviceId: Int) = refresh(deviceId)
            }
        manager?.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
        live = host.attachedReaders()
        onDispose { manager?.unregisterInputDeviceListener(listener) }
    }
    val active = live.filter { choice.accepts(it.descriptor) }
    val missing =
        if (choice.mode == ReaderMode.SELECTED)
            choice.selected - active.map { it.descriptor }.toSet()
        else emptySet()
    if (profile != Equipment.CURRENT || active.isNotEmpty() || missing.isNotEmpty()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                if (choice.mode != ReaderMode.OFF) {
                    val names = active.joinToString(" · ") { prefs.alias(it) }
                    val status =
                        when {
                            active.isEmpty() -> "Sin lectores USB activos"
                            else -> "USB · " + active.size + " · " + names
                        }
                    Text(
                        status,
                        color = if (active.isEmpty()) MaterialTheme.colorScheme.error else okGreen,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 2,
                    )
                    if (missing.isNotEmpty())
                        note(
                            "Sin conexión · " +
                                missing.joinToString {
                                    prefs.getString("alias:" + it, "").orEmpty().ifBlank {
                                        "Lector USB"
                                    }
                                },
                            MaterialTheme.colorScheme.error,
                        )
                } else if (profile == Equipment.PHONE) note("Lectores USB apagados", amber)
                if (profile == Equipment.H10 || terminal != "Apagado") note("Integrado · $terminal")
            }
            TextButton({ detail = "Impresoras y USB" }, enabled = !busy) { Text("Lectores") }
        }
    }
    val held = heldRead
    if (held != null && cart[held.id] == held.quantity) {
        Surface(color = Color(0xffffefcf), modifier = Modifier.fillMaxWidth()) {
            Row(
                Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Doble lectura · " + held.name + "\nSe omitió una unidad",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton({ confirmSecond(held) }, enabled = !busy) { Text("Sumar 1") }
                TextButton({ heldRead = null }) { Text("Cerrar") }
            }
        }
    }
}

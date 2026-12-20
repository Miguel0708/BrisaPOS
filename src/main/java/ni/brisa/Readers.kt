package ni.brisa

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal data class Reader(val descriptor: String, val label: String, val id: Int)

internal enum class ReaderMode(val label: String) {
    AUTO("Automático"),
    SELECTED("Elegir"),
    OFF("Apagado"),
}

// Stable descriptors are for preferences. Runtime IDs are for routing keystrokes.
// A 4.2 installation may still have a single descriptor in "scanner".
internal data class ReaderChoice(val mode: ReaderMode, val selected: Set<String> = emptySet()) {
    fun accepts(descriptor: String) =
        when (mode) {
            ReaderMode.AUTO -> true
            ReaderMode.OFF -> false
            ReaderMode.SELECTED -> descriptor in selected
        }

    fun toggle(descriptor: String) =
        copy(
            mode = ReaderMode.SELECTED,
            selected = if (descriptor in selected) selected - descriptor else selected + descriptor,
        )

    fun save(prefs: SharedPreferences) {
        prefs
            .edit()
            .putString("readerMode43", mode.name)
            .putStringSet("readers43", selected.toSet())
            .apply()
    }

    companion object {
        fun load(prefs: SharedPreferences): ReaderChoice {
            val mode = prefs.getString("readerMode43", null)
            if (mode != null)
                return ReaderChoice(
                    ReaderMode.valueOf(mode),
                    prefs.getStringSet("readers43", null).orEmpty().toSet(),
                )
            return when (val v = prefs.getString("scanner", "auto")) {
                null,
                "auto" -> ReaderChoice(ReaderMode.AUTO)
                "off" -> ReaderChoice(ReaderMode.OFF)
                else -> ReaderChoice(ReaderMode.SELECTED, setOf(v))
            }
        }
    }
}

private data class Probe(val code: String, val count: Int)

@Composable
internal fun ReaderPanel(host: Main, prefs: SharedPreferences, readers: List<Reader>) {
    var choice by remember(prefs) { mutableStateOf(ReaderChoice.load(prefs)) }
    var autoAdd by remember(prefs) { mutableStateOf(prefs.getBoolean("scanAdd", false)) }
    val connected = readers.map { it.descriptor }.toSet()
    val active = readers.filter { choice.accepts(it.descriptor) }
    var testing by remember { mutableStateOf(false) }
    val results = remember { mutableStateMapOf<Int, Probe>() }
    var revision by remember { mutableIntStateOf(0) }
    fun update(next: ReaderChoice) {
        choice = next
        next.save(prefs)
        results.clear()
        host.resetReaders()
    }
    DisposableEffect(testing, readers, choice) {
        if (testing) {
            val live = active.map { it.id }.toSet()
            results.keys.toList().filterNot { it in live }.forEach { results.remove(it) }
            host.readerProbe = { id, code ->
                if (id in live) results[id] = Probe(code, (results[id]?.count ?: 0) + 1)
            }
        }
        onDispose { host.readerProbe = null }
    }

    panel {
        title("Lector de códigos")
        note(
            "Conecta los lectores USB en modo teclado HID. Configura Enter o Tab al final de cada código."
        )
        choices(ReaderMode.values().map { it.label }, choice.mode.label) { label ->
            update(choice.copy(mode = ReaderMode.values().first { it.label == label }))
        }
        Text("${active.size} de ${readers.size} dispositivos activos", fontWeight = FontWeight.Bold)
        when (choice.mode) {
            ReaderMode.AUTO ->
                note("Usa todos los teclados externos. Pulsa Elegir para marcar solo tus lectores.")
            ReaderMode.OFF -> note("Lectores USB apagados. Se conserva tu selección.")
            ReaderMode.SELECTED -> note("Marca uno o varios lectores. Se guardan en este teléfono.")
        }
        if (readers.isEmpty())
            note(
                "Android no detecta teclados HID externos. Revisa el hub, su alimentación y la conexión OTG.",
                amber,
            )
        if (choice.mode == ReaderMode.SELECTED) {
            for ((descriptor, group) in readers.groupBy { it.descriptor }) {
                val checked = choice.accepts(descriptor)
                Row(
                    Modifier.fillMaxWidth()
                        .toggleable(checked, role = Role.Checkbox) {
                            update(choice.toggle(descriptor))
                        }
                        .heightIn(min = 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked, null)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        group.forEach { Text(it.label, fontWeight = FontWeight.SemiBold) }
                        if (group.size > 1)
                            note(
                                "Android identifica este grupo con el mismo descriptor. Se activan juntos."
                            )
                    }
                }
                HorizontalDivider()
            }
            val missing = choice.selected - connected
            if (missing.isNotEmpty()) {
                note(
                    "Selecciones desconectadas · ${missing.size}. Al reconectar se activarán si Android conserva el identificador.",
                    amber,
                )
                TextButton({ update(choice.copy(selected = choice.selected - missing)) }) {
                    Text("Olvidar desconectados")
                }
            }
            if (active.isEmpty() && readers.isNotEmpty())
                note("Marca al menos un lector para escanear.", amber)
        } else readers.forEach { Text(it.label) }
        if (choice.mode != ReaderMode.OFF || host.terminalConfig().mode != "Apagado") {
            choices(
                listOf("Buscar", "Agregar en Caja"),
                if (autoAdd) "Agregar en Caja" else "Buscar",
            ) {
                autoAdd = it == "Agregar en Caja"
                prefs.edit().putBoolean("scanAdd", autoAdd).apply()
            }
            note(
                if (autoAdd) "Los lectores en General agregan una unidad por lectura válida."
                else "Busca por código y muestra las últimas lecturas en Caja o Inventario."
            )
        }
        if (choice.mode != ReaderMode.OFF) {
            for ((descriptor, group) in active.groupBy { it.descriptor }) key(descriptor) {
                ReaderOptions(prefs, group) { revision++ }
            }
            GuardOptions(prefs)
        }
        FilledTonalButton(
            {
                results.clear()
                testing = !testing
            },
            Modifier.fillMaxWidth(),
            enabled = testing || active.isNotEmpty(),
        ) {
            Text(if (testing) "Finalizar prueba" else "Probar lectores")
        }
    }
    if (testing)
        panel(true) {
            note("PRUEBA DE LECTURA", mint)
            title("${active.count {it.id in results}} de ${active.size} con lectura")
            note(
                "Escanea con cada lector. Esta prueba no modifica el carrito ni el inventario.",
                mint,
            )
            for (r in active) {
                HorizontalDivider()
                key(revision) { Text(prefs.alias(r) + " · ID " + r.id) }
                val last = results[r.id]
                if (last == null) note("Esperando código…", mint)
                else {
                    Text(last.code, fontWeight = FontWeight.Bold)
                    note("Lecturas · ${last.count}", mint)
                }
            }
            if (active.size < 2)
                note(
                    "Para probar dos lectores, Android debe detectar dos dispositivos HID activos.",
                    mint,
                )
        }
}

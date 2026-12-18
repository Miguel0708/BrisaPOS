package ni.brisa

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier

internal enum class CloudAction(val label: String, val hint: String, val result: String) {
    PAUSE("Pausar sincronización",
        "Detiene los envíos, las descargas y la actualización de usuarios, incluso al reiniciar. Seguirán vigentes los últimos permisos guardados.",
        "Sincronización pausada en esta caja"),
    RESUME("Reanudar sincronización",
        "Restablece la conexión y el modo anterior. En automático se combinarán los cambios pendientes.",
        "Conexión reanudada"),
    DISCONNECT("Desconectar nube",
        "Quita la conexión de esta caja y deja las cuentas como locales. Conserva ventas e inventario. La hoja y las demás cajas siguen igual. Podrás volver a vincularla con la URL y la clave.",
        "Caja desconectada. Se conservaron los datos locales."),
    LOCAL("Trabajar sin nube",
        "Convierte las cuentas en locales con sus permisos y contraseñas actuales. Quita la conexión y bloquea nuevas vinculaciones hasta que un administrador las habilite.",
        "Caja en modo solo local"),
    UNLOCK("Habilitar vinculación",
        "Permite configurar una nube de nuevo. No envía datos ni conecta esta caja por sí sola.",
        "Ya puedes vincular una hoja"),
    CHANGE("Cambiar de nube",
        "Usa otra implementación del mismo negocio o una hoja nueva preparada con Brisa. Las cuentas quedarán locales hasta que actives Usuarios compartidos en el destino. La hoja anterior se conserva.",
        "Destino guardado. Revisa la sincronización y los usuarios.")
}

internal fun verifyAdmin(store: Store, session: Account, password: String) {
    require(session.admin && session.active && password.isNotBlank()) {
        "Se requiere la contraseña de un administrador activo."
    }
    val actor = store.login(session.name, password)
    require(actor.admin && session.validFor(actor)) { "Tu acceso cambió. Inicia sesión de nuevo." }
}

// Do not upload to an existing destination while checking its identity.
internal fun prepareDestination(db: Local, transport: CloudTransport, actor: String, mode: SyncMode) {
    val dao = db.store()
    dao.permit(actor)
    val sync = InventorySync(db, transport)
    if (mode == SyncMode.CREATE) {
        sync.run(actor, mode)
        return
    }
    require(mode == SyncMode.JOIN)
    val remote = SharedBook.parse(requireNotNull(transport.read()) {
        "La hoja no tiene base de Brisa. Para iniciar una hoja vacía selecciona Nueva."
    }.bytes)
    db.runInTransaction {
        dao.permit(actor)
        sync.bootstrap(actor, remote)
    }
    if (transport is BusinessCloud)
        transport.received(remote.events.filterKeys { !it.startsWith(dao.replica()!!.device + "/") })
}

@Composable
internal fun Screen.cloudControls() {
    var selected by remember { mutableStateOf<CloudAction?>(null) }
    val linked = cloud.configured || cloud.connected || team.linked
    val enabled = !cloud.working && !busy
    val op = selected
    panel {
        title("Conexión de esta caja")
        if (op == null) {
            if (cloud.offline) note("Solo local · Usuarios e inventario en este equipo.")
            else if (cloud.paused) note("Pausada · También se detuvieron los cambios de usuarios.")
            else if (linked) note("Estos cambios solo afectan a este dispositivo.")
            else note("Sin conexión configurada. Puedes seguir vendiendo en esta caja.")
            val options = when {
                cloud.offline -> listOf(CloudAction.UNLOCK)
                linked -> listOf(
                    if (cloud.paused) CloudAction.RESUME else CloudAction.PAUSE,
                    CloudAction.DISCONNECT, CloudAction.CHANGE, CloudAction.LOCAL,
                )
                else -> listOf(CloudAction.LOCAL)
            }
            options.forEach { item ->
                OutlinedButton({ selected = item }, Modifier.fillMaxWidth(), enabled = enabled) {
                    Text(item.label)
                }
            }
        } else {
            var pw by remember { mutableStateOf("") }
            var url by remember { mutableStateOf("") }
            var key by remember { mutableStateOf("") }
            var newSheet by remember { mutableStateOf(false) }
            var sent by remember { mutableStateOf(false) }
            title(op.label)
            note(op.hint)
            if (linked && op in listOf(CloudAction.DISCONNECT, CloudAction.CHANGE, CloudAction.LOCAL))
                note("Los cambios pendientes no llegarán a la hoja anterior. Sincroniza primero si quieres compartirlos.", amber)
            if (op == CloudAction.CHANGE) {
                choices(listOf("Existente", "Nueva"), if (newSheet) "Nueva" else "Existente") {
                    newSheet = it == "Nueva"
                }
                note(if (newSheet) "Se copiarán catálogo, existencias e historial de esta caja a una hoja vacía. No se copian los usuarios ni el historial de otras cajas."
                    else "Se combinará el inventario del mismo negocio. No se admite una hoja de otro negocio.")
                OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Nueva URL de Apps Script · /exec") })
                field("Nueva clave de conexión", key, secret = true) { key = it }
            }
            field("Contraseña de administrador", pw, secret = true) { pw = it }
            if (sent && cloud.controlError.isNotBlank()) note(cloud.controlError, amber)
            action(if (!enabled) "Espera un momento…" else "Confirmar · " + op.label,
                enabled && pw.isNotBlank() && (op != CloudAction.CHANGE || url.isNotBlank() && key.isNotBlank())) {
                val target = if (op == CloudAction.CHANGE)
                    CloudConfig(url.trim(), "drive", key.trim(), "drive-bridge") else null
                sent = true
                cloud.control(op, pw, target, if (newSheet) SyncMode.CREATE else SyncMode.JOIN) {
                    selected = null
                }
                pw = ""
            }
            TextButton({ selected = null }, enabled = enabled) { Text("Cancelar") }
        }
    }
}

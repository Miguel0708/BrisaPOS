package ni.brisa

import android.content.Context
import android.os.Build
import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.util.UUID
import org.json.JSONObject

internal fun Context.station5() = getSharedPreferences("station5", 0)

@Synchronized
internal fun Context.tag5(): String {
    val p = station5()
    return p.getString("tag", null)
        ?: UUID.randomUUID().toString().also { check(p.edit().putString("tag", it).commit()) }
}

internal fun Context.stationName() = station5().getString("name", null) ?: Build.MODEL.take(40)

@Composable
internal fun Screen.devices5() {
    if (!admin) return
    var name by remember { mutableStateOf(host.stationName()) }
    var pass by remember { mutableStateOf("") }
    var response by remember { mutableStateOf<JSONObject?>(null) }
    var confirm by remember { mutableStateOf("") }
    fun send(target: String = "", block: Boolean = false) {
        val auth = pass
        val owner = user ?: return
        val alias = name.trim()
        pass = ""
        confirm = ""
        task {
            verifyAdmin(d, owner, auth)
            val c = CloudVault(host)
            require(!c.paused && !c.offline && team.linked) {
                "Activa Usuarios compartidos y la sincronización."
            }
            val service = Drive(requireNotNull(c.load()), host)
            host.station5().edit().putString("name", alias).apply()
            val answer =
                service.call(
                    JSONObject()
                        .put("op", "devices5")
                        .put("proof", owner.proof(auth))
                        .put("target", target)
                        .put("block", block)
                )
            require(answer.has("devices")) { "Instala Apps Script 5.0." }
            response = answer
            if (target.isNotBlank())
                d.audit(
                    owner.name,
                    (if (block) "Bloqueó" else "Autorizó") + " equipo " + target.take(8),
                )
        }
    }
    panel {
        title("Acceso a Google Drive")
        note(
            "Se requiere Apps Script 5.0 y una cuenta administradora compartida con permiso para gestionar usuarios."
        )
        field("Nombre de esta caja", name) { if (it.length <= 40) name = it }
        field("Contraseña de administrador", pass, secret = true) { pass = it }
        val ok = pass.isNotBlank() && !busy && name.isNotBlank() && !cloud.working
        action("Guardar nombre y consultar", ok) { send() }
        note(
            "Bloquear impide nuevas sincronizaciones al contactar el servidor. Conserva los datos locales. Después del primer bloqueo, cada instalación nueva requiere autorización."
        )
        val data = response
        if (data != null) {
            val backup = data.optLong("backup")
            note(
                if (backup > 0) "Última copia en Drive · " + date(backup)
                else "Sin copia confirmada. Ejecuta activarCopiasDiarias en Apps Script."
            )
            val list = data.getJSONArray("devices")
            for (i in 0 until list.length()) {
                val row = list.getJSONObject(i)
                val id = row.getString("id")
                val state = row.getString("status")
                val mine = id == data.getString("self")
                val block = state == "Activo"
                HorizontalDivider()
                Text(row.getString("name") + if (mine) " · Esta caja" else "")
                note("$state · " + id.take(8) + " · " + date(row.getLong("at")))
                if (!mine) {
                    if (confirm != id)
                        TextButton({ confirm = id }) {
                            Text(if (block) "Desconectar de la nube" else "Autorizar equipo")
                        }
                    else {
                        note("Confirma tu contraseña arriba para modificar el equipo " + id.take(8))
                        action(if (block) "Confirmar bloqueo" else "Confirmar autorización", ok) {
                            send(id, block)
                        }
                        TextButton({ confirm = "" }) { Text("Cancelar") }
                    }
                }
            }
        }
    }
}

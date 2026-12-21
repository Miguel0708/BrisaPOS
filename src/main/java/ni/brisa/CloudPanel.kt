package ni.brisa

import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** Automatic exchange runs only while a session is open and the app is visible. */
class CloudSession(private val ui: Screen) {
    private val vault by lazy { CloudVault(ui.host.applicationContext) }
    var paused by mutableStateOf(vault.paused)
        private set
    var offline by mutableStateOf(vault.offline)
        private set
    var configured by mutableStateOf(vault.configured)
        private set
    var controlError by mutableStateOf("")
        private set
    private var generation = 0
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var client by mutableStateOf<Drive?>(null)
    var working by mutableStateOf(false)
        private set

    var checkResult by mutableStateOf("")
        private set

    var pending by mutableStateOf(false)
        private set

    private val settings = ui.host.getSharedPreferences("drive42", 0)
    var automatic by mutableStateOf(settings.getBoolean("auto", true))
        private set

    fun toggleAutomatic() {
        if (!ui.admin || working || ui.busy || paused || offline) return
        automatic = !automatic
        settings.edit().putBoolean("auto", automatic).apply()
        if (automatic) request()
    }

    fun transfer(download: Boolean) {
        val service = client ?: return
        val user = ui.user ?: return
        if (!ui.admin || working || ui.busy || paused || offline) return
        working = true
        ui.busy = true
        checkResult = ""
        ui.scope.launch {
            try {
                val changed =
                    withContext(Dispatchers.IO) {
                        ui.team.refresh(service)
                        require(user.validFor(ui.d.account(user.name))) { "Tu acceso cambió." }
                        val sync = InventorySync(ui.db, service)
                        if (download) sync.download(user.name)
                        else {
                            sync.run(user.name)
                            false
                        }
                    }
                done()
                pending = changed
                checkResult =
                    if (download) "Descarga completada. Se combinaron las existencias."
                    else "Subida confirmada en Google Drive."
                ui.msg(checkResult)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure(e)
            } finally {
                ui.busy = false
                try {
                    updateCatalog()
                } finally {
                    working = false
                }
            }
        }
    }

    fun inspect() {
        val service = client ?: return
        if (!ui.admin || working || ui.busy || paused || offline) return
        val actor = ui.me
        working = true
        checkResult = "Comprobando lectura…"
        ui.scope.launch {
            try {
                checkResult =
                    withContext(Dispatchers.IO) { InventorySync(ui.db, service).inspect(actor) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                checkResult =
                    if (e is IllegalArgumentException) e.message ?: "Revisa la nube"
                    else "No se pudo comprobar el inventario."
            } finally {
                working = false
            }
        }
    }

    var problem by mutableStateOf("")
        private set

    var time by mutableStateOf("")
        private set

    val connected
        get() = client != null

    val badge
        get() =
            when {
                paused -> "Pausada"
                offline -> "Solo local"
                working -> "Sincronizando"
                problem.isNotEmpty() -> "Revisar nube"
                !connected -> "Local"
                time.isEmpty() -> "Pendiente"
                else -> "Nube · $time"
            }

    fun request(changed: Boolean = false) {
        if (changed && connected) {
            pending = true
            checkResult = ""
        }
        wake.trySend(Unit)
    }

    private fun failure(e: Exception) {
        problem =
            if (e is IllegalArgumentException) e.message ?: "Revisa la nube"
            else "No se pudo sincronizar. Los datos locales se conservan."
    }

    private fun done() {
        checkResult = ""
        pending = false
        time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        problem = ""
    }

    suspend fun follow() {
        if (client == null && !working && !paused && !offline) {
            val start = generation
            try {
                val loaded =
                    withContext(Dispatchers.IO) { vault.load()?.let { Drive(it, ui.host) } }
                if (start == generation && !working && client == null) { client = loaded; configured = loaded != null }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure(e)
            }
        }
        while (currentCoroutineContext().isActive) {
            val service = client
            val user = ui.user ?: return
            if (service != null && !paused && !offline && !working && !ui.busy && (automatic || ui.team.linked)) {
                working = true
                try {
                    val before = ui.products
                    withContext(Dispatchers.IO) {
                        ui.team.refresh(service)
                        if (automatic && user.validFor(ui.d.account(user.name)))
                            InventorySync(ui.db, service).run(user.name)
                    }
                    if (automatic) done()
                    if (ui.products != before) pending = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure(e)
                } finally {
                    working = false
                    updateCatalog()
                }
            }
            withTimeoutOrNull(15000) {
                wake.receive()
                delay(450)
            }
        }
    }

    var peers by mutableStateOf(emptyList<org.json.JSONArray>())
        private set

    private suspend fun updateCatalog() {
        val accounts = withContext(Dispatchers.IO) { ui.d.accounts() }
        ui.users = accounts
        ui.user?.let { currentUser ->
            if (!currentUser.validFor(accounts.find { it.name == currentUser.name })) {
                ui.signOut()
                ui.msg("Tu acceso cambió. Inicia sesión de nuevo.")
                return
            }
        }
        val current = client
        val reports = withContext(Dispatchers.IO) { current?.cached() ?: emptyList() }
        if (client === current) peers = reports
        val updated = withContext(Dispatchers.IO) { ui.d.products() }
        if (!ui.busy && ui.user != null){
            if(ui.admin && ui.products!=updated){
                val events=withContext(Dispatchers.IO){ui.d.journal() to ui.d.movements5()}
                if(ui.admin && !ui.busy){ui.log5=events.first;ui.moves5=events.second}
            }
            if(!ui.busy && ui.user!=null)ui.products=updated
        }
    }

    internal fun control(
        op: CloudAction, password: String, config: CloudConfig? = null,
        mode: SyncMode = SyncMode.JOIN, success: () -> Unit,
    ) {
        val actor = ui.user ?: return
        if (!ui.admin || working || ui.busy) return
        if (offline && op != CloudAction.UNLOCK) return
        working = true
        ui.busy = true
        generation++
        controlError = ""
        ui.scope.launch {
            try {
                val next = withContext(Dispatchers.IO) {
                    verifyAdmin(ui.d, actor, password)
                    when (op) {
                        CloudAction.PAUSE -> {
                            vault.pause(true)
                            null
                        }
                        CloudAction.RESUME -> {
                            val current = Drive(requireNotNull(vault.load()) { "Faltan credenciales." }, ui.host)
                            vault.pause(false)
                            current
                        }
                        CloudAction.DISCONNECT, CloudAction.LOCAL, CloudAction.UNLOCK -> {
                            vault.clear(op == CloudAction.LOCAL)
                            null
                        }
                        CloudAction.CHANGE -> {
                            val target = requireNotNull(config)
                            val service = Drive(target, ui.host)
                            vault.save(target, detachTeam = true) {
                                prepareDestination(ui.db, service, actor.name, mode)
                            }
                            service
                        }
                    }
                }
                paused = vault.paused
                offline = vault.offline
                configured = vault.configured
                client = next
                if (op != CloudAction.PAUSE && op != CloudAction.RESUME) {
                    peers = emptyList()
                    pending = false
                }
                checkResult = ""
                problem = ""
                time = ""
                success()
                ui.msg(op.result)
                if (next != null) {
                    updateCatalog()
                    request()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                controlError = if (e is IllegalArgumentException) e.message ?: "Revisa los datos."
                    else "Operación sin confirmar. Comprueba la conexión y la hoja antes de repetir."
            } finally {
                ui.busy = false
                working = false
            }
        }
    }

    fun setup(config: CloudConfig, mode: SyncMode, password: String) {
        if (!ui.admin || configured || paused || offline || ui.team.linked) return
        control(CloudAction.CHANGE, password, config, mode) {}
    }

}

@Composable
fun Screen.CloudPanel() {
    if (!admin) return
    if(cloud.connected) OutlinedButton({detail="Equipos vinculados"}){Text("Equipos vinculados")}
    panel(true) {
        title("Google Drive · Brisa POS")
        note(cloud.badge, mint)
        if (cloud.problem.isNotEmpty())
            note(cloud.problem, androidx.compose.ui.graphics.Color(0xffffcf91))
        if (cloud.connected && !cloud.paused) {
            note(
                if (cloud.automatic)
                    "Sincronización automática al abrir, guardar y cada 15 segundos con la sesión visible."
                else
                    "Modo manual. Sube los cambios antes de cambiar de caja. El control de usuarios sigue activo.",
                mint,
            )
            if (cloud.pending) note("Cambios locales pendientes de confirmar", mint)
            else if (cloud.problem.isNotEmpty()) note("Sincronización pendiente de confirmar", mint)
            if (cloud.time.isNotEmpty())
                note("Última sincronización de la sesión · " + cloud.time, mint)
            FilledTonalButton({ cloud.transfer(false) }, enabled = !cloud.working && !busy) {
                Text("Sincronizar ahora")
            }
        }
    }
    cloudControls()
    if (cloud.offline || cloud.paused) return
    if (cloud.connected) {
        panel {
            title("Transferir con Google Drive")
            note(
                "Usa la hoja vinculada en la carpeta de tu negocio. Subir combina los cambios de todas las cajas. Bajar incorpora los cambios sin enviar los de esta caja."
            )
            action("Subir a Drive", !cloud.working && !busy) { cloud.transfer(false) }
            OutlinedButton({ cloud.transfer(true) }, enabled = !cloud.working && !busy) {
                Text("Bajar de Drive")
            }
            TextButton({ cloud.toggleAutomatic() }, enabled = !cloud.working && !busy) {
                Text(
                    if (cloud.automatic) "Cambiar a modo manual"
                    else "Activar sincronización automática"
                )
            }
            note("Usa el modo manual para mantener pendientes tus cambios después de bajar.")
            if (cloud.checkResult.isNotEmpty()) note(cloud.checkResult)
        }
        folderPanel()
        teamPanel()
    }
    if (!cloud.connected && !cloud.configured && !team.linked) {
        var folder by remember { mutableStateOf("") }

        var password by remember { mutableStateOf("") }

        var adminPassword by remember { mutableStateOf("") }
        var create by remember { mutableStateOf(products.isNotEmpty()) }

        panel {
            title("Vincular este teléfono")
            choices(listOf("Crear", "Unirme"), if (create) "Crear" else "Unirme") {
                create = it == "Crear"
            }
            note(
                if (create)
                    "Primer teléfono · Conecta una hoja preparada con el script de Brisa. Si ya tienes productos en el teléfono, deja solo los encabezados en la hoja."
                else
                    "Usa la misma URL y clave. Para el primer enlace de una caja nueva el catálogo debe estar vacío."
            )
            OutlinedTextField(
                folder,
                { folder = it },
                label = { Text("URL de Apps Script · /exec") },
            )
            field("Clave de conexión de Brisa", password, secret = true) { password = it }
            note("Copia la clave que generó prepararBrisa. No uses tu contraseña de Google.")
            field("Tu contraseña de administrador", adminPassword, secret = true) { adminPassword = it }
            if (cloud.controlError.isNotBlank()) note(cloud.controlError, amber)
            action(if (create) "Crear en Drive" else "Unirme a Drive", !cloud.working && !busy) {
                cloud.setup(
                    CloudConfig(folder.trim(), "drive", password.trim(), "drive-bridge"),
                    if (create) SyncMode.CREATE else SyncMode.JOIN,
                    adminPassword,
                )
            }
        }
    } else if (cloud.connected)
        panel {
            title("Conexión")
            note("Comprueba el inventario de la nube. Se procesarán los cambios de la hoja.")
            OutlinedButton({ cloud.inspect() }, enabled = !cloud.working && !busy) {
                Text("Comprobar conexión")
            }
        }
    panel {
        title("Qué se comparte")
        note(
            "Inventario, vencimientos, recepciones, ventas, devoluciones, gastos, turnos, importes de cuentas, abonos y cierres. Los nombres de clientes quedan en esta caja. Consulta Ventas → Todas las cajas. Cada caja cierra por separado. Activa los usuarios compartidos arriba. Las tasas y el diseño de factura se guardan en cada caja."
        )
        note(
            "Usa solo equipos de confianza. Sin conexión, cada caja trabaja con su último saldo. Si venden las últimas unidades al mismo tiempo, revisa los faltantes al reconectar.",
            amber,
        )
    }
}

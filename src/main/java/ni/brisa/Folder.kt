package ni.brisa

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

// Document picker copies carry only the inventory. Never include the Drive URL, key or accounts.
internal object FolderFile : CloudTransport {
    override fun read(): CloudFile? = error("Selecciona una copia de inventario")

    override fun write(bytes: ByteArray, etag: String?) = error("Crea una copia nueva")

    fun export(db: Local, actor: String, secret: String): ByteArray {
        val book = InventorySync(db, this).inventoryCopy(actor, null)
        return InventoryCipher("folder42/" + secret).seal(book.bytes(), true)
    }

    fun merge(db: Local, actor: String, secret: String, data: ByteArray) {
        val book = SharedBook.parse(InventoryCipher("folder42/" + secret).open(data))
        InventorySync(db, this).inventoryCopy(actor, book)
    }
}

@Composable
internal fun Screen.folderPanel() {
    var result by remember { mutableStateOf("") }
    val enabled = !busy && !cloud.working
    fun file(uri: Uri?, importing: Boolean) {
        if (uri == null || !admin || busy) return
        val actor = me
        result = ""
        task {
            d.permit(actor)
            val code = requireNotNull(CloudVault(host).load()).password
            val resolver = host.contentResolver
            if (importing) {
                val bytes =
                    requireNotNull(resolver.openInputStream(uri)) { "No se pudo abrir la copia." }
                        .use { it.limitedBytes(MAX_WIRE) }
                FolderFile.merge(db, actor, code, bytes)
                result = "Se combinaron las existencias. Revisa el inventario de esta caja."
            } else {
                val bytes = FolderFile.export(db, actor, code)
                requireNotNull(resolver.openOutputStream(uri, "wt")) {
                        "No se pudo guardar la copia."
                    }
                    .use { it.write(bytes) }
                result =
                    "Archivo entregado a la carpeta elegida. Comprueba en Drive que la carga haya terminado."
            }
        }
    }
    val save =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream")
        ) {
            file(it, false)
        }
    val open =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file(it, true) }
    var confirm by remember { mutableStateOf(false) }
    panel {
        title("Copia de inventario en carpeta")
        note(
            "Elige Drive en el selector de Android. El archivo .brisa está cifrado con la clave del negocio y contiene solo el catálogo y las existencias."
        )
        OutlinedButton(
            {
                val stamp =
                    LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
                save.launch("Inventario-$stamp.brisa")
            },
            Modifier.fillMaxWidth(),
            enabled = enabled,
        ) {
            Text("Guardar copia en carpeta")
        }
        OutlinedButton({ confirm = true }, Modifier.fillMaxWidth(), enabled = enabled) {
            Text("Cargar copia desde carpeta")
        }
        if (result.isNotEmpty()) note(result)
    }
    if (confirm)
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Combinar inventarios") },
            text = {
                Text(
                    "Selecciona una copia .brisa del mismo negocio. Se incorporarán los movimientos pendientes sin duplicarlos. No revierte ventas ni borra registros. La próxima sincronización compartirá los cambios."
                )
            },
            dismissButton = { TextButton({ confirm = false }) { Text("Cancelar") } },
            confirmButton = {
                Button({
                    confirm = false
                    open.launch(arrayOf("*/*"))
                }) {
                    Text("Elegir copia")
                }
            },
        )
}

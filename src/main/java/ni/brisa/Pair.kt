package ni.brisa

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File

internal fun qr(c:CloudConfig):Bitmap {
    validateDrive(c)
    val m=QRCodeWriter().encode("BRISA4|${c.folder}|${c.password}",BarcodeFormat.QR_CODE,768,768)
    return Bitmap.createBitmap(IntArray(768*768){ if(m[it%768,it/768]) -16777216 else -1 },768,768,Bitmap.Config.ARGB_8888)
}

@Composable fun Screen.teamPanel(){
    var pw by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    val enabled=!busy && !cloud.working
    panel {
        title("Usuarios compartidos")
        if(!team.linked){
            note("Primera caja · Publica tus cuentas una sola vez. Los demás administradores necesitan un restablecimiento de contraseña para gestionar usuarios.")
            field("Tu contraseña de administrador",pw,secret=true){pw=it}
            action("Publicar mis usuarios",enabled && pw.isNotEmpty()){ task { team.change(pw) } }
            HorizontalDivider()
            note("Otra caja · Al descargar, las cuentas del negocio sustituirán las cuentas locales y se cerrará tu sesión. Se conservan ventas y movimientos.",amber)
            OutlinedButton({show=!show},enabled=enabled){Text(if(show) "Cancelar" else "Usar cuentas del negocio")}
            if(show) action("Confirmar sustitución",enabled){task { team.adopt() }}
        } else {
            note("En el otro teléfono selecciona Conectarse a un negocio existente. Escanea el QR en privado. Contiene la clave de acceso al negocio.",amber)
            OutlinedButton({show=!show}){Text(if(show) "Ocultar QR" else "Mostrar QR para vincular")}
            if(show) {
                DisposableEffect(Unit) {
                    val flag=android.view.WindowManager.LayoutParams.FLAG_SECURE
                    host.window.addFlags(flag)
                    onDispose {host.window.clearFlags(flag)}
                }
                val image=remember {runCatching {qr(CloudVault(host).load()!!)}.getOrNull()}
                if(image!=null) Image(image.asImageBitmap(),"QR de vinculación",Modifier.fillMaxWidth().aspectRatio(1f))
                else note("Usa la URL y clave manualmente.")
            }
        }
    }
}

@Composable fun Screen.joinPanel(){
    var url by remember {mutableStateOf("")}
    var secret by remember {mutableStateOf("")}
    val file=remember {File(host.cacheDir,"labels/vincular.jpg")}
    fun uri()=FileProvider.getUriForFile(host,"ni.brisa.labels",file)
    val camera=rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()){ok->
        if(ok) try {
            val reader=BarcodeScanning.getClient()
            reader.process(InputImage.fromFilePath(host,uri())).addOnCompleteListener { t->
                val parts=if(t.isSuccessful) t.result.mapNotNull { it.rawValue }.firstOrNull {it.startsWith("BRISA4|")}?.split('|') else null
                if(parts?.size==3){url=parts[1];secret=parts[2]}else msg("No se reconoció el QR de Brisa.")
                reader.close()
                file.delete()
            }
        }catch(_:Exception){ file.delete();msg("No se pudo leer el QR.") } else file.delete()
    }
    panel {
        title("Vincular caja")
        note("Escanea el QR del administrador o escribe los datos de Google Drive. Revisa la URL antes de conectar.")
        OutlinedButton({try { file.parentFile?.mkdirs();camera.launch(uri()) } catch(_:Exception){msg("Usa los datos manualmente.")}},enabled=!busy){Text("Escanear QR")}
        OutlinedTextField(url,{url=it},Modifier.fillMaxWidth(),label={Text("URL de Apps Script · /exec")})
        field("Clave de conexión",secret,secret=true){secret=it}
        action("Descargar usuarios e inventario",!busy){
            val config=CloudConfig(url.trim(),"drive",secret.trim(),"drive-bridge")
            task { team.join(config) }
        }
    }
}

package ni.brisa

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlinx.coroutines.*

data class InvoiceStyle(
    val name: String = "BRISA POS",
    val phone: String = "",
    val address: String = "",
    val thanks: String = "Gracias por su compra",
    val image: String = "",
    val width: Int = 50,
    val cutoff: Int = 160,
    val feed: Int = 1,
) {
    fun logo(columns: Int): Bitmap? {
        if (image.isEmpty()) return null
        val bytes = Base64.getDecoder().decode(image)
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val w =
            minOf(columns * 12 * width / 100, 512 * src.width / src.height).coerceAtLeast(8) / 8 * 8
        val h = (w * src.height / src.width).coerceIn(1, 512)
        val scaled = Bitmap.createScaledBitmap(src, w, h, true)
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val a = p ushr 24
            val y = ((p shr 16 and 255) * 299 + (p shr 8 and 255) * 587 + (p and 255) * 114) / 1000
            pixels[i] = if (255 - (255 - y) * a / 255 < cutoff) -16777216 else -1
        }
        val first = pixels.indexOfFirst { it != -1 }
        if (first < 0) return null
        val top = first / w
        val bottom = pixels.indexOfLast { it != -1 } / w
        return Bitmap.createBitmap(pixels, top * w, w, w, bottom - top + 1, Bitmap.Config.ARGB_8888)
    }

    fun raster(columns: Int): ByteArray {
        val b = logo(columns) ?: return ByteArray(0)
        val stride = b.width / 8
        val out = ByteArrayOutputStream()
        out.write(
            byteArrayOf(
                29,
                118,
                48,
                0,
                stride.toByte(),
                0,
                b.height.toByte(),
                (b.height / 256).toByte(),
            )
        )
        for (y in 0 until b.height) for (x in 0 until stride) {
            var bits = 0
            for (k in 0..7) if (b.getPixel(x * 8 + k, y) == -16777216) bits = bits or (128 shr k)
            out.write(bits)
        }
        return out.toByteArray()
    }

    fun save(c: Context) {
        check(
            c.getSharedPreferences("invoice40", 0)
                .edit()
                .putString("name", name)
                .putString("phone", phone)
                .putString("address", address)
                .putString("thanks", thanks)
                .putString("logo", image)
                .putInt("feed", feed)
                .putInt("width", width)
                .putInt("cut", cutoff)
                .commit()
        )
    }
}

fun invoiceStyle(c: Context) =
    with(c.getSharedPreferences("invoice40", 0)) {
        InvoiceStyle(
            getString("name", "BRISA POS")!!,
            getString("phone", "")!!,
            getString("address", "")!!,
            getString("thanks", "Gracias por su compra")!!,
            getString("logo", "")!!,
            getInt("width", 50),
            getInt("cut", 160),
            getInt("feed", 1),
        )
    }

internal fun importLogo(c: Context, u: Uri): String {
    fun stream() = requireNotNull(c.contentResolver.openInputStream(u))
    val opt =
        BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inSampleSize = 1
        }
    stream().use { BitmapFactory.decodeStream(it, null, opt) }
    require(opt.outWidth > 0 && opt.outHeight > 0)
    opt.inJustDecodeBounds = false
    while (maxOf(opt.outWidth, opt.outHeight) / opt.inSampleSize > 1200) opt.inSampleSize *= 2
    val bmp = requireNotNull(stream().use { BitmapFactory.decodeStream(it, null, opt) })
    val scale = minOf(1f, 576f / maxOf(bmp.width, bmp.height))
    val out = ByteArrayOutputStream()
    check(
        Bitmap.createScaledBitmap(
                bmp,
                maxOf(1, (bmp.width * scale).toInt()),
                maxOf(1, (bmp.height * scale).toInt()),
                true,
            )
            .compress(Bitmap.CompressFormat.PNG, 100, out)
    )
    return Base64.getEncoder().encodeToString(out.toByteArray())
}

@Composable
fun invoiceHeader(s: InvoiceStyle, cols: Int = 32) {
    val b = remember(s.image, s.width, s.cutoff, cols) { s.logo(cols) }
    if (b != null)
        Box(Modifier.fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) {
            Image(
                b.asImageBitmap(),
                "Logo monocromo",
                Modifier.fillMaxWidth(b.width / (cols * 12f))
                    .aspectRatio(b.width.toFloat() / b.height),
            )
        }
    Text(
        s.name,
        Modifier.fillMaxWidth(),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.titleLarge,
    )
    if (s.address.isNotBlank())
        Text(s.address, Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    if (s.phone.isNotBlank())
        Text("Tel. " + s.phone, Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
}

@Composable
fun Screen.invoicePanel() {
    var s by remember { mutableStateOf(invoiceStyle(host)) }
    val local = rememberCoroutineScope()
    var reading by remember { mutableStateOf(false) }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null)
                local.launch {
                    reading = true
                    try {
                        val img = withContext(Dispatchers.IO) { importLogo(host, uri) }
                        s = s.copy(image = img)
                    } catch (_: Exception) {
                        msg("Elige una imagen PNG o JPG válida.")
                    } finally {
                        reading = false
                    }
                }
        }
    panel(true) {
        note("IMPRESIÓN   /   ESTA CAJA", mint)
        title("Tu negocio en cada factura")
        note(
            "Importa el logo a color. Brisa lo convierte a blanco y negro para la impresora térmica.",
            mint,
        )
        FilledTonalButton({ picker.launch("image/*") }, enabled = !reading) {
            Text(if (s.image.isEmpty()) "Importar logo" else "Cambiar logo")
        }
    }
    if (s.image.isNotEmpty())
        panel {
            note("Ancho del logo · ${s.width} % del papel")
            Slider(s.width.toFloat(), { s = s.copy(width = it.toInt()) }, valueRange = 20f..100f)
            note("Intensidad del negro")
            Slider(s.cutoff.toFloat(), { s = s.copy(cutoff = it.toInt()) }, valueRange = 25f..245f)
            TextButton({ s = s.copy(image = "") }) { Text("Quitar logo") }
        }
    val cols = remember { host.getSharedPreferences("usb_devices", 0).getInt("columns", 32) }
    note("VISTA PREVIA   /   $cols COLUMNAS")
    panel {
        invoiceHeader(s, cols)
        HorizontalDivider()
        Text("Comprobante #001 · Ejemplo")
        Text(
            "Cant. x Producto\n      Precio unitario / Importe\n2 x Café molido\n    C$ 45.00 c/u = C$ 90.00",
            fontFamily = FontFamily.Monospace,
        )
        HorizontalDivider()
        title("TOTAL   C$ 90.00")
        Text(s.thanks, Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    }
    panel {
        note("Avance antes del corte · ${s.feed} líneas")
        Slider(
            s.feed.toFloat(),
            { s = s.copy(feed = Math.round(it)) },
            steps = 4,
            valueRange = 0f..5f,
        )
        note(
            "Si falta texto al cortar, aumenta el avance. El margen físico depende de tu impresora."
        )
        field("Nombre del negocio", s.name) { s = s.copy(name = it) }
        field("Teléfono", s.phone) { s = s.copy(phone = it) }
        field("Dirección del local", s.address) { s = s.copy(address = it) }
        field("Mensaje al pie", s.thanks) { s = s.copy(thanks = it) }
        action("Guardar factura", !busy && !reading && s.name.isNotBlank()) {
            val saved = s
            task {
                d.permit(me)
                saved.save(host)
                detail = ""
            }
        }
        note("En Impresoras y USB elige la impresora e imprime una prueba.")
    }
}

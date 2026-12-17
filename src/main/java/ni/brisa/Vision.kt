package ni.brisa

import android.content.Context
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import kotlinx.coroutines.*

data class LabelData(
    val name: String = "",
    val price: String = "",
    val code: String = "",
    val usd: Boolean = false,
)

private const val currencyMark = """C\s*\$|NIO|C[ÓO]RDOBAS?|US\s*\$|USD|D[ÓO]LAR(?:ES)?|\$"""
private const val amount = """[0-9]+(?:[.,][0-9]+)*"""
private val before = Regex("""(?i)(?<![\p{L}0-9])($currencyMark)\s*:?\s*($amount)(?![0-9.,%])""")
private val after = Regex("""(?i)(?<![0-9.,-])($amount)\s*($currencyMark)(?![\p{L}0-9]|\s*[0-9])""")
private val isolatedCurrency = Regex("""(?i)^(?:precio(?: de venta)?\s*:?\s*)?($currencyMark)$""")
private val byLabel = Regex("""(?i)^(?:precio(?: de venta)?|pvp|valor)\s*:?\s*($amount)$""")
private val titleMark =
    Regex("""(?i)^(?:nombre(?: del producto)?|producto|descripci[óo]n|art[íi]culo)\s*[:\-]\s*""")
private val metadata =
    Regex(
        """(?i)^(?:SKU|EAN|GTIN|UPC|c[óo]digo|c[óo]d|lote|vence|caducidad|fabricado|tel|pvp|precio|valor|oferta|antes|ahora|peso|contenido|ingredientes|informaci[óo]n|http|www|iva|total|descuento|marca|cantidad|vencimiento|válido|valido|NIO|USD)\b"""
    )

internal fun normalizedPrice(number: String): String? {
    // Only accept consistent decimal and grouping separators, never round OCR artifacts.
    val clean =
        when {
            number.matches(Regex("""[0-9]{1,3}(?:,[0-9]{3})+(?:\.[0-9]{1,2})?""")) ->
                number.replace(",", "")
            number.matches(Regex("""[0-9]{1,3}(?:\.[0-9]{3})+(?:,[0-9]{1,2})?""")) ->
                number.replace(".", "").replace(',', '.')
            number.matches(Regex("""[0-9]{1,7}(?:[.,][0-9]{1,2})?""")) -> number.replace(',', '.')
            else -> return null
        }
    if (clean.length > 10 || cents(clean) !in 1..999999999L) return null
    return clean.toBigDecimal().setScale(2).toPlainString()
}

// A printed number is a fallback only if the retail check digit agrees.
private fun printedCode(line: String): String? {
    val code =
        line
            .replace(Regex("""(?i)^(?:EAN|GTIN|UPC|c[óo]digo(?: de barras)?)\s*:?\s*"""), "")
            .replace(" ", "")
            .replace("-", "")
    if (
        code.length !in setOf(8, 12, 13, 14) ||
            code.any { it !in '0'..'9' } ||
            code.all { it == '0' }
    )
        return null
    val sum =
        code.reversed().mapIndexed { i, digit -> (digit - '0') * (if (i % 2 == 0) 1 else 3) }.sum()
    return code.takeIf { sum % 10 == 0 }
}

internal fun parseLabel(text: String, codes: List<String> = emptyList()): LabelData {
    val lines =
        text
            .lineSequence()
            .map { it.replace(Regex("""[\s\u00a0]+"""), " ").trim() }
            .filter { it.length in 1..240 }
            .take(150)
            .toList()
    val detected =
        codes
            .map { it.trim() }
            .filter { it.length in 1..120 && it.none(Char::isISOControl) }
            .distinct()
    val code =
        if (detected.isEmpty()) lines.mapNotNull(::printedCode).distinct().singleOrNull()
        else detected.singleOrNull()

    val prices = mutableSetOf<Pair<String, Boolean>>()
    val implicit = mutableSetOf<String>()
    val names = mutableListOf<Pair<String, Boolean>>()
    for ((i, line) in lines.withIndex()) {
        fun addPrice(number: String, mark: String) {
            val currency = mark.uppercase()
            normalizedPrice(number)?.let {
                prices.add(
                    it to (currency == "$" || currency.startsWith("US") || currency.startsWith("D"))
                )
            }
        }
        before.findAll(line).forEach { addPrice(it.groupValues[2], it.groupValues[1]) }
        after.findAll(line).forEach { addPrice(it.groupValues[1], it.groupValues[2]) }
        // OCR occasionally separates the currency symbol from a large price on the next line.
        isolatedCurrency.matchEntire(line)?.let { mark ->
            lines
                .getOrNull(i + 1)
                ?.takeIf { it.matches(Regex(amount)) }
                ?.let { addPrice(it, mark.groupValues[1]) }
        }
        val raw =
            byLabel.matchEntire(line)?.groupValues?.get(1)
                ?: line.takeIf { it.matches(Regex("""[0-9]{1,7}[.,][0-9]{2}""")) }
        raw?.let(::normalizedPrice)?.let { implicit.add(it) }

        val candidate =
            line
                .replace(before, "")
                .replace(after, "")
                .replace(titleMark, "")
                .trim(' ', '|', ':', '-', '·')
        if (
            candidate.length in 2..120 &&
                candidate != code &&
                candidate.count(Char::isLetter) >= 2 &&
                !metadata.containsMatchIn(candidate) &&
                !candidate.matches(
                    Regex(
                        """(?i)(?:$currencyMark|producto|nombre|descripci[óo]n|[0-9.,]+\s*(?:ml|kg|gr|oz|lb))"""
                    )
                )
        ) {
            names.add(candidate to titleMark.containsMatchIn(line))
        }
    }
    // Do not guess which price or barcode applies when several products appear in one image.
    val value =
        if (prices.isEmpty()) implicit.singleOrNull()?.let { it to false }
        else prices.singleOrNull()
    return LabelData(
        (names.firstOrNull { it.second } ?: names.firstOrNull())?.first.orEmpty(),
        value?.first.orEmpty(),
        code.orEmpty(),
        value?.second ?: false,
    )
}

// Both models are bundled. Read off the UI thread and keep the bitmap alive until both tasks
// finish.
private fun recognizeLabel(context: Context, uri: Uri, invoice:Boolean): LabelData {
    require(uri.scheme == "content")
    fun stream() = requireNotNull(context.contentResolver.openInputStream(uri))
    val options =
        BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inSampleSize = 1
        }
    stream().use { BitmapFactory.decodeStream(it, null, options) }
    require(options.outWidth > 0 && options.outHeight > 0)
    options.inJustDecodeBounds = false
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 2200) {
        options.inSampleSize *= 2
    }
    val rotation =
        try {
            stream().use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                    3,
                    4 -> 180
                    5,
                    6 -> 90
                    7,
                    8 -> 270
                    else -> 0
                }
            }
        } catch (_: Exception) {
            0
        }
    val bitmap = requireNotNull(stream().use { BitmapFactory.decodeStream(it, null, options) })
    try {
        val image = InputImage.fromBitmap(bitmap, rotation)
        val text =
            try {
                val reader = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                try {
                    val result=Tasks.await(reader.process(image))
                    if(invoice) {
                        val groups=mutableListOf<MutableList<com.google.mlkit.vision.text.Text.Line>>()
                        result.textBlocks.flatMap { it.lines }.sortedBy { it.boundingBox?.centerY() }.forEach { line ->
                            val box=line.boundingBox
                            val prev=groups.lastOrNull()?.firstOrNull()?.boundingBox
                            if(box!=null && prev!=null && kotlin.math.abs(box.centerY()-prev.centerY()) < maxOf(box.height(),prev.height())*0.5)
                                groups.last().add(line)
                            else groups.add(mutableListOf(line))
                        }
                        groups.joinToString("\n") { g -> g.sortedBy { it.boundingBox?.left }.joinToString(" ") { it.text } }
                    } else result.text
                } finally {
                    reader.close()
                }
            } catch (_: Exception) {
                null
            }
        if(invoice) return LabelData(name=text.orEmpty())
        val codes =
            try {
                val formats =
                    BarcodeScannerOptions.Builder()
                        .setBarcodeFormats(
                            Barcode.FORMAT_EAN_13,
                            Barcode.FORMAT_EAN_8,
                            Barcode.FORMAT_UPC_A,
                            Barcode.FORMAT_UPC_E,
                            Barcode.FORMAT_CODE_128,
                            Barcode.FORMAT_CODE_39,
                            Barcode.FORMAT_CODE_93,
                            Barcode.FORMAT_ITF,
                            Barcode.FORMAT_CODABAR,
                        )
                        .build()
                val scanner = BarcodeScanning.getClient(formats)
                try {
                    Tasks.await(scanner.process(image)).mapNotNull { it.rawValue }
                } finally {
                    scanner.close()
                }
            } catch (_: Exception) {
                null
            }
        check(text != null || codes != null)
        return parseLabel(text.orEmpty(), codes.orEmpty())
    } finally {
        bitmap.recycle()
    }
}

@Composable
fun Screen.VisionInput(invoice:Boolean=false, onRead: (LabelData) -> Unit) {
    if (!admin) return
    val localScope = rememberCoroutineScope()
    var reading by remember { mutableStateOf(false) }
    var suggestion by remember { mutableStateOf<LabelData?>(null) }
    var hint by remember { mutableStateOf("") }
    var captureName by rememberSaveable { mutableStateOf<String?>(null) }
    val directory = remember(host) { File(host.cacheDir, "labels") }
    fun analyze(uri: Uri, captured: File? = null) {
        hint = ""
        suggestion = null
        reading = true
        localScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { recognizeLabel(host, uri, invoice) }
                if(invoice && admin && result.name.isNotBlank()) onRead(result)
                else if (result == LabelData()) {
                    hint = "No se pudo leer la imagen. Acerca la cámara y evita reflejos."
                } else if (admin) suggestion = result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                hint = "No se pudo analizar la foto. Prueba otra imagen o escribe los datos."
            } finally {
                captured?.delete()
                reading = false
            }
        }
    }
    val gallery =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) {
            if (it != null) analyze(it)
        }
    val camera =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
            val file = captureName?.let { File(directory, it) }
            captureName = null
            if (ok && file != null && file.length() > 0) {
                analyze(FileProvider.getUriForFile(host, "ni.brisa.labels", file), file)
            } else {
                file?.delete()
                if (ok) hint = "La foto no se guardó. Vuelve a intentarlo."
            }
        }
    Text(if(invoice) "Escanear factura" else "Leer etiqueta con IA", fontWeight = FontWeight.Bold)
    note(if(invoice) "Toma la foto de frente y verifica cada precio unitario en C$." else "Enfoca el nombre, el precio y el código de barras de un solo producto.")
    val enabled = !busy && !reading && captureName == null
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(
            onClick = {
                try {
                    directory.mkdirs()
                    directory
                        .listFiles()
                        ?.filter { it.lastModified() < System.currentTimeMillis() - 86400000L }
                        ?.forEach { it.delete() }
                    val file = File.createTempFile("etiqueta-", ".jpg", directory)
                    captureName = file.name
                    camera.launch(FileProvider.getUriForFile(host, "ni.brisa.labels", file))
                } catch (_: Exception) {
                    captureName?.let { File(directory, it).delete() }
                    captureName = null
                    hint = "No se pudo abrir la cámara. Elige una foto de la galería."
                }
            },
            modifier = Modifier.weight(1f),
            enabled = enabled,
        ) {
            Text("Tomar foto")
        }
        OutlinedButton(
            onClick = {
                try {
                    gallery.launch("image/*")
                } catch (_: Exception) {
                    hint = "No se pudo abrir la galería."
                }
            },
            modifier = Modifier.weight(1f),
            enabled = enabled,
        ) {
            Text("Galería")
        }
    }
    if (reading) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        note("Leyendo la imagen en este dispositivo…")
    }
    if (hint.isNotEmpty()) note(hint, amber)
    suggestion?.let { data ->
        val mark = if (data.usd) "US$" else "C$"
        Text(data.name.ifEmpty { "Nombre sin identificar" }, fontWeight = FontWeight.Bold)
        Text(if (data.price.isEmpty()) "Precio sin identificar" else "$mark ${data.price}")
        Text(if (data.code.isEmpty()) "Código sin identificar" else "Código · ${data.code}")
        val match =
            products.firstOrNull {
                it.id != selected?.id &&
                    data.code.isNotBlank() &&
                    (it.code.equals(data.code, true) || it.sku.equals(data.code, true))
            }
        if (match != null) note("Código ya registrado en ${match.name}.", amber)
        note("Comprueba la moneda y corrige los datos en el formulario antes de guardar.")
        Row {
            FilledTonalButton(
                onClick = {
                    if (admin) onRead(data)
                    suggestion = null
                },
                enabled = enabled,
            ) {
                Text("Usar datos")
            }
            TextButton(onClick = { suggestion = null }) { Text("Descartar") }
        }
    }
}

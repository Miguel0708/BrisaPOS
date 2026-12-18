package ni.brisa

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.print.pdf.PrintedPdfDocument
import java.io.IOException
import kotlinx.coroutines.*

// 58 mm roll with a 48 mm printable strip, 384 dots at 203 dpi.
internal class RollReceipt(val rows: List<EscPos.Row>, val logo: Bitmap?, val feed: Int) {
    val logoHeight = if (logo == null) 0 else logo.height + 8
    val height = logoHeight + (rows.size + feed.coerceIn(0, 5)) * 26 + 12
    fun attributes() = PrintAttributes.Builder()
        .setMediaSize(PrintAttributes.MediaSize("BRISA58", "Rollo 58 mm", 2284,
            (height * 1000 / 203 + 110).coerceIn(2400, 16000)))
        .setResolution(PrintAttributes.Resolution("thermal", "203 dpi", 203, 203))
        .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
        .setColorMode(PrintAttributes.COLOR_MODE_MONOCHROME)
        .build()

    // Fit whole lines when a driver overrides the requested paper size or margins.
    fun layout(width: Int, available: Int): RollPages {
        val scale = minOf(135.8f / 384, width / 384f, available.toFloat() / (logoHeight + 44))
        require(scale > 0)
        val capacity = (available / scale).toInt() - 12
        val first = ((capacity - logoHeight) / 26).coerceAtLeast(1)
        val rest = (capacity / 26).coerceAtLeast(1)
        val pages = 1 + (maxOf(rows.size - first, 0) + rest - 1) / rest
        return RollPages(scale, first, rest, pages)
    }
}

internal data class RollPages(val scale: Float, val first: Int, val rest: Int, val pages: Int) {
    fun start(index: Int) = if (index == 0) 0 else first + (index - 1) * rest
}

internal fun Main.openPrintDialog(receipt: RollReceipt) {
    val printer = getSystemService(PrintManager::class.java)
        ?: throw IOException("Este POS no dispone del servicio de impresión de Android.")
    val adapter = object : PrintDocumentAdapter() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        lateinit var attributes: PrintAttributes
        lateinit var plan: RollPages

        override fun onLayout(old: PrintAttributes?, new: PrintAttributes, signal: CancellationSignal,
            callback: LayoutResultCallback, extras: Bundle?) {
            if (signal.isCanceled) return callback.onLayoutCancelled()
            try {
                attributes = new
                PrintedPdfDocument(this@openPrintDialog, new).withPdf {
                    val area = it.pageContentRect
                    plan = receipt.layout(area.width(), area.height())
                }
                val info = PrintDocumentInfo.Builder("Brisa-58mm.pdf")
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(plan.pages).build()
                callback.onLayoutFinished(info, old != new)
            } catch (_: Exception) {
                callback.onLayoutFailed("Elige un tamaño de papel válido.")
            }
        }

        override fun onWrite(pages: Array<out PageRange>, destination: ParcelFileDescriptor,
            signal: CancellationSignal, callback: WriteResultCallback) {
            val current = plan
            val paper = attributes
            scope.launch {
                try {
                    val written = withContext(Dispatchers.IO) {
                        val included = mutableListOf<PageRange>()
                        ParcelFileDescriptor.AutoCloseOutputStream(destination).use { output ->
                            PrintedPdfDocument(this@openPrintDialog, paper).withPdf { pdf ->
                                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                    typeface = Typeface.MONOSPACE
                                    textSize = 19f
                                }
                                for (i in 0 until current.pages) {
                                    if (signal.isCanceled) break
                                    if (pages.none { i in it.start..it.end }) continue
                                    val page = pdf.startPage(i)
                                    try {
                                        val canvas = page.canvas
                                        canvas.translate((pdf.pageContentRect.width() - 384 * current.scale) / 2, 4 * current.scale)
                                        canvas.scale(current.scale, current.scale)
                                        if (i == 0) receipt.logo?.let {
                                            canvas.drawBitmap(it, (384 - it.width) / 2f, 0f, null)
                                            canvas.translate(0f, receipt.logoHeight.toFloat())
                                        }
                                        for (n in current.start(i) until minOf(current.start(i+1), receipt.rows.size)) {
                                            val row = receipt.rows[n]
                                            paint.isFakeBoldText = row.bold
                                            paint.textAlign = if (row.centered) Paint.Align.CENTER else Paint.Align.LEFT
                                            canvas.drawText(row.text, if (row.centered) 192f else 0f, 20f, paint)
                                            canvas.translate(0f, 26f)
                                        }
                                    } finally {
                                        pdf.finishPage(page)
                                    }
                                    included.add(PageRange(i, i))
                                }
                                if (!signal.isCanceled) pdf.writeTo(output)
                            }
                        }
                        included.toTypedArray()
                    }
                    if (signal.isCanceled) callback.onWriteCancelled()
                    else callback.onWriteFinished(written)
                } catch (e: CancellationException) {
                    callback.onWriteCancelled()
                } catch (_: Exception) {
                    callback.onWriteFailed("No se pudo preparar la factura.")
                }
            }
        }
        override fun onFinish() { scope.cancel() }
    }
    val submitted: android.print.PrintJob? = printer.print("Brisa POS · 58 mm", adapter, receipt.attributes())
    if (submitted == null)
        throw IOException("Activa un servicio de impresión en los ajustes de Android.")
}

private inline fun PrintedPdfDocument.withPdf(action: (PrintedPdfDocument) -> Unit) {
    try {
        action(this)
    } finally {
        close()
    }
}

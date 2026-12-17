package ni.brisa

import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.time.LocalDate

data class Draft(val item:String="",val price:String="",val unit:String="unidad",val original:String="")

fun invoiceLines(text:String):List<Draft> {
    val numbers=Regex("""(?<![\d.,])\d+(?:[.,]\d+)*(?![\d.,%])""")
    val skip=Regex("""(?i)^(?:total|sub\s*total|iva|ruc|factura|fecha|tel|precio|cantidad|descuento|cliente|direcci[oó]n|cambio|saldo|efectivo|pago|vencimiento)\b""")
    return text.lines().mapNotNull { raw ->
        val line=raw.trim()
        if(skip.containsMatchIn(line)) return@mapNotNull null
        val clean=line.replace(Regex("""^\d+(?:[.,]\d+)?\s+(?:[xX]\s+)?"""),"")
        val values=numbers.findAll(clean).toList()
        val match=values.firstOrNull { it.value.matches(Regex(""".*[.,]\d{1,2}""")) }
            ?: values.takeLast(2).firstOrNull() ?: return@mapNotNull null
        val item=clean.substring(0,match.range.first).replace(Regex("""(?i)\s*(?:C\$|US\$|NIO|USD|\$)\s*$"""),"").trim()
        if(item.count { it.isLetter() } < 2) return@mapNotNull null
        Draft(item.take(120),normalizedPrice(match.value) ?: "",original=line)
    }
}

fun canonical(s:String)=s.trim().lowercase().replace(Regex("""\s+""")," ")
fun comparisons(quotes:List<Quote>)=quotes.groupBy { canonical(it.item) to canonical(it.unit) }
    .values.map { group -> group.sortedWith(compareByDescending<Quote> { it.day }.thenByDescending { it.id })
        .distinctBy { canonical(it.vendor) }.sortedBy { it.price } }

@Composable
fun Screen.supplierPanel() {
    var mode by remember { mutableStateOf("Comparar") }
    var search by remember { mutableStateOf("") }
    var vendor by remember { mutableStateOf("") }
    var ref by remember { mutableStateOf("") }
    var dayText by remember { mutableStateOf(LocalDate.now().toString()) }
    var raw by remember { mutableStateOf("") }
    val lines=remember { mutableStateListOf<Draft>() }
    choices(listOf("Comparar","Nueva factura","Historial"),mode){mode=it}
    if(mode!="Nueva factura") {
        field("Buscar producto",search){search=it}
        val filtered=quotes.filter { canonical(search) in canonical(it.item) }
        if(filtered.isEmpty()) note("Sin precios. En Nueva factura puedes tomar una foto o escribir los productos.")
        if(mode=="Comparar") {
            note("Último precio por proveedor, de menor a mayor. Se agrupan el mismo nombre y presentación.")
            comparisons(filtered).forEach { list ->
                panel {
                    title(list.first().item+" · "+list.first().unit)
                    list.forEach { q ->
                        val best=q.price==list.first().price
                        if(best) Text((if(list.size==1) "Único precio" else "Mejor precio")+" · "+money(q.price),color=ink,style=MaterialTheme.typography.titleMedium)
                        Text(q.vendor+"   "+money(q.price))
                        note(q.day+" · "+if(best) "Precio de referencia" else "+"+money(q.price-list.first().price))
                    }
                }
            }
        } else filtered.forEach { q -> panel {
            title(q.item+" · "+money(q.price))
            Text(q.vendor+" · "+q.unit)
            note(q.day+" · "+q.ref+" · "+q.actor)
        } }
        return
    }
    panel {
        VisionInput(invoice=true) { result ->
            raw=result.name
            if(vendor.isBlank()) vendor=raw.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(120)
            lines.addAll(invoiceLines(raw))
        }
        if(raw.isNotEmpty()) {
            var show by remember { mutableStateOf(false) }
            TextButton({show=!show}){Text(if(show) "Ocultar lectura" else "Ver texto leído")}
            if(show) Text(raw)
            if(lines.isEmpty()) note("No se detectaron filas. Añade los productos manualmente.")
        }
        field("Proveedor",vendor){vendor=it}
        field("Factura o referencia",ref){ref=it}
        field("Fecha · AAAA-MM-DD",dayText){dayText=it}
        note("Revisa cada sugerencia. Usa el mismo nombre y presentación para comparar. Guardar precios no modifica existencias ni descuenta efectivo.")
    }
    lines.forEachIndexed { i,line ->
        panel {
            title("Producto ${i+1}")
            if(line.original.isNotBlank()) note(line.original)
            field("Producto",line.item){lines[i]=line.copy(item=it)}
            val matches=(products.map { it.name }+quotes.map { it.item }).distinct().filter {
                line.item.isNotBlank() && it.contains(line.item,true) && it!=line.item }.take(3)
            if(matches.isNotEmpty()) choices(matches,""){lines[i]=line.copy(item=it)}
            field("Presentación · unidad, kg, caja…",line.unit){lines[i]=line.copy(unit=it)}
            field("Precio unitario en C$",line.price,true){lines[i]=line.copy(price=it)}
            TextButton({lines.removeAt(i)}){Text("Quitar fila")}
        }
    }
    OutlinedButton({lines.add(Draft())}){Text("Añadir producto")}
    val date=runCatching { LocalDate.parse(dayText) }.getOrNull()
    val valid=date!=null && !date.isAfter(LocalDate.now()) && vendor.isNotBlank() && lines.isNotEmpty() &&
        lines.all { it.item.isNotBlank() && it.unit.isNotBlank() && cents(it.price) in 1..MAX_COUNT }
    if(!valid) note("Completa proveedor, fecha válida, producto, presentación y precio positivo.")
    action("Guardar y comparar",valid && !busy) {
        val actor=me
        val batch=lines.map { Quote(vendor.trim(),it.item.trim(),it.unit.trim(),cents(it.price),dayText,ref.trim(),actor) }
        task {
            d.purchase(actor,batch)
            mode="Comparar"
            lines.clear()
            vendor=""
            raw=""
            ref=""
            search=""
            dayText=LocalDate.now().toString()
        }
    }
}

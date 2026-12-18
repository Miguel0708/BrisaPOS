package ni.brisa

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// A preview is a read-only snapshot, never a Sale or a supplier Quote.
internal data class EstimateLine(
    val id: Long,
    val sku: String,
    val name: String,
    val quantity: Int,
    val unit: Long,
    val discount: Int = 0,
) {
    val subtotal = discounted(unit, quantity, discount)
}

internal data class Estimate(
    val lines: List<EstimateLine>,
    val actor: String,
    val rate: Long,
    val created: Long = System.currentTimeMillis(),
) {
    val total = lines.fold(0L) { sum, row -> Math.addExact(sum, row.subtotal) }
    val units = lines.sumOf { it.quantity.toLong() }
    val dollars = if (rate in 10000L..99999999L) usd(total, rate).takeIf { it > 0 } else null

    fun current(products: List<Product>, cart: Map<Long, Int>, exchange: Long): Boolean {
        val indexed = products.associateBy { it.id }
        return rate == exchange &&
            cart.size == lines.size &&
            lines.all { row ->
                val p = indexed[row.id]
                p != null &&
                    !p.archived &&
                    p.stock >= row.quantity &&
                    cart[row.id] == row.quantity &&
                    p.price == row.unit &&
                    p.sku == row.sku &&
                    p.name == row.name
            }
    }
}

internal fun estimate(
    products: List<Product>,
    cart: Map<Long, Int>,
    actor: String,
    rate: Long,
    discounts: Map<Long, Int> = emptyMap(),
): Estimate {
    val indexed = products.associateBy { it.id }
    require(cart.isNotEmpty()) { "Agrega al menos un producto." }
    val lines =
        cart.map { (id, qty) ->
            val p = indexed[id]
            require(p != null && !p.archived && qty in 1..p.stock) {
                "Cambió el inventario. Revisa el carrito."
            }
            EstimateLine(id, p.sku, p.name, qty, p.price, discounts[id] ?: 0)
        }
    return Estimate(lines, actor, rate)
}

@Composable
internal fun Screen.estimatePanel() {
    val doc = remember {
        runCatching { estimate(products, cart.toMap(), me, rate, discounts.toMap()) }.getOrNull()
    }
    if (doc == null) {
        note("Revisa las cantidades y los productos disponibles antes de cotizar.", amber)
        action("Volver al carrito") { back() }
        return
    }
    val current = doc.current(items, cart, rate)
    panel(true) {
        note("TOTAL COTIZADO  ·  ${doc.units} uds.", mint)
        Text(money(doc.total), fontSize = 30.sp, fontWeight = FontWeight.Bold)
        doc.dollars?.let { note("${money(it,"USD")}  ·  US$ 1 = C$ ${rateText(doc.rate)}", mint) }
        note("Solo informativo. No registra ventas ni reserva existencias.", mint)
    }
    panel {
        invoiceHeader(remember { invoiceStyle(host) })
        HorizontalDivider()
        note("${date(doc.created)}  ·  ${doc.actor}")
        doc.lines.forEach { row ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(row.name, fontWeight = FontWeight.SemiBold)
                    if (row.discount > 0) note("Descuento " + percent(row.discount))
                    note("${row.quantity} × ${money(row.unit)}")
                }
                Text(money(row.subtotal), fontWeight = FontWeight.Bold)
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Total", fontWeight = FontWeight.Bold)
            Text(money(doc.total), fontWeight = FontWeight.Bold)
        }
    }
    if (current) PrintEstimate(doc)
    else
        note(
            "Cambió el catálogo, la cantidad o la tasa. Vuelve al carrito para cotizar de nuevo.",
            amber,
        )
    OutlinedButton({ back() }, Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
        Text("Editar carrito")
    }
    action("Pasar al cobro", current && !busy) { beginPayment() }
}

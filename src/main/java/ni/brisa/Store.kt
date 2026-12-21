package ni.brisa

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.math.RoundingMode
import java.security.*
import java.time.LocalDate
import java.util.Locale
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

@Entity
data class Account(
    @PrimaryKey val name: String,
    val admin: Boolean,
    val salt: ByteArray,
    val hash: ByteArray,
    val active: Boolean = true,
)

@Entity(indices = [Index(value = ["syncId"], unique = true)])
data class Product(
    val name: String,
    val category: String,
    val sku: String,
    val code: String,
    val cost: Long,
    val price: Long,
    val stock: Int,
    val minimum: Int,
    val archived: Boolean = false,
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(defaultValue = "''") val syncId: String = UUID.randomUUID().toString(),
)

@Entity
data class Movement(
    val product: Long,
    val delta: Int,
    val reason: String,
    val actor: String,
    val date: Long = System.currentTimeMillis(),
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
)

@Entity(indices = [Index(value = ["token"], unique = true)])
data class Sale(
    val token: String,
    val actor: String,
    val method: String,
    val total: Long,
    val received: Long,
    val detail: String,
    val date: Long = System.currentTimeMillis(),
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(defaultValue = "'NIO'") val currency: String = "NIO",
    @ColumnInfo(defaultValue = "0") val rate: Long = 0,
    @ColumnInfo(defaultValue = "0") val totalNio: Long = total,
    @ColumnInfo(defaultValue = "''") val client: String = "",
    @ColumnInfo(defaultValue = "0") val origin: Long = 0,
    @ColumnInfo(defaultValue = "''") val parts: String = "",
)

@Entity data class Exchange(@PrimaryKey val id: Int = 1, val rate: Long)

@Entity
data class Replica(
    @PrimaryKey val id: Int = 1,
    val device: String = UUID.randomUUID().toString(),
    val hub: String = "",
)

@Entity data class Mirror(@PrimaryKey val syncId: String, val state: String)

val MIGRATION_1_2 =
    object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE Product ADD COLUMN syncId TEXT NOT NULL DEFAULT ''")
            db.execSQL("UPDATE Product SET syncId = lower(hex(randomblob(16)))")
            db.execSQL("CREATE UNIQUE INDEX index_Product_syncId ON Product(syncId)")
            db.execSQL("ALTER TABLE Sale ADD COLUMN currency TEXT NOT NULL DEFAULT 'NIO'")
            db.execSQL("ALTER TABLE Sale ADD COLUMN rate INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE Sale ADD COLUMN totalNio INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE Sale SET totalNio=total")
            db.execSQL(
                "CREATE TABLE Exchange (id INTEGER NOT NULL PRIMARY KEY, rate INTEGER NOT NULL)"
            )
            db.execSQL(
                "CREATE TABLE Replica (id INTEGER NOT NULL PRIMARY KEY, device TEXT NOT NULL, hub TEXT NOT NULL)"
            )
            db.execSQL(
                "CREATE TABLE Mirror (syncId TEXT NOT NULL PRIMARY KEY, state TEXT NOT NULL)"
            )
        }
    }

fun money(n: Long, currency: String = "NIO") =
    (if (currency == "USD") "US$ " else "C$ ") +
        String.format(Locale.US, "%,.2f", n.toBigDecimal().movePointLeft(2))

// Rates use 4 decimal places. Round just once, on the ticket, never per item.
fun rateText(rate: Long) = rate.toBigDecimal().movePointLeft(4).toPlainString()

fun parseRate(text: String) =
    runCatching {
            val clean = text.trim().replace(',', '.')
            require(clean.matches(Regex("[0-9]{1,4}([.][0-9]{1,4})?")))
            clean.toBigDecimal().movePointRight(4).longValueExact()
        }
        .getOrDefault(0L)

fun usd(nio: Long, rate: Long): Long {
    require(rate in 10000L..99999999L) { "Configura el tipo de cambio en Ajustes" }
    return nio.toBigDecimal()
        .movePointRight(4)
        .divide(rate.toBigDecimal(), 0, RoundingMode.HALF_UP)
        .longValueExact()
}

fun nio(dollars: Long, rate: Long): Long =
    dollars
        .toBigDecimal()
        .multiply(rate.toBigDecimal())
        .movePointLeft(4)
        .setScale(0, RoundingMode.HALF_UP)
        .longValueExact()

val methods = listOf("Efectivo", "Tarjeta", "Transferencia")

internal fun digest(password: String, salt: ByteArray) =
    SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        .generateSecret(PBEKeySpec(password.toCharArray(), salt, 600000, 256))
        .encoded

@Database(
    entities =
        [
            Account::class,
            Product::class,
            Movement::class,
            Sale::class,
            Delivery::class,
            DayClose::class,
            Expense::class,
            Quote::class,
            Exchange::class,
            Replica::class,
            Mirror::class,
            Entry5::class,
            Wait5::class,
        ],
    version = 6,
    exportSchema = false,
)
abstract class Local : RoomDatabase() {
    abstract fun store(): Store
}

@Dao
abstract class Store {
    @Query("SELECT * FROM Entry5 ORDER BY at DESC,rowid DESC") abstract fun journal(): List<Entry5>

    @Insert abstract fun addEvent(row: Entry5)

    @Query("SELECT * FROM Wait5 WHERE actor=:actor ORDER BY at DESC")
    abstract fun waits(actor: String): List<Wait5>

    @Insert protected abstract fun addWait(row: Wait5)

    @Query("DELETE FROM Wait5 WHERE uid=:id AND actor=:actor")
    protected abstract fun dropWait(id: String, actor: String): Int

    @Query("SELECT * FROM Movement ORDER BY id DESC") abstract fun movements5(): List<Movement>

    @Transaction
    open fun hold(actor: String, row: Wait5) {
        permit(actor, false)
        require(actor == row.actor && row.label.isNotBlank() && row.contents().isNotEmpty())
        row.contents().forEach { (id, n, b) ->
            require(product(id)?.archived == false && n > 0 && b in 0..10000)
        }
        addWait(row)
    }

    @Transaction
    open fun discard(actor: String, id: String) {
        permit(actor, false)
        require(dropWait(id, actor) == 1) { "Venta en espera ya recuperada." }
    }

    @Transaction
    open fun shift(actor: String, key: String, opening: Boolean, value: Long, shown: ShiftTotals) {
        permit(actor, false)
        require(value in 0..MAX_COUNT && LocalDate.parse(key) <= LocalDate.now())
        editable(actor, key)
        val log = journal()
        val actual = shiftTotals(actor, key, sales(), expenses(), log)
        require(actual == shown) { "Cambió el saldo. Vuelve a revisar." }
        if (opening) {
            require(
                key == todayKey() &&
                    log.none { it.actor == actor && it.kind == "Apertura" && it.day == key }
            ) {
                "Ya se registró la apertura."
            }
            addEvent(Entry5("Apertura", actor, value, day = key))
        } else {
            require(waits(actor).isEmpty()) { "Resuelve tus ventas en espera antes de cerrar." }
            addEvent(
                Entry5(
                    "Corte",
                    actor,
                    value,
                    label = "Efectivo contado",
                    memo =
                        "Ventas ${money(actual.sales)} · Esperado ${money(actual.expected)} · Diferencia ${money(value-actual.expected)}",
                    day = key,
                )
            )
        }
    }

    @Transaction
    open fun debt(
        actor: String,
        kind: String,
        name: String,
        amount: Long,
        memo: String,
        uid: String,
    ) {
        permit(actor)
        require(
            kind in debtTypes && name.isNotBlank() && amount in 1..MAX_COUNT && uid.isNotBlank()
        )
        editable(actor, todayKey())
        addEvent(Entry5(kind, actor, amount, name.trim(), memo = memo.trim(), uid = uid))
    }

    @Transaction
    open fun settle(actor: String, uid: String, amount: Long, expected: Long, token: String) {
        permit(actor)
        editable(actor, todayKey())
        val log = journal()
        val row = log.single { it.uid == uid && it.kind in debtTypes }
        require(expected == log.balanceOf(row) && amount in 1..expected) {
            "Revisa el abono y el saldo pendiente."
        }
        addEvent(
            Entry5(
                if (row.kind == "Por cobrar") "Cobro" else "Pago",
                actor,
                amount,
                row.label,
                uid,
                uid = token,
            )
        )
    }

    @Transaction
    open fun expiry(actor: String, id: Long, date: String) {
        permit(actor)
        val p = requireNotNull(product(id))
        if (date.isNotEmpty()) LocalDate.parse(date)
        addEvent(Entry5("Vencimiento", actor, label = p.name, ref = p.syncId, memo = date))
    }

    @Transaction
    open fun physical(actor: String, rows: Map<Long, Pair<Int, Int>>) {
        permit(actor)
        require(rows.isNotEmpty())
        rows.forEach { (id, values) ->
            val p = requireNotNull(product(id))
            require(p.stock == values.first && !p.archived) {
                "Cambió ${p.name}. Repite el conteo de ese producto."
            }
            adjust(
                actor,
                id,
                "Corrección",
                values.second,
                "Conteo físico · Antes ${p.stock}, ahora ${values.second}",
            )
        }
    }

    @Query("DELETE FROM Account") abstract fun clearAccounts()

    @Transaction
    open fun replaceAccounts(list: List<Account>) {
        require(list.any { it.active && it.admin } && list.distinctBy { it.name }.size == list.size)
        clearAccounts()
        list.forEach { putAccount(it) }
    }

    @Query("SELECT * FROM Account ORDER BY name") abstract fun accounts(): List<Account>

    @Query("SELECT * FROM Account WHERE name=:name") abstract fun account(name: String): Account?

    @Query("SELECT * FROM Product ORDER BY name COLLATE NOCASE")
    abstract fun products(): List<Product>

    @Query("SELECT * FROM Product WHERE id=:id") abstract fun product(id: Long): Product?

    @Query("SELECT * FROM Movement WHERE product=:id ORDER BY id DESC")
    abstract fun history(id: Long): List<Movement>

    @Query("SELECT * FROM Expense ORDER BY id DESC") abstract fun expenses(): List<Expense>

    @Query("SELECT * FROM Quote ORDER BY day DESC,id DESC") abstract fun quotes(): List<Quote>

    @Insert protected abstract fun addExpense(e: Expense)

    @Insert protected abstract fun addQuotes(q: List<Quote>)

    @Transaction
    open fun spend(e: Expense) {
        permit(e.actor)
        require(e.id == 0L && e.category in categories && e.amount in 1..MAX_COUNT)
        require(!java.time.LocalDate.parse(e.day).isAfter(java.time.LocalDate.now()))
        editable(e.actor, e.day)
        require(expenses().filter { it.day == e.day }.sumOf { it.amount } <= MAX_COUNT - e.amount)
        addExpense(e)
    }

    @Transaction
    open fun purchase(actor: String, lines: List<Quote>) {
        permit(actor)
        require(lines.isNotEmpty())
        lines.forEach {
            require(
                it.id == 0L &&
                    it.actor == actor &&
                    it.vendor.isNotBlank() &&
                    it.unit.isNotBlank() &&
                    it.item.isNotBlank() &&
                    it.price in 1..MAX_COUNT
            )
            require(!java.time.LocalDate.parse(it.day).isAfter(java.time.LocalDate.now()))
        }
        addQuotes(lines)
    }

    @Query("SELECT * FROM DayClose ORDER BY day DESC") abstract fun closures(): List<DayClose>

    @Query("SELECT * FROM DayClose WHERE day=:day") abstract fun closed(day: String): DayClose?

    @Insert protected abstract fun insertClose(entry: DayClose)

    @Transaction
    open fun closeDay(actor: String, day: String, ids: List<Long>, amounts: List<Long>) {
        permit(actor)
        require(!java.time.LocalDate.parse(day).isAfter(java.time.LocalDate.now()))
        require(closed(day) == null) { "El día ya está cerrado" }
        val rows = sales().filter { stamp(it.date).toLocalDate().toString() == day }
        require(rows.map { it.id } == ids) { "Las ventas cambiaron. Revisa el resumen." }
        require(amounts.size == 6 && amounts.all { it in 0..MAX_COUNT })
        require(
            amounts.last() <=
                rows.filter { it.method == "Tarjeta" }.sumOf { it.totalNio }.coerceAtLeast(0)
        )
        val log = journal().daily(day)
        val adjustment = log.cashFlow() - rows.sumOf { it.byMethod(CREDIT) }
        insertClose(
            reconcile(actor, day, rows, amounts)
                .copy(
                    spent = expenses().filter { it.day == day }.sumOf { it.amount },
                    adjustment = adjustment,
                )
        )
    }

    @Query("SELECT * FROM Sale ORDER BY id DESC") abstract fun sales(): List<Sale>

    @Query("SELECT * FROM Sale WHERE token=:token") abstract fun receipt(token: String): Sale?

    @Insert(onConflict = OnConflictStrategy.REPLACE) protected abstract fun putAccount(a: Account)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract fun putProduct(p: Product): Long

    @Insert protected abstract fun record(m: Movement)

    @Insert protected abstract fun issue(s: Sale): Long

    @Query("SELECT * FROM Replica WHERE id=1") abstract fun replica(): Replica?

    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract fun saveReplica(value: Replica)

    @Query("SELECT * FROM Mirror") abstract fun mirrors(): List<Mirror>

    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract fun saveMirrors(values: List<Mirror>)

    @Query("SELECT rate FROM Exchange WHERE id=1") abstract fun exchange(): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract fun putExchange(value: Exchange)

    @Transaction
    open fun setRate(actor: String, rate: Long) {
        permit(actor)
        require(rate in 10000L..99999999L) {
            "Usa entre 1 y 9999.9999 C$ por dólar, con hasta 4 decimales"
        }
        putExchange(Exchange(rate = rate))
        audit(actor, "Tipo de cambio · " + rateText(rate))
    }

    @Query(
        """SELECT EXISTS(SELECT 1 FROM Product WHERE id != :skip AND (
        sku=:sku COLLATE NOCASE OR code=:sku COLLATE NOCASE OR
        (:code != '' AND (sku=:code COLLATE NOCASE OR code=:code COLLATE NOCASE))))"""
    )
    protected abstract fun duplicate(skip: Long, sku: String, code: String): Boolean

    // Called by the validated inventory merge inside a Room transaction.
    fun importPeer(p: Product, previous: Product?, source: String) {
        val id = putProduct(p)
        productChange(source, p, previous)
        val delta = p.stock - (previous?.stock ?: 0)
        if (previous == null || delta != 0)
            record(Movement(id, delta, "Inventario compartido", source))
    }

    fun permit(actor: String, admin: Boolean = true) {
        val a = account(actor)
        require(a != null && a.active && (!admin || a.admin)) { "Acceso denegado" }
    }

    fun login(name: String, password: String): Account {
        val a = account(name.trim().lowercase())
        require(a != null && a.active && MessageDigest.isEqual(a.hash, digest(password, a.salt))) {
            "Credenciales incorrectas o cuenta inactiva"
        }
        return a
    }

    @Transaction
    open fun saveUser(
        actor: String?,
        input: String,
        password: String,
        admin: Boolean,
        reset: Boolean = false,
    ) {
        if (actor == null) require(accounts().isEmpty() && admin) { "Ya existe un administrador" }
        else permit(actor)
        val name = input.trim().lowercase()
        require(name.isNotBlank() && password.length >= 8 && password.isNotBlank()) {
            "Escribe un usuario y una contraseña de al menos 8 caracteres"
        }
        val old = account(name)
        require(reset == (old != null)) { "Verifica el usuario, puede estar registrado" }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        putAccount(
            Account(name, old?.admin ?: admin, salt, digest(password, salt), old?.active ?: true)
        )
        audit(
            actor ?: name,
            (if (reset) "Restableció contraseña · " else "Crear usuario · ") + name,
        )
    }

    @Transaction
    open fun toggle(actor: String, name: String) {
        permit(actor)
        require(actor != name) { "No puedes desactivar tu cuenta" }
        val a = account(name)!!
        putAccount(a.copy(active = !a.active))
        audit(actor, (if (a.active) "Desactivar · " else "Activar · ") + name)
    }

    @Transaction
    open fun save(actor: String, p: Product) {
        permit(actor)
        val old = product(p.id)
        require(p.name.isNotBlank() && p.category.isNotBlank() && p.sku.isNotBlank()) {
            "Completa nombre, categoría y SKU"
        }
        require(
            p.price in 1..999999999L &&
                p.cost in 0..999999999L &&
                p.stock in 0..999999 &&
                p.minimum in 0..999999
        ) {
            "Revisa precios y cantidades"
        }
        require(old?.stock == p.stock || p.id == 0L) { "Usa Ajustar para cambiar existencias" }
        require(old == null && p.id == 0L || old?.syncId == p.syncId) {
            "Revisa el producto antes de guardar"
        }
        require(!duplicate(p.id, p.sku, p.code)) { "SKU o código ya registrado" }
        val id = putProduct(p)
        productChange(actor, p, old)
        if (old == null) record(Movement(id, p.stock, "Inventario inicial", actor))
    }

    @Transaction
    open fun adjust(actor: String, id: Long, type: String, n: Int, reason: String) {
        permit(actor)
        val p = product(id)!!
        require(
            !p.archived && reason.isNotBlank() && n in 0..999999 && (n > 0 || type == "Corrección")
        ) {
            "Revisa el motivo y la cantidad"
        }
        val delta =
            when (type) {
                "Entrada" -> n
                "Salida" -> -n
                "Corrección" -> n - p.stock
                else -> error("Tipo incorrecto")
            }
        require(p.stock + delta in 0..999999) { "Existencias fuera de rango" }
        putProduct(p.copy(stock = p.stock + delta))
        record(Movement(id, delta, "$type · $reason", actor))
    }

    @Transaction
    open fun charge(
        actor: String,
        token: String,
        cart: Map<Long, Int>,
        method: String,
        cash: Long,
        expected: Long,
        currency: String = "NIO",
        rate: Long = 0L,
        discounts: Map<Long, Int> = emptyMap(),
        customer: String = "",
    ): Sale {
        permit(actor, false)
        receipt(token)?.let {
            return it
        }
        require(cart.isNotEmpty() && method in paymentTypes) { "Revisa el carrito" }
        require(customer.length <= 120 && customer.none { it.isISOControl() })
        require(discounts.keys.all { it in cart }) { "Revisa los descuentos" }
        var total = 0L
        val lines =
            cart.map { (id, n) ->
                val p = product(id)!!
                require(!p.archived && n in 1..p.stock) {
                    "Sin existencias suficientes de ${p.name}"
                }
                val row = Part(p.id, p.syncId, p.name, n, p.price, p.cost, discounts[id] ?: 0)
                total = Math.addExact(total, row.net)
                row
            }
        require(total == expected) { "El precio cambió. Revisa el carrito" }
        require(currency == "NIO" || currency == "USD") { "Moneda inválida" }
        val inUsd = currency == "USD"
        if (inUsd)
            require(rate > 0 && exchange() == rate) { "Revisa el tipo de cambio antes de cobrar" }
        val due = if (inUsd) usd(total, rate) else total
        require(due > 0) { "El monto es menor de un centavo" }
        require(!inUsd || method in methods) { "Crédito y pago mixto se registran en córdobas." }
        val received =
            when (method) {
                MIXED ->
                    cash.also {
                        require(it in 1 until due) { "Indica la parte exacta en efectivo." }
                    }
                CREDIT ->
                    0L.also {
                        require(customer.isNotBlank()) { "Escribe el nombre para el crédito." }
                    }
                "Efectivo" -> cash.also { require(it >= due) { "Efectivo insuficiente" } }
                else -> due
            }
        val local = if (inUsd) nio(due, rate) else total
        val detail =
            lines.joinToString("\n") { it.label() } +
                if (inUsd) "\nSubtotal · ${money(total)}" else ""
        val s =
            Sale(
                token,
                actor,
                method,
                due,
                received,
                detail,
                currency = currency,
                rate = if (inUsd) rate else 0L,
                totalNio = local,
                client = customer.trim().replace(Regex("""\s+"""), " "),
                parts = packParts(allocate(lines, due, local)),
            )
        editable(actor, s.dayOf().toString())
        val number = issue(s)
        if (method == CREDIT)
            addEvent(
                Entry5(
                    "Por cobrar",
                    actor,
                    local,
                    s.client,
                    token,
                    "Factura #$number",
                    s.dayOf().toString(),
                    s.date,
                )
            )
        waits(actor).find { it.uid == token }?.let { discard(actor, it.uid) }
        cart.forEach { (id, n) ->
            val p = product(id)!!
            putProduct(p.copy(stock = p.stock - n))
            record(Movement(id, -n, "Venta #$number", actor))
        }
        return s.copy(id = number)
    }

    @Query("SELECT * FROM Sale WHERE id=:number") abstract fun byNumber(number: Long): Sale?

    @Query("SELECT * FROM Sale WHERE origin=:number") abstract fun refunds(number: Long): List<Sale>

    @Query("SELECT * FROM Movement WHERE reason=:label AND delta<0 ORDER BY id")
    abstract fun soldItems(label: String): List<Movement>

    @Query("SELECT * FROM Delivery ORDER BY at DESC") abstract fun deliveries(): List<Delivery>

    @Query("SELECT * FROM Delivery WHERE token=:token")
    abstract fun delivery(token: String): Delivery?

    @Insert protected abstract fun addDelivery(batch: Delivery)

    fun originalRows(s: Sale): List<Part> {
        if (s.parts.isNotEmpty()) return unpackParts(s.parts)
        // 4.1 stored a formatted receipt and movements in matching insertion order.
        val moves = soldItems("Venta #${s.id}")
        val text = s.detail.lines().filterNot { it.startsWith("Subtotal · ") }
        if (
            moves.isEmpty() ||
                moves.size != text.size ||
                moves.distinctBy { it.product }.size != moves.size
        )
            return emptyList()
        val rows =
            moves.mapIndexed { i, m ->
                val p = product(m.product) ?: return emptyList()
                val n = -m.delta
                if (!text[i].startsWith("$n × ")) return emptyList()
                val value = text[i].substringAfterLast(" c/u = C$ ", "").replace(",", "")
                val amount =
                    if (value.isEmpty() && moves.size == 1 && s.currency == "NIO") s.total
                    else cents(value)
                if (amount <= 0 || amount % n != 0L) return emptyList()
                Part(p.id, p.syncId, p.name, n, amount / n, -1)
            }
        val sum = rows.sumOf { it.net }
        return if ((if (s.currency == "USD") usd(sum, s.rate) else sum) == s.total)
            allocate(rows, s.total, s.totalNio)
        else emptyList()
    }

    @Transaction
    open fun refund(
        actor: String,
        token: String,
        number: Long,
        productId: Long,
        qty: Int,
        previous: Int,
        reason: String,
    ): Sale {
        permit(actor)
        receipt(token)?.let {
            require(it.origin == number)
            return it
        }
        val sale = requireNotNull(byNumber(number))
        require(!sale.returned() && reason.isNotBlank() && reason.length <= 120) {
            "Indica el motivo."
        }
        val row =
            requireNotNull(originalRows(sale).singleOrNull { it.product == productId }) {
                "No se pudo identificar la partida original."
            }
        val already =
            refunds(number)
                .flatMap { unpackParts(it.parts) }
                .filter { it.product == productId }
                .sumOf { it.qty }
        require(already == previous) { "Las devoluciones cambiaron. Revisa la factura." }
        val portion = row.portion(already, qty)
        val p = requireNotNull(product(productId))
        require(p.syncId == row.key && p.stock.toLong() + qty <= 999999L) {
            "Revisa las existencias."
        }
        val debt =
            if (sale.method == CREDIT)
                journal().single { it.kind == "Por cobrar" && it.ref == sale.token }
            else null
        val offset = if (debt == null) 0L else minOf(portion.local, journal().balanceOf(debt))
        val cashBack =
            when (sale.method) {
                MIXED -> minOf(portion.local, sale.received + refunds(number).sumOf { it.received })
                CREDIT -> portion.local - offset
                else -> 0L
            }
        val ret =
            Sale(
                token,
                actor,
                sale.method,
                -portion.paid,
                -cashBack,
                "Devolución de factura #$number\n${portion.qty} × ${row.name}\nMotivo · ${reason.trim()}",
                currency = sale.currency,
                rate = sale.rate,
                totalNio = -portion.local,
                client = sale.client,
                origin = number,
                parts = packParts(listOf(portion)),
            )
        editable(actor, ret.dayOf().toString())
        if (offset > 0)
            addEvent(
                Entry5(
                    "Nota de crédito",
                    actor,
                    offset,
                    sale.client,
                    debt!!.uid,
                    "Devolución #$number",
                    ret.dayOf().toString(),
                )
            )
        val id = issue(ret)
        putProduct(p.copy(stock = p.stock + qty))
        record(Movement(productId, qty, "Devolución #$id · Venta #$number · $reason", actor))
        return ret.copy(id = id)
    }

    @Transaction
    open fun receive(
        actor: String,
        token: String,
        vendor: String,
        ref: String,
        lines: List<Intake>,
    ) {
        permit(actor)
        if (delivery(token) != null) return
        require(vendor.isNotBlank() && lines.isNotEmpty()) { "Revisa el proveedor y las partidas." }
        if (ref.isNotBlank())
            require(
                deliveries().none {
                    canonical(it.vendor) == canonical(vendor) && canonical(it.ref) == canonical(ref)
                }
            ) {
                "Ya se recibió esa factura de este proveedor."
            }
        require(lines.distinctBy { it.product.sku.trim().lowercase() }.size == lines.size) {
            "Agrupa las cantidades del mismo producto."
        }
        val now = System.currentTimeMillis()
        val parts =
            lines.map { (p, q, cost) ->
                require(q in 1..999999 && cost in 1L..999999999L && !p.archived) {
                    "Revisa cantidades y costos."
                }
                val id =
                    if (p.id == 0L) {
                        save(actor, p.copy(cost = cost, stock = 0))
                        requireNotNull(productByKey(p.syncId)).id
                    } else {
                        require(product(p.id) == p) { "Cambió ${p.name}. Selecciónalo de nuevo." }
                        p.id
                    }
                require(p.stock.toLong() + q <= 999999) { "Demasiadas unidades de ${p.name}." }
                val stored = requireNotNull(product(id))
                productChange(actor, stored.copy(cost = cost), stored)
                putProduct(stored.copy(cost = cost, stock = stored.stock + q))
                record(Movement(id, q, "Recepción · $vendor · $ref", actor, now))
                Part(id, p.syncId, p.name, q, cost, cost)
            }
        require(parts.fold(0L) { a, r -> Math.addExact(a, r.net) } <= MAX_COUNT)
        addQuotes(
            parts.map {
                Quote(
                    vendor.trim(),
                    it.name,
                    "unidad",
                    it.cost,
                    stamp(now).toLocalDate().toString(),
                    ref.trim(),
                    actor,
                )
            }
        )
        addDelivery(Delivery(token, actor, vendor.trim(), ref.trim(), packParts(parts), now))
    }

    @Query("SELECT * FROM Product WHERE syncId=:key")
    abstract fun productByKey(key: String): Product?
}

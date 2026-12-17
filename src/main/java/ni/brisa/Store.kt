package ni.brisa

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.math.RoundingMode
import java.security.*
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
            DayClose::class, Expense::class, Quote::class,
            Exchange::class,
            Replica::class,
            Mirror::class,
        ],
    version = 4,
    exportSchema = false,
)
abstract class Local : RoomDatabase() {
    abstract fun store(): Store
}

@Dao
abstract class Store {
    @Query("DELETE FROM Account") abstract fun clearAccounts()
    @Transaction open fun replaceAccounts(list:List<Account>) {
        require(list.any { it.active && it.admin } && list.distinctBy { it.name }.size==list.size)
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

    @Query("SELECT * FROM Expense ORDER BY id DESC") abstract fun expenses():List<Expense>
    @Query("SELECT * FROM Quote ORDER BY day DESC,id DESC") abstract fun quotes():List<Quote>
    @Insert protected abstract fun addExpense(e:Expense)
    @Insert protected abstract fun addQuotes(q:List<Quote>)

    @Transaction
    open fun spend(e:Expense) {
        permit(e.actor)
        require(e.id==0L && e.category in categories && e.amount in 1..MAX_COUNT)
        require(!java.time.LocalDate.parse(e.day).isAfter(java.time.LocalDate.now()))
        require(closed(e.day)==null) { "Día cerrado" }
        require(expenses().filter { it.day==e.day }.sumOf { it.amount } <= MAX_COUNT-e.amount)
        addExpense(e)
    }

    @Transaction
    open fun purchase(actor:String, lines:List<Quote>) {
        permit(actor)
        require(lines.isNotEmpty())
        lines.forEach {
            require(it.id==0L && it.actor==actor && it.vendor.isNotBlank() && it.unit.isNotBlank()
                && it.item.isNotBlank() && it.price in 1..MAX_COUNT)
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
        require(amounts.last() <= rows.filter { it.method == "Tarjeta" }.sumOf { it.totalNio })
        insertClose(reconcile(actor, day, rows, amounts).copy(spent=expenses().filter { it.day==day }.sumOf { it.amount }))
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
    }

    @Transaction
    open fun toggle(actor: String, name: String) {
        permit(actor)
        require(actor != name) { "No puedes desactivar tu cuenta" }
        val a = account(name)!!
        putAccount(a.copy(active = !a.active))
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
    ): Sale {
        permit(actor, false)
        receipt(token)?.let {
            return it
        }
        require(cart.isNotEmpty() && method in methods) { "Revisa el carrito" }
        var total = 0L
        val lines =
            cart.map { (id, n) ->
                val p = product(id)!!
                require(!p.archived && n in 1..p.stock) {
                    "Sin existencias suficientes de ${p.name}"
                }
                total = Math.addExact(total, p.price * n)
                "$n × ${p.name} [${p.sku}] · ${money(p.price)} c/u = ${money(p.price*n)}"
            }
        require(total == expected) { "El precio cambió. Revisa el carrito" }
        require(currency == "NIO" || currency == "USD") { "Moneda inválida" }
        val inUsd = currency == "USD"
        if (inUsd)
            require(rate > 0 && exchange() == rate) { "Revisa el tipo de cambio antes de cobrar" }
        val due = if (inUsd) usd(total, rate) else total
        require(due > 0) { "El monto es menor de un centavo" }
        val received = if (method == methods.first()) cash else due
        require(received >= due) { "Efectivo insuficiente" }
        val detail = lines.joinToString("\n") + if (inUsd) "\nSubtotal · ${money(total)}" else ""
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
                totalNio = if (inUsd) nio(due, rate) else total,
            )
        require(closed(stamp(s.date).toLocalDate().toString()) == null) {
            "La caja de hoy está cerrada. Podrás vender mañana."
        }
        val number = issue(s)
        cart.forEach { (id, n) ->
            val p = product(id)!!
            putProduct(p.copy(stock = p.stock - n))
            record(Movement(id, -n, "Venta #$number", actor))
        }
        return s.copy(id = number)
    }
}

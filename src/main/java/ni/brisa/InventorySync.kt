package ni.brisa

import java.util.UUID
import java.util.concurrent.Callable
import org.json.JSONArray
import org.json.JSONObject

data class CloudFile(val bytes: ByteArray, val etag: String)

interface CloudTransport {
    fun read(): CloudFile?

    fun write(bytes: ByteArray, etag: String?): Boolean
}

enum class SyncMode {
    CREATE,
    JOIN,
    AUTO,
}

// PN-counter per product. Each device writes only its own pair of monotonically
// increasing counters. Retries, lost acknowledgements and concurrent offline sales
// converge by component-wise max, even when the device clocks disagree.
internal data class Count(val added: Long = 0, val removed: Long = 0) {
    fun move(delta: Long) = Count(added + maxOf(0L, delta), removed + maxOf(0L, -delta))

    fun union(other: Count) = Count(maxOf(added, other.added), maxOf(removed, other.removed))
}

private val safeId = Regex("[a-f0-9-]{32,36}")

internal data class Record(
    val fields: Product,
    val revision: Long,
    val editor: String,
    val counts: Map<String, Count>,
) {
    val stock: Int
        get() {
            val n = counts.values.sumOf { it.added - it.removed }
            require(n in -99999999L..99999999L) { "Saldo fuera de rango en ${fields.sku}" }
            return n.toInt()
        }

    fun local(p: Product, device: String): Record {
        val metadata = p.copy(id = 0, stock = 0)
        val changed = fields != metadata
        val delta = p.stock.toLong() - stock
        val updated =
            if (delta == 0L) counts
            else counts + (device to (counts[device] ?: Count()).move(delta))
        return Record(
            metadata,
            if (changed) revision + 1 else revision,
            if (changed) device else editor,
            updated,
        )
    }

    fun merge(remote: Record): Record {
        // A Lamport revision and a stable device ID resolve simultaneous metadata edits.
        // Stock is always merged independently of prices and descriptions.
        val winner =
            if (
                revision > remote.revision || revision == remote.revision && editor >= remote.editor
            )
                this
            else remote
        val combined = counts.toMutableMap()
        remote.counts.forEach { (k, v) -> combined[k] = combined[k]?.union(v) ?: v }
        return winner.copy(counts = combined)
    }

    fun json(): JSONArray {
        val entries = JSONArray()
        for ((device, c) in counts.toSortedMap()) entries.put(
            JSONArray().put(device).put(c.added).put(c.removed)
        )
        return with(fields) {
            JSONArray()
                .put(syncId)
                .put(name)
                .put(category)
                .put(sku)
                .put(code)
                .put(cost)
                .put(price)
                .put(minimum)
                .put(archived)
                .put(revision)
                .put(editor)
                .put(entries)
        }
    }

    companion object {
        fun parse(a: JSONArray): Record {
            val p =
                Product(
                    a.getString(1),
                    a.getString(2),
                    a.getString(3),
                    a.getString(4),
                    a.getLong(5),
                    a.getLong(6),
                    0,
                    a.getInt(7),
                    a.getBoolean(8),
                    syncId = a.getString(0),
                )
            require(
                p.syncId.matches(safeId) &&
                    p.name.isNotBlank() &&
                    p.category.isNotBlank() &&
                    p.sku.isNotBlank() &&
                    listOf(p.name, p.category, p.sku, p.code).all { it.length <= 500 } &&
                    p.price in 1..999999999L &&
                    p.cost in 0..999999999L &&
                    p.minimum in 0..999999
            )
            val entries = a.getJSONArray(11)
            require(entries.length() <= 1000)
            val counts = mutableMapOf<String, Count>()
            for (i in 0 until entries.length()) {
                val v = entries.getJSONArray(i)
                val key = v.getString(0)
                val c = Count(v.getLong(1), v.getLong(2))
                require(
                    key.matches(safeId) &&
                        c.added in 0..1000000000000L &&
                        c.removed in 0..1000000000000L
                )
                require(counts.put(key, c) == null)
            }
            val revision = a.getLong(9)
            val editor = a.getString(10)
            require(revision in 1..1000000000000L && editor.matches(safeId))
            return Record(p, revision, editor, counts)
        }
    }
}

internal interface BusinessCloud : CloudTransport {
    fun received(events: Map<String, String>)
}

internal data class SharedBook(
    val hub: String,
    val items: Map<String, Record>,
    val events: Map<String, String> = emptyMap(),
) {
    fun bytes(): ByteArray {
        val list = JSONArray()
        for (item in items.toSortedMap().values) list.put(item.json())
        return JSONObject()
            .put("v", 2)
            .put("hub", hub)
            .put("items", list)
            .put("events", JSONObject(events))
            .toString()
            .toByteArray()
    }

    companion object {
        fun parse(bytes: ByteArray): SharedBook =
            try {
                val obj = JSONObject(bytes.toString(Charsets.UTF_8))
                val hub = obj.getString("hub")
                require(obj.getInt("v") == 2 && hub.matches(safeId))
                val list = obj.getJSONArray("items")
                val items = mutableMapOf<String, Record>()
                for (i in 0 until list.length()) {
                    val record = Record.parse(list.getJSONArray(i))
                    require(items.put(record.fields.syncId, record) == null)
                }
                val events = obj.optJSONObject("events") ?: JSONObject()
                SharedBook(
                    hub,
                    items,
                    events.keys().asSequence().associateWith { events.getString(it) },
                )
            } catch (e: Exception) {
                throw IllegalArgumentException(
                    "Archivo de inventario incompatible o dañado. No se reemplazó."
                )
            }
    }
}

class InventorySync(private val db: Local, private val transport: CloudTransport) {
    private val dao = db.store()

    // Read, decrypt and compare without importing records or modifying WebDAV.
    fun inspect(actor: String): String {
        dao.permit(actor)
        val remote =
            SharedBook.parse(
                requireNotNull(transport.read()) { "No se encontró la base de Brisa en Drive." }
                    .bytes
            )
        return db.runInTransaction(
            Callable {
                dao.permit(actor)
                require(dao.replica()?.hub == remote.hub) {
                    "El archivo corresponde a otro inventario."
                }
                val local = dao.products().associateBy { it.syncId }
                val different =
                    (local.keys + remote.items.keys).count { id ->
                        val r = remote.items[id]
                        r == null ||
                            local[id]?.copy(id = 0) != r.fields.copy(id = 0, stock = r.stock)
                    }
                "Lectura correcta · ${remote.items.size} productos en la nube. " +
                    if (different == 0) "El catálogo coincide."
                    else "Productos con diferencias pendientes: $different."
            }
        )
    }

    internal fun inventoryCopy(actor: String, input: SharedBook?): SharedBook =
        db.runInTransaction(
            Callable {
                dao.permit(actor)
                val hub = dao.replica()?.hub.orEmpty()
                require(hub.isNotEmpty() && (input == null || input.hub == hub)) {
                    "La copia no pertenece a este negocio."
                }
                require(transport === FolderFile && input?.events.isNullOrEmpty())
                combine(actor, SyncMode.AUTO, input)
            }
        )

    // Read-only on Drive. Keep unsent device deltas in the mirrors until the next upload.
    fun download(actor: String): Boolean {
        dao.permit(actor)
        val remote =
            SharedBook.parse(
                requireNotNull(transport.read()) { "Falta el inventario en Drive." }.bytes
            )
        val local =
            db.runInTransaction(
                Callable {
                    dao.permit(actor)
                    combine(actor, SyncMode.AUTO, remote)
                }
            )
        if (transport is BusinessCloud)
            transport.received(
                remote.events.filterKeys { !it.startsWith(dao.replica()!!.device + "/") }
            )
        return local != remote
    }

    fun run(actor: String, mode: SyncMode = SyncMode.AUTO) {
        dao.permit(actor, mode != SyncMode.AUTO)
        repeat(4) {
            val file = transport.read()
            require(file != null || mode == SyncMode.CREATE) {
                "No hay inventario en esa carpeta. Comprueba la ruta o créalo desde el primer teléfono."
            }
            require(file == null || mode != SyncMode.CREATE) {
                "Ya existe un inventario. Elige Unirme para conectarte."
            }
            val remote = file?.let { SharedBook.parse(it.bytes) }
            val local = db.runInTransaction(Callable { combine(actor, mode, remote) })
            if (transport is BusinessCloud)
                transport.received(
                    local.events.filterKeys { !it.startsWith(dao.replica()!!.device + "/") }
                )
            if (local == remote) return
            try {
                if (transport.write(local.bytes(), file?.etag)) return
            } catch (e: UnconfirmedWrite) {
                // Never replay a PUT blindly. Re-read even when the server lost the reply.
                val confirmed =
                    try {
                        transport.read()
                    } catch (_: IllegalArgumentException) {
                        throw e
                    }
                if (confirmed != null && SharedBook.parse(confirmed.bytes) == local) return
                if (mode == SyncMode.CREATE || it > 0) throw e
            }
            // If the server changed before our conditional PUT, re-read and merge.
        }
        throw IllegalArgumentException(
            "Otro teléfono sigue actualizando el inventario. Reintenta en unos segundos."
        )
    }

    internal fun bootstrap(actor: String, book: SharedBook) {
        combine(actor, SyncMode.JOIN, book)
    }

    private fun combine(actor: String, mode: SyncMode, remote: SharedBook?): SharedBook {
        dao.permit(actor, mode != SyncMode.AUTO)
        val replica = dao.replica() ?: Replica()
        val device = replica.device
        val current = dao.products().associateBy { it.syncId }
        if (mode == SyncMode.AUTO)
            require(replica.hub.isNotEmpty()) { "Conecta primero el inventario" }
        if (remote != null) {
            require(replica.hub.isEmpty() || replica.hub == remote.hub) {
                "La carpeta corresponde a otro negocio. No se mezclaron los inventarios."
            }
            require(replica.hub.isNotEmpty() || current.isEmpty()) {
                "Para unirte por primera vez usa un teléfono con el catálogo vacío. Conserva tus datos locales."
            }
        }
        val hub = remote?.hub ?: replica.hub.ifEmpty { UUID.randomUUID().toString() }
        val before = dao.mirrors().associateBy { it.syncId }
        val joined = remote?.items?.toMutableMap() ?: mutableMapOf()
        for ((key, p) in current) {
            val previous =
                before[key]?.let { Record.parse(JSONArray(it.state)) }
                    ?: Record(p.copy(stock = 0, id = 0), 1, device, emptyMap())
            val local = previous.local(p, device)
            joined[key] = joined[key]?.let { local.merge(it) } ?: local
        }
        val identifiers = mutableSetOf<String>()
        val changes = mutableListOf<Mirror>()
        for ((key, item) in joined) {
            val old = current[key]
            val p = item.fields.copy(id = old?.id ?: 0L, stock = item.stock)
            for (value in setOf(p.sku.lowercase(), p.code.lowercase()).filter { it.isNotEmpty() }) {
                require(identifiers.add(value)) {
                    "SKU o código duplicado: $value. Cambia el código del producto local antes de sincronizar."
                }
            }
            if (old != p) dao.importPeer(p, old, "Nube · " + item.editor.take(6))
            val state = item.json().toString()
            if (before[key]?.state != state) changes.add(Mirror(key, state))
        }
        if (changes.isNotEmpty()) dao.saveMirrors(changes)
        if (replica.hub != hub) dao.saveReplica(replica.copy(hub = hub))
        val events = remote?.events?.toMutableMap() ?: mutableMapOf()
        if (transport is BusinessCloud) {
            for ((key, value) in ledger(dao, device)) {
                val prev = events.put(key, value)
                require(prev == null || prev == value) {
                    "Movimiento duplicado con datos diferentes."
                }
            }
        }
        return SharedBook(hub, joined, events)
    }
}

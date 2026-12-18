package ni.brisa
import okhttp3.ResponseBody.Companion.toResponseBody

import androidx.room.Room
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncTest {
    private fun shop(): Local {
        val app = RuntimeEnvironment.getApplication()
        val db =
            Room.inMemoryDatabaseBuilder(app, Local::class.java).allowMainThreadQueries().build()
        db.store().saveUser(null, "dueña", "cafeypan", true)
        return db
    }

    private class Bucket : CloudTransport {
        var data: CloudFile? = null
        var writes = 0
        var next: (() -> Unit)? = null
        var lost = false

        override fun read() = data

        override fun write(bytes: ByteArray, etag: String?): Boolean {
            val callback = next
            next = null
            callback?.invoke()
            if (etag != data?.etag) return false
            data = CloudFile(bytes, (++writes).toString())
            if (lost) {
                lost = false
                error("Se perdió la respuesta")
            }
            return true
        }
    }

    @Test
    fun twoPhones() {
        val first = shop()
        val other = shop()
        val a = first.store()
        val b = other.store()
        val storage = Bucket()
        val source = InventorySync(first, storage)
        val peer = InventorySync(other, storage)
        val owner = "dueña"
        a.save(owner, Product("Galleta", "Dulces", "G1", "00111", 600, 1250, 10, 2))
        source.run(owner, SyncMode.CREATE)
        b.saveUser(owner, "caja", "12345678", false)
        check(runCatching { peer.run("caja", SyncMode.JOIN) }.isFailure)
        check(runCatching { peer.run(owner, SyncMode.CREATE) }.isFailure)
        peer.run(owner, SyncMode.JOIN)
        check(a.products() == b.products())
        a.adjust(owner, 1, "Entrada", 3, "Recibido")
        b.charge("caja", "b1", mapOf(1L to 4), "Tarjeta", 0, 5000)
        // A different device writes between the read and conditional write.
        storage.next = { peer.run("caja") }
        source.run(owner)
        peer.run(owner)
        check(a.product(1)!!.stock == 9 && a.products() == b.products())
        check(a.sales().isEmpty() && b.sales().size == 1)
        val writes = storage.writes
        peer.run(owner)
        source.run(owner)
        check(storage.writes == writes)
        b.adjust(owner, 1, "Salida", 2, "Pérdida")
        storage.lost = true
        check(runCatching { peer.run(owner) }.isFailure)
        peer.run(owner)
        source.run(owner)
        check(a.product(1)!!.stock == 7 && b.product(1)!!.stock == 7)
        a.save(owner, a.product(1)!!.copy(price = 2000, archived = true))
        source.run(owner)
        peer.run(owner)
        check(b.product(1)!!.price == 2000L && b.product(1)!!.archived)
        check(!storage.data!!.bytes.decodeToString().contains("dueña"))
        check(!storage.data!!.bytes.decodeToString().contains("Tarjeta"))
        first.close()
        other.close()
    }

    @Test
    fun offlineConflictAndRecount() {
        val first = shop()
        val other = shop()
        val a = first.store()
        val b = other.store()
        val storage = Bucket()
        val source = InventorySync(first, storage)
        val peer = InventorySync(other, storage)
        val owner = "dueña"
        a.save(owner, Product("Galleta", "Dulces", "G1", "00111", 600, 1250, 1, 2))
        source.run(owner, SyncMode.CREATE)
        peer.run(owner, SyncMode.JOIN)
        for (d in listOf(a, b)) d.charge(owner, "local", mapOf(1L to 1), "Tarjeta", 0, 1250)
        source.run(owner)
        peer.run(owner)
        source.run(owner)
        check(a.product(1)!!.stock == -1)
        check(
            runCatching { a.charge(owner, "otro", mapOf(1L to 1), "Efectivo", 2000, 1250) }
                .isFailure
        )
        a.adjust(owner, 1, "Corrección", 0, "Conteo físico")
        source.run(owner)
        peer.run(owner)
        check(b.product(1)!!.stock == 0)
        first.close()
        other.close()
    }

    @Test
    fun dollarsAndCordobas() {
        val db = shop()
        val dao = db.store()
        val actor = "dueña"
        dao.saveUser(actor, "caja", "12345678", false)
        dao.save(actor, Product("Café", "Grano", "A", "001", 300, 3650, 10, 3))
        val cart = mapOf(1L to 2)
        val rate = parseRate("36,5000")
        check(rate == 365000L)
        check(runCatching { dao.setRate("caja", rate) }.isFailure)
        check(
            runCatching { dao.charge("caja", "dol", cart, "Efectivo", 500, 7300, "USD", rate) }
                .isFailure
        )
        dao.setRate(actor, rate)
        check(
            runCatching { dao.charge("caja", "dol", cart, "Efectivo", 199, 7300, "USD", rate) }
                .isFailure
        )
        val s = dao.charge("caja", "dol", cart, "Efectivo", 500, 7300, "USD", rate)
        check(s.total == 200L && s.received - s.total == 300L && s.currency == "USD")
        check(s.totalNio == 7300L && s.rate == rate)
        dao.setRate(actor, 366243)
        dao.charge(actor, "local", cart, "Transferencia", 0, 7300)
        check(dao.receipt("dol") == s && dao.sales().sumOf { it.totalNio } == 14600L)
        check(dao.product(1)!!.stock == 6)
        check(usd(10000, 366243) == 273L && nio(273, 366243) == 9998L)
        db.close()
    }

    @Test fun comprobarSinCambiarYRecuperarEnvio() {
        val db = shop()
        val dao = db.store()
        val actor = "dueña"
        val bucket = Bucket()
        val api = object : CloudTransport by bucket {
            override fun write(bytes: ByteArray, etag: String?): Boolean {
                check(bucket.write(bytes, etag))
                throw UnconfirmedWrite("Sin confirmación")
            }
        }
        val service = InventorySync(db,api)
        dao.save(actor, Product("Café", "Grano", "A", "001", 300, 3650, 10, 3))
        service.run(actor, SyncMode.CREATE)
        check(service.inspect(actor).contains("coincide"))
        dao.adjust(actor, 1, "Entrada", 3, "Recibido")
        check(service.inspect(actor).contains("pendientes: 1"))
        check(bucket.writes == 1 && dao.product(1)!!.stock == 13)
        service.run(actor)
        service.run(actor)
        check(bucket.writes == 2 && service.inspect(actor).contains("coincide"))
        check(dao.product(1)!!.stock == 13)
        db.close()
    }

    @Test fun closeAndLock() {
        val db = shop()
        try {
            val a = db.store()
            val owner = "dueña"
            a.save(owner, Product("Galleta","Dulces","G1","00111",600,1250,10,2))
            a.saveUser(owner,"caja","12345678",false)
            val cart = mapOf(1L to 4)
            val sale = a.charge("caja","uno",cart,"Tarjeta",0,5000)
            val day = stamp(sale.date).toLocalDate().toString()
            val values = listOf(1000L,800L,700L,600L,400L,1500L)
            val ids = listOf(sale.id)
            check(runCatching { a.closeDay("caja",day,ids,values) }.isFailure)
            check(runCatching { a.closeDay(owner,day,emptyList(),values) }.isFailure)
            a.closeDay(owner,day,ids,values)
            val close = a.closed(day)!!
            check(close.deposits()==2500L && close.counted()==3500L && close.balance()=="Caja cuadrada")
            check(close.copy(cash=900).balance().startsWith("Faltan"))
            check(close.copy(cash=1100).balance().startsWith("Sobran"))
            check(runCatching { a.closeDay(owner,day,ids,values) }.isFailure)
            check(runCatching { a.charge("caja","dos",cart,"Tarjeta",0,5000) }.isFailure)
            check(a.product(1)!!.stock==6 && a.sales().size==1)
        } finally { db.close() }
    }

    @Test fun koofrEmptyRange() {
        val config = CloudConfig("https://app.koofr.net/dav/Koofr/Mi tienda","user","pass","clave de prueba")
        val bytes = InventoryCipher(config.phrase).seal("inventario".toByteArray(),true)
        var changed = false
        val builder = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val req=chain.request()
            check(req.url.host=="app.koofr.net" && req.method in listOf("GET","HEAD"))
            val r=okhttp3.Response.Builder().request(req).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
            val data=when(req.url.encodedPath) {
                "/api/v2/mounts" -> """{"mounts":[{"id":"abc-1","isPrimary":true}]}""".toByteArray()
                "/content/api/v2/mounts/abc-1/files/get" -> {
                    check(req.url.queryParameter("path")=="/Mi tienda/brisa-v2.bin")
                    bytes
                }
                else -> {
                    r.header("ETag",if(changed && req.method=="HEAD") "\"v2\"" else "\"v1\"")
                    if(req.header("Range")!=null) r.code(206).header("Content-Range","bytes 0-${bytes.size-1}/${bytes.size}")
                    byteArrayOf()
                }
            }
            r.body(data.toResponseBody()).build()
        }
        val dav=Dav(config,builder)
        check(dav.read()!!.bytes.decodeToString()=="inventario")
        changed=true
        check(runCatching { dav.read() }.exceptionOrNull()?.message?.contains("misma versión")==true)
    }
    @Test fun expensesAndPrices() {
        val db=shop()
        try {
            val store=db.store()
            val day=java.time.LocalDate.now().toString()
            val actor="dueña"
            store.saveUser(actor,"caja","12345678",false)
            store.save(actor,Product("Café","Bebidas","G1","00111",600,1250,10,2))
            methods.forEach { store.charge(actor,it,mapOf(1L to 1),it,1250,1250) }
            check(runCatching { store.spend(Expense(day,"caja",categories.first(),100,"")) }.isFailure)
            categories.forEach { store.spend(Expense(day,actor,it,100,"")) }
            check(cashDue(store.sales(),store.expenses().sumOf { it.amount })==650L)
            store.closeDay(actor,day,store.sales().map { it.id },listOf(650L,1250L,0L,0L,0L,1250L))
            check(store.closed(day)!!.balance()=="Caja cuadrada")
            check(runCatching { store.spend(Expense(day,actor,categories.first(),100,"")) }.isFailure)
            val draft=invoiceLines("Distribuidora\n2 Café C$ 12.50 25.00\nTotal 25.00").single()
            check(draft.item=="Café" && draft.price=="12.50")
            val q=Quote("A",draft.item,"kg",1000,day,"",actor)
            store.purchase(actor,listOf(q,q.copy(vendor="B",price=1100),q.copy(price=1200),q.copy(unit="lb")))
            val groups=comparisons(store.quotes())
            check(groups.size==2 && groups.single { it.size==2 }.first().vendor=="B")
        } finally { db.close() }
    }
    @Test fun driveReports() {
        val a=shop()
        val b=shop()
        try {
            val bucket=Bucket()
            var peers=emptyMap<String,String>()
            val transport=object:BusinessCloud {
                override fun read()=bucket.read()
                override fun write(bytes:ByteArray,etag:String?)=bucket.write(bytes,etag)
                override fun received(events:Map<String,String>) { peers=events }
            }
            val x=InventorySync(a,transport)
            val y=InventorySync(b,transport)
            val owner="dueña"
            val d=a.store()
            d.save(owner,Product("Galleta","Dulces","G1","00111",600,1250,10,2))
            x.run(owner,SyncMode.CREATE)
            y.run(owner,SyncMode.JOIN)
            val s=d.charge(owner,"ticket",mapOf(1L to 1),"Efectivo",1250,1250)
            val day=stamp(s.date).toLocalDate().toString()
            d.spend(Expense(day,owner,categories.first(),100,""))
            d.closeDay(owner,day,listOf(s.id),listOf(1150L,0L,0L,0L,0L,0L))
            x.run(owner)
            y.run(owner)
            y.run(owner)
            check(peers.size==3 && b.store().product(1)!!.stock==9 && b.store().sales().isEmpty())
            x.run(owner)
            check(peers.isEmpty())
        } finally { a.close(); b.close() }
    }
}

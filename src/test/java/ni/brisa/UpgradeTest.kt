package ni.brisa

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpgradeTest {
    // Esquema e identidad de Room generados por el APK 1.0. Esta muestra no depende
    // de las entidades actuales, para que un cambio de esquema no altere el origen.
    private fun createV1(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE Account (name TEXT NOT NULL, admin INTEGER NOT NULL,
                salt BLOB NOT NULL, hash BLOB NOT NULL, active INTEGER NOT NULL, PRIMARY KEY(name))"""
        )
        db.execSQL(
            """CREATE TABLE Product (name TEXT NOT NULL, category TEXT NOT NULL, sku TEXT NOT NULL,
                code TEXT NOT NULL, cost INTEGER NOT NULL, price INTEGER NOT NULL,
                stock INTEGER NOT NULL, minimum INTEGER NOT NULL, archived INTEGER NOT NULL,
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL)"""
        )
        db.execSQL(
            """CREATE TABLE Movement (product INTEGER NOT NULL, delta INTEGER NOT NULL,
                reason TEXT NOT NULL, actor TEXT NOT NULL, date INTEGER NOT NULL,
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL)"""
        )
        db.execSQL(
            """CREATE TABLE Sale (token TEXT NOT NULL, actor TEXT NOT NULL, method TEXT NOT NULL,
                total INTEGER NOT NULL, received INTEGER NOT NULL, detail TEXT NOT NULL,
                date INTEGER NOT NULL, id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL)"""
        )
        db.execSQL("CREATE UNIQUE INDEX index_Sale_token ON Sale (token)")
        db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
        db.execSQL("INSERT INTO room_master_table VALUES (42,'3097ec0a9e6bbc935b6b1db485281b73')")

        // PBKDF2-HMAC-SHA256 de «pruebaV1», 600 000 iteraciones y dos sales independientes.
        db.execSQL(
            """INSERT INTO Account VALUES
                ('ana',1,X'30313233343536373839303132333435',
                X'b1901ca8096629e287fe47715b61ad23005d78345b402a452e035cae59ff85e1',1),
                ('luz',0,X'30393837363534333231303938373635',
                X'c9c7919ec997f2cd2f2cea5f70137443a731f20909da092e7235f5e94cc4c256',1)"""
        )
        db.execSQL(
            """INSERT INTO Product VALUES
                ('Café','Bebidas','C1','00123',1000,1250,6,2,0,7),
                ('Té','Bebidas','T2','',800,900,1,1,1,13)"""
        )
        db.execSQL(
            """INSERT INTO Movement VALUES
                (7,8,'Inventario inicial','ana',1700000000000,2),
                (7,-2,'Venta #12','luz',1700010000000,4)"""
        )
        db.execSQL(
            """INSERT INTO Sale VALUES
                ('v1-12','luz','Efectivo',2500,3000,'2 × Café',1700010000000,12)"""
        )
        db.execSQL("PRAGMA user_version = 1")
        check(db.version == 1)
    }

    @Test
    fun upgradePreservesAccountsInventoryReceiptsAndStableSyncIds() {
        val context = RuntimeEnvironment.getApplication()
        val file = "brisa-upgrade-v1.db"
        context.openOrCreateDatabase(file, Context.MODE_PRIVATE, null).use { createV1(it) }

        fun open() =
            Room.databaseBuilder(context, Local::class.java, file)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                .allowMainThreadQueries()
                .build()

        val migrated = open()
        val ids: Map<Long, String>
        try {
            val d = migrated.store()
            check(d.login("ana", "pruebaV1").admin)
            check(!d.login("luz", "pruebaV1").admin)
            check(migrated.openHelper.readableDatabase.version == 6)
            ids = d.products().associate { it.id to it.syncId }
            check(ids.keys == setOf(7L, 13L))
            check(ids.values.none { it.isBlank() } && ids.values.toSet().size == 2)
            val coffee = checkNotNull(d.product(7))
            check(coffee.stock == 6 && coffee.code == "00123" && coffee.price == 1250L)
            check(d.product(13)?.archived == true)
            val history = d.history(7)
            check(history.map { it.delta } == listOf(-2, 8))
            check(history.first().actor == "luz" && history.first().reason == "Venta #12")
            val sale = d.sales().single()
            check(sale.currency == "NIO" && sale.totalNio == sale.total && sale.total == 2500L)
            check(sale.id == 12L && sale.received == 3000L && sale.detail == "2 × Café")
            check(sale.actor == "luz" && sale.date == 1700010000000L && sale.method == "Efectivo")
            check(d.receipt("v1-12") == sale)
            val prior=d.originalRows(sale).single()
            check(prior.qty==2 && prior.unit==1250L && prior.cost<0)
            check(d.originalRows(sale.copy(detail="2 × Café [C1] · C$ 12.50 c/u = C$ 25.00")).single()==prior)
            check(summarize(listOf(sale),emptyList(),sale.dayOf(),sale.dayOf()).missing==1)
            d.closeDay("ana",stamp(sale.date).toLocalDate().toString(),listOf(12L),listOf(2500L,0L,0L,0L,0L,0L))
            check(runCatching { d.adjust("luz", 7, "Salida", 1, "Merma") }.isFailure)
            d.adjust("ana", 7, "Entrada", 3, "Reposición")
        } finally {
            migrated.close()
        }

        val reopened = open()
        try {
            val d = reopened.store()
            check(d.closures().single().balance()=="Caja cuadrada")
            check(d.products().associate { it.id to it.syncId } == ids)
            check(d.product(7)?.stock == 9 && d.history(7).size == 3)
            check(d.receipt("v1-12")?.totalNio == 2500L)
        } finally {
            reopened.close()
        }
    }
}

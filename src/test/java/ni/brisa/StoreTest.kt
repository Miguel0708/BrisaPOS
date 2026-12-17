package ni.brisa

import androidx.room.Room
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StoreTest {
    @Test
    fun workflow() {
        val context = RuntimeEnvironment.getApplication()
        fun open() =
            Room.databaseBuilder(context, Local::class.java, "test.db")
                .allowMainThreadQueries()
                .build()
        var db = open()
        var d = db.store()
        val pw = "clave1234"
        d.saveUser(null, "ana", pw, true)
        d.saveUser("ana", "luz", pw, false)
        check(!d.account("ana")!!.salt.contentEquals(d.account("luz")!!.salt))
        d.save("ana", Product("Pan", "Comida", "P", "", 200, 350, 4, 2))
        d.adjust("ana", 1, "Entrada", 2, "Compra")
        check(runCatching { d.adjust("luz", 1, "Salida", 1, "Prueba") }.isFailure)
        check(runCatching { d.saveUser("luz", "otro", pw, true) }.isFailure)
        fun pay(key: String, n: Int) =
            d.charge("luz", key, mapOf(1L to n), "Efectivo", 5000, 350L * n)
        check(pay("a", 3) == pay("a", 3))
        check(runCatching { pay("b", 4) }.isFailure)
        db.close()
        db = open()
        d = db.store()
        check(!d.login("luz", pw).admin && d.login("ana", pw).admin)
        check(
            d.product(1)!!.stock == 3 && d.sales().single().total == 1050L && d.history(1).size == 3
        )
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER stop BEFORE INSERT ON Movement BEGIN SELECT RAISE(ABORT, 'stop'); END"
        )
        check(runCatching { pay("rollback", 1) }.isFailure)
        check(d.product(1)!!.stock == 3 && d.sales().size == 1)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER stop")
        methods.drop(1).forEach { method ->
            check(d.charge("luz", method, mapOf(1L to 1), method, 0, 350).method == method)
        }
        check(d.product(1)!!.stock == 1)
        d.adjust("ana", 1, "Corrección", 5, "Conteo")
        d.adjust("ana", 1, "Salida", 2, "Merma")
        d.save("ana", d.product(1)!!.copy(archived = true))
        check(d.history(1).size == 7 && d.product(1)!!.stock == 3)
        check(runCatching { pay("archived", 1) }.isFailure)
        d.saveUser("ana", "luz", "cambiada", true, true)
        check(!d.login("luz", "cambiada").admin)
        check(runCatching { d.login("luz", pw) }.isFailure)
        d.toggle("ana", "luz")
        check(runCatching { pay("c", 1) }.isFailure)
        db.close()
    }
}

package ni.brisa

import android.graphics.*
import androidx.room.Room
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*
import org.json.JSONObject
import java.util.Base64
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class VersionFourTest {
    @Test fun accounts(){
        val context=RuntimeEnvironment.getApplication()
        fun shop()=Room.inMemoryDatabaseBuilder(context,Local::class.java).allowMainThreadQueries().build().store()
        val a=shop()
        val b=shop()
        a.saveUser(null,"ana","Ana-12345",true)
        a.saveUser("ana","caja","cajero-123",false)
        fun sync(){
            val dir=Directory("tienda","v1",a.accounts(),mapOf("ana" to "prueba"))
            val packet=JSONObject().put("hub",dir.hub).put("rev",dir.rev).put("data",dir.encode("secret"))
            check(!packet.toString().contains("cajero-123"))
            check(runCatching { Directory.decode(packet,"bad") }.isFailure)
            b.replaceAccounts(Directory.decode(packet,"secret").list)
        }
        sync()
        val session=b.login("caja","cajero-123")
        check(runCatching { b.toggle("caja","ana") }.isFailure)
        a.saveUser("ana","caja","nueva-clave",false,true)
        sync()
        check(!session.validFor(b.account("caja")))
        check(runCatching { b.login("caja","cajero-123") }.isFailure)
        b.login("caja","nueva-clave")
        a.toggle("ana","caja")
        sync()
        check(runCatching { b.login("caja","nueva-clave") }.isFailure)
        check(b.login("ana","Ana-12345").admin)
    }
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun invoice(){
        val context=RuntimeEnvironment.getApplication()
        val bitmap=Bitmap.createBitmap(64,32,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLACK)
        val stream=ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG,100,stream)
        val original=java.io.File(context.cacheDir,"test.png").apply {writeBytes(stream.toByteArray())}
        val imported=importLogo(context,android.net.Uri.fromFile(original))
        val style=InvoiceStyle("La Palma","8888","Calle 1","Gracias",imported)
        style.save(context)
        check(invoiceStyle(context)==style)
        for(w in listOf(32,48)){
            val raster=style.raster(w)
            check(raster[4].toInt()==w*6/8 && raster.drop(8).all { it.toInt()==-1 })
            val ticket=EscPos.ticket(Sale("tok","Ana","Efectivo",9000,10000,"2 × Café [C01] · C$ 45.00 c/u = C$ 90.00"),w,style).decodeToString()
            for(v in listOf("La Palma","8888","Calle 1","2 x Cafe","45.00","90.00","Gracias")) check(v in ticket)
        }
        val adjusted = style.copy(topMm=2, gapMm=3, alignment=2, subtitle="RUC Uno", spacing=2)
        adjusted.save(context)
        check(invoiceStyle(context)==adjusted)
        val printed = adjusted.logo(32)!!
        check(printed.width == 384 && printed.height == style.logo(32)!!.height + 40)
        check(printed.getPixel(383,15)==Color.WHITE && printed.getPixel(383,16)==Color.BLACK)
        check(printed.getPixel(0,16)==Color.WHITE)
        check(adjusted.copy(showLogo=false).raster(32).isEmpty())
        check("RUC Uno" in EscPos.ticket(null,32,adjusted).decodeToString())
        val padded=Bitmap.createBitmap(192,192,Bitmap.Config.ARGB_8888)
        padded.eraseColor(Color.WHITE)
        for(y in 64..127) for(x in 0..191) padded.setPixel(x,y,Color.BLACK)
        val data=ByteArrayOutputStream()
        padded.compress(Bitmap.CompressFormat.PNG,100,data)
        check(style.copy(image=Base64.getEncoder().encodeToString(data.toByteArray())).logo(32)!!.height==64)
        val config=CloudConfig("https://script.google.com/macros/s/abc/exec","drive","a".repeat(64),"drive-bridge")
        val pixels=IntArray(768*768)
        qr(config).getPixels(pixels,0,768,0,0,768,768)
        val source=com.google.zxing.RGBLuminanceSource(768,768,pixels)
        val decoded=com.google.zxing.qrcode.QRCodeReader().decode(com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(source)))
        check(decoded.text=="BRISA4|${config.folder}|${config.password}")
    }
}

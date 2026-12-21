package ni.brisa

import java.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.*
import org.json.*
import android.content.Context

private fun ByteArray.enc()=Base64.getEncoder().encodeToString(this)
private fun String.dec()=Base64.getDecoder().decode(this)
private fun String.sha()=MessageDigest.getInstance("SHA-256").digest(toByteArray())
internal fun Account.proof(pw:String)=digest(pw,salt+"Brisa/admin/4".toByteArray()).enc()
internal fun Account.validFor(a:Account?)=a!=null && a.active && name==a.name && admin==a.admin && hash.contentEquals(a.hash)

internal data class Directory(val hub:String,val rev:String,val list:List<Account>,val auth:Map<String,String>) {
    fun encode(key:String):String {
        val entries=JSONArray()
        list.forEach { a-> entries.put(JSONArray(listOf(a.name,a.admin,a.salt.enc(),a.hash.enc(),a.active,auth[a.name].orEmpty()))) }
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(("Brisa4/"+key).sha(),"AES"))
        cipher.updateAAD(hub.toByteArray())
        return (cipher.iv+cipher.doFinal(entries.toString().toByteArray())).enc()
    }
    companion object {
        fun decode(reply:JSONObject,key:String):Directory {
            val hub=reply.getString("hub")
            val rev=reply.getString("rev")
            if(rev.isEmpty()) return Directory(hub,rev,emptyList(),emptyMap())
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            val bytes=reply.getString("data").dec()
            cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(("Brisa4/"+key).sha(),"AES"),GCMParameterSpec(128,bytes,0,12))
            cipher.updateAAD(hub.toByteArray())
            val entries=JSONArray(cipher.doFinal(bytes,12,bytes.size-12).decodeToString())
            val auth=mutableMapOf<String,String>()
            val list=List(entries.length()) { i->
                val r=entries.getJSONArray(i)
                val a=Account(r.getString(0),r.getBoolean(1),r.getString(2).dec(),r.getString(3).dec(),r.getBoolean(4))
                if(r.getString(5).isNotEmpty()) auth[a.name]=r.getString(5)
                require(a.name.isNotBlank() && a.salt.size==16 && a.hash.size==32)
                a
            }
            require(list.any { it.active && it.admin })
            return Directory(hub,rev,list,auth)
        }
    }
}
internal fun Drive.team()=Directory.decode(call(JSONObject().put("op","team")),c.password)

class Team(private val ui:Screen) {
    private val prefs=ui.host.getSharedPreferences("team40",Context.MODE_PRIVATE)
    private val vault = CloudVault(ui.host)
    val linked get()=prefs.contains("hub") && !vault.localAccounts
    private fun online() {
        require(!vault.paused && !vault.offline) { "Reanuda la nube antes de gestionar usuarios compartidos." }
    }
    private val d get()=ui.d
    private fun service()=Drive(requireNotNull(CloudVault(ui.host).load()){"Conecta Google Drive."},ui.host)
    private fun install(dir:Directory) {
        require(dir.hub==d.replica()?.hub && dir.list.isNotEmpty()){"Revisa el negocio y las cuentas publicadas."}
        require(!linked || dir.hub==prefs.getString("hub",null))
        if(!linked || prefs.getString("rev",null)!=dir.rev) {
            d.replaceAccounts(dir.list)
            check(prefs.edit().putString("hub",dir.hub).putString("rev",dir.rev).commit())
            vault.useDirectory()
        }
    }
    internal fun refresh(service:Drive=service()) {
        if(linked && !vault.paused) install(service.team())
    }
    fun login(name:String,pw:String):Account {
        if(linked && !vault.paused) try { refresh() } catch(_:java.io.IOException) { /* última copia confirmada */ }
        return d.login(name,pw)
    }
    fun join(config:CloudConfig) {
        require(d.accounts().isEmpty())
        val service=Drive(config,ui.host)
        val dir=service.team()
        require(dir.list.isNotEmpty()){"Publica los usuarios desde el teléfono principal."}
        val book=SharedBook.parse(requireNotNull(service.read()).bytes)
        require(book.hub==dir.hub)
        CloudVault(ui.host).save(config)
        ui.db.runInTransaction {
            require(d.accounts().isEmpty())
            d.replaceAccounts(dir.list)
            InventorySync(ui.db,service).bootstrap(dir.list.first { it.active && it.admin }.name,book)
            install(dir)
        }
        service.received(book.events)
    }
    fun adopt() {
        online()
        d.permit(ui.me)
        install(service().team())
        ui.signOut()
    }
    fun change(pw:String,name:String="",password:String="",admin:Boolean=false,op:String="seed") {
        online()
        val actor=d.login(ui.me,pw)
        require(actor.admin && actor.validFor(ui.user)){"Acceso denegado"}
        val cloud=service()
        val old=cloud.team()
        require(old.hub==d.replica()?.hub)
        require(if(op=="seed") old.rev.isEmpty() && !linked else linked && old.rev==prefs.getString("rev",null)) {
            "Ya hay usuarios publicados o hubo cambios. Descarga las cuentas o sincroniza."
        }
        val list=(if(op=="seed") d.accounts() else old.list).associateBy { it.name }.toMutableMap()
        require(actor.validFor(list[actor.name]))
        val auth=old.auth.toMutableMap()
        val proof=actor.proof(pw)
        auth[actor.name]=proof.sha().enc()
        val n=name.trim().lowercase()
        val prev=list[n]
        when(op) {
            "toggle" -> {
                require(n!=actor.name && prev!=null)
                list[n]=prev.copy(active=!prev.active)
            }
            "new","reset" -> {
                require((prev==null)==(op=="new") && n.isNotEmpty() && password.isNotBlank() && password.length>=8){"Revisa el usuario y la contraseña de 8 caracteres como mínimo."}
                val salt=ByteArray(16).also { SecureRandom().nextBytes(it) }
                val a=Account(n,prev?.admin?:admin,salt,digest(password,salt),prev?.active?:true)
                list[n]=a
                if(a.admin) auth[n]=a.proof(password).sha().enc()
            }
            "seed" -> Unit
            else -> error("Operación inválida")
        }
        val next=old.copy(list=list.values.toList(),auth=auth)
        val admins=next.list.filter { it.active && it.admin }.mapNotNull { auth[it.name] }
        require(admins.isNotEmpty())
        val reply=cloud.call(JSONObject().put("op","publish").put("proof",proof).put("admins",JSONArray(admins))
            .put("rev",old.rev).put("hub",old.hub).put("data",next.encode(cloud.c.password)))
        install(next.copy(rev=reply.getString("rev")))
        d.audit(actor.name,"Usuarios compartidos · "+when(op){"new"->"Alta";"reset"->"Contraseña";"toggle"->"Cambio de acceso";else->"Publicación"}+" "+n)
        if(actor.name==n) ui.signOut()
    }
}

package ni.brisa

import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.room.Room
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.*

val ink = Color(0xff073f42)
val mint = Color(0xffb8f4d6)
val muted = Color(0xff53696a)
val amber = Color(0xff994600)

fun stamp(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())

fun date(ms: Long) = stamp(ms).format(DateTimeFormatter.ofPattern("dd/MM/yy · HH:mm"))

fun cents(s: String) =
    runCatching {
            val input = s.trim().replace(',', '.')
            require(input.matches(Regex("[0-9]{1,17}([.][0-9]{1,2})?")))
            input.toBigDecimal().movePointRight(2).longValueExact()
        }
        .getOrDefault(-1L)

fun role(a: Account) = if (a.admin) "Administrador" else "Cajero"

@Composable fun title(s: String) = Text(s, fontWeight = FontWeight.Bold, fontSize = 20.sp)

@Composable fun note(s: String, c: Color = muted) = Text(s, color = c, fontSize = 14.sp)

@Composable
fun panel(dark: Boolean = false, body: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (dark) ink else Color.White,
        contentColor = if (dark) Color.White else ink,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = body,
        )
    }
}

@Composable
fun action(s: String, enabled: Boolean = true, click: () -> Unit) {
    Button(
        click,
        Modifier.fillMaxWidth().heightIn(min = 54.dp),
        enabled = enabled,
        shape = RoundedCornerShape(15.dp),
    ) {
        Text(s, fontSize = 17.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun field(
    label: String,
    v: String,
    number: Boolean = false,
    secret: Boolean = false,
    set: (String) -> Unit,
) {
    OutlinedTextField(
        v,
        { if (it.length <= 120) set(it) },
        Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        keyboardOptions =
            KeyboardOptions(
                keyboardType =
                    when {
                        secret -> KeyboardType.Password
                        number -> KeyboardType.Decimal
                        else -> KeyboardType.Text
                    }
            ),
        visualTransformation =
            if (secret) PasswordVisualTransformation() else VisualTransformation.None,
    )
}

@Composable
fun choices(options: List<String>, selected: String, set: (String) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { FilterChip(it == selected, { set(it) }, { Text(it) }) }
    }
}

@Composable
fun stack(mod: Modifier = Modifier, body: @Composable ColumnScope.() -> Unit) {
    Column(
        mod.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = body,
    )
}

class Main : ComponentActivity() {
    private val hid by lazy { HidScanner(this) }
    var onScan: ((String) -> Unit)? = null
        set(value) {
            hid.reset()
            field = value
        }

    internal fun resetReaders() = hid.reset()

    internal fun forgetReader(id: Int) = hid.forget(id)

    internal var deviceScan: ((String, Int, String?) -> Unit)? = null

    internal var readerProbe: ((Int, String) -> Unit)? = null
        set(value) {
            hid.reset()
            field = value
        }

    internal var terminalProbe: ((String) -> Unit)? = null
        set(value) {
            hid.reset()
            field = value
        }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val handler = onScan
        val probe = readerProbe
        val internal = terminalProbe
        if (handler == null && probe == null && internal == null) hid.reset()
        else if (
            hid.handle(event, allowInternal = internal != null || handler != null) { id, code ->
                if (internal != null && id == TERMINAL_ID) internal(code)
                else if (probe != null) probe(id, code)
                else if (handler != null && deviceScan != null)
                    deviceScan?.invoke(
                        code,
                        id,
                        if (id == TERMINAL_ID) null else event.device?.descriptor,
                    )
                else handler?.invoke(code)
            }
        )
            return true
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val db =
            Room.databaseBuilder(applicationContext, Local::class.java, "brisa.db")
                .addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                )
                .build()
        setContent {
            MaterialTheme(
                colorScheme =
                    lightColorScheme(
                        primary = ink,
                        onPrimary = Color.White,
                        secondaryContainer = mint,
                        onSecondaryContainer = ink,
                        background = Color(0xfff1f6f4),
                        onBackground = ink,
                        surface = Color.White,
                        onSurface = ink,
                    )
            ) {
                val scope = rememberCoroutineScope()
                val ui = remember { Screen(db, scope, this) }
                LaunchedEffect(Unit) { ui.task {} }
                ui.Root()
            }
        }
    }
}

class Screen(val db: Local, val scope: CoroutineScope, val host: Main) {
    val d = db.store()
    var rate by mutableLongStateOf(0L)
    var onlyLow by mutableStateOf(false)
    var scanned by mutableStateOf("")
    val cloud = CloudSession(this)
    val team = Team(this)
    val discounts = mutableStateMapOf<Long, Int>()
    var deliveries by mutableStateOf(emptyList<Delivery>())
    var scans by mutableStateOf(emptyList<String>())
    var returnTo by mutableStateOf("")
    var historySearch by mutableStateOf("")

    private val guard = ReadGuard()
    internal var heldRead by mutableStateOf<HeldRead?>(null)

    private fun endRead() {
        guard.clear()
        heldRead = null
    }

    fun clearBasket() {
        endRead()
        resuming = ""
        cart.clear()
        discounts.clear()
        scans = emptyList()
    }

    fun removeItem(id: Long) {
        endRead()
        cart.remove(id)
        if (cart.isEmpty()) resuming = ""
        discounts.remove(id)
    }

    fun lineTotal(p: Product) = discounted(p.price, cart[p.id] ?: 0, discounts[p.id] ?: 0)

    fun signOut() {
        deliveries = emptyList()
        historySearch = ""
        returnTo = ""
        clearBasket()
        go("Caja")
        user = null
        log5 = emptyList()
        pending5 = emptyList()
        moves5 = emptyList()
        ticket = null
        expenses = emptyList()
        quotes = emptyList()
        closures = emptyList()
        day = LocalDate.now()
        sales = emptyList()
        target = null
        selected = null
        token = UUID.randomUUID().toString()
    }

    var scanHandler: ((String) -> Unit)?
        get() = host.onScan
        set(value) {
            host.onScan = value
        }

    internal fun confirmSecond(held: HeldRead) {
        if (heldRead !== held || busy || tab != "Caja" || detail.isNotEmpty()) return
        endRead()
        val p = products.firstOrNull { it.id == held.id && !it.archived } ?: return
        if (cart[p.id] != held.quantity || held.quantity >= p.stock) {
            msg("Verifica las existencias y el carrito")
            return
        }
        cart[p.id] = held.quantity + 1
    }

    fun searchScan(code: String) = scanFrom(code, TERMINAL_ID, null)

    internal fun scanFrom(
        code: String,
        device: Int,
        descriptor: String?,
        now: Long = android.os.SystemClock.elapsedRealtime(),
    ) {
        heldRead = null
        val prefs = host.usbPrefs()
        val matches = products.filter { it.code.equals(code, true) || it.sku.equals(code, true) }
        val active = matches.filterNot { it.archived }
        val hit = active.firstOrNull() ?: matches.firstOrNull()
        scans = (listOf(code) + scans.filterNot { it == code }).take(4)
        if (tab == "Caja" && hit != null && active.size == 1 && prefs.addFrom(descriptor)) {
            val qty = cart[hit.id] ?: 0
            if (qty >= hit.stock) msg("Sin más existencias de ${hit.name}")
            else if (guard.repeated(hit.id, code, device, now, qty, prefs.getInt("guardMs", 0))) {
                heldRead = HeldRead(hit.id, qty, hit.name)
            } else cart[hit.id] = qty + 1
            query = ""
            scanned = ""
            return
        }
        query = code
        scanned = code
        onlyLow = false
        archived = admin && tab == "Inventario" && hit?.archived == true
        if (active.size > 1) msg("Código compartido · Elige el producto")
        else if (hit == null) unknownCode(code)
        else if (hit.archived && !archived) msg("Este producto está archivado")
        else msg("${hit.name} · ${money(hit.price)}")
    }

    var user by mutableStateOf<Account?>(null)
    var users by mutableStateOf(listOf<Account>())
    var products by mutableStateOf(listOf<Product>())
    var expenses by mutableStateOf(listOf<Expense>())
    var quotes by mutableStateOf(listOf<Quote>())
    var closures by mutableStateOf(listOf<DayClose>())
    var day by mutableStateOf(LocalDate.now())
    var sales by mutableStateOf(listOf<Sale>())
    var movements by mutableStateOf(listOf<Movement>())
    var ready by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var tab by mutableStateOf("Caja")
    var detail by mutableStateOf("")
    var selected by mutableStateOf<Product?>(null)
    var target by mutableStateOf<Account?>(null)
    var ticket by mutableStateOf<Sale?>(null)
    var query by mutableStateOf("")
    var archived by mutableStateOf(false)
    val cart = mutableStateMapOf<Long, Int>()
    var log5 by mutableStateOf(emptyList<Entry5>())
    var pending5 by mutableStateOf(emptyList<Wait5>())
    var moves5 by mutableStateOf(emptyList<Movement>())
    var resuming by mutableStateOf("")
    var token = UUID.randomUUID().toString()
    val me
        get() = user!!.name

    val admin
        get() = user?.admin == true

    fun msg(s: String) {
        host.runOnUiThread {
            if (!host.isFinishing && !host.isDestroyed)
                Toast.makeText(host, s, Toast.LENGTH_LONG).show()
        }
    }

    fun task(work: () -> Unit) {
        val previousProducts = products
        if (busy) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    work()
                    rate = d.exchange() ?: 0L
                    users = d.accounts()
                    products = d.products()
                    val actor = user?.name
                    expenses =
                        if (admin) d.expenses() else d.expenses().filter { it.actor == actor }
                    log5 =
                        if (admin) d.journal()
                        else
                            d.journal().filter {
                                it.actor == actor &&
                                    it.kind in listOf("Apertura", "Corte", "Pago", "Cobro")
                            }
                    pending5 = if (actor != null) d.waits(actor) else emptyList()
                    moves5 = if (admin) d.movements5() else emptyList()
                    deliveries = if (admin) d.deliveries() else emptyList()
                    quotes = if (admin) d.quotes() else emptyList()
                    closures = if (actor != null) d.closures() else emptyList()
                    sales = if (admin) d.sales() else d.sales().filter { it.actor == actor }
                    ready = true
                }
                if (user != null) cloud.request(previousProducts != products)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                msg(
                    if (e is java.io.IOException)
                        "Sin respuesta de la nube. Sincroniza antes de repetir."
                    else if (e is IllegalArgumentException) e.message ?: "Revisa los datos"
                    else "No se pudo completar la operación"
                )
            } finally {
                busy = false
            }
        }
    }

    fun go(s: String) {
        endRead()
        if (s == "Ventas") day = LocalDate.now()
        scans = emptyList()
        returnTo = ""
        tab = s
        detail = ""
        query = ""
        archived = false
        scanned = ""
        onlyLow = false
    }

    fun back() {
        when {
            detail == "Editar factura" -> detail = "Comprobante"
            detail == "Comprobante" || detail == "Cierre de caja" -> {
                detail = returnTo
                returnTo = ""
            }
            detail.isNotEmpty() -> detail = ""
            else -> go("Caja")
        }
    }

    @Composable
    fun Root() {
        LaunchedEffect(user?.name) {
            if (user != null)
                host.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { cloud.follow() }
        }
        val canScan =
            user?.active == true &&
                detail.isEmpty() &&
                (tab == "Caja" || tab == "Inventario") &&
                !busy
        val posConfig = remember(detail, tab) { host.terminalConfig() }
        host.terminalListener(
            posConfig,
            canScan || (admin && detail in listOf("Producto", "Conteo físico") && !busy),
        ) {
            if (!busy) scanHandler?.invoke(it)
        }
        DisposableEffect(canScan, tab, detail) {
            val search: (String) -> Unit = ::searchScan
            if (canScan) {
                scanHandler = search
                host.deviceScan = { code, id, descriptor ->
                    if (!busy && detail.isEmpty()) scanFrom(code, id, descriptor)
                }
            }
            onDispose {
                if (scanHandler === search) scanHandler = null
                host.deviceScan = null
                endRead()
            }
        }
        val tabs = listOf("Caja", "Inventario", "Ventas", "Configuración")
        val icons =
            listOf(
                Icons.Default.ShoppingCart,
                Icons.AutoMirrored.Filled.List,
                Icons.Default.DateRange,
                Icons.Default.Settings,
            )
        BackHandler(detail != "" || tab != "Caja") { if (!busy) back() }
        Scaffold(
            Modifier.systemBarsPadding().imePadding(),
            bottomBar = {
                if (user != null && detail == "")
                    NavigationBar(containerColor = Color.White) {
                        tabs.forEachIndexed { i, t ->
                            if (admin || i != 2)
                                NavigationBarItem(
                                    tab == t,
                                    { if (!busy) go(t) },
                                    { Icon(icons[i], t) },
                                    label = {
                                        Text(
                                            if (i == 3) "Ajustes" else t,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                        )
                                    },
                                )
                        }
                    }
            },
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().background(ink).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (detail != "")
                        IconButton({ if (!busy) back() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver", tint = mint)
                        }
                    else Image(painterResource(R.drawable.logo), null, Modifier.size(40.dp))
                    Text(
                        detail.ifEmpty { if (user == null) "Brisa POS" else tab },
                        Modifier.weight(1f),
                        color = Color.White,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (detail.isEmpty() && user != null)
                        note(
                            "●  " + cloud.badge,
                            if (cloud.problem.isEmpty()) mint else Color(0xffffce88),
                        )
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (ready)
                    key(tab, detail, user?.name) {
                        when {
                            user == null ->
                                stack(
                                    Modifier.widthIn(max = 520.dp)
                                        .align(Alignment.CenterHorizontally)
                                ) {
                                    credentials(true)
                                }
                            detail == "Mi turno" -> stack { shiftPanel() }
                            detail == "En espera" -> stack { waitPanel() }
                            admin && detail == "Cuentas" -> stack { accountsPanel() }
                            admin && detail == "Control de stock" -> stack { stock5() }
                            admin && detail == "Conteo físico" -> stack { count5() }
                            admin && detail == "Panel principal" -> stack { dashboard5() }
                            admin && detail == "Actividad" -> stack { audit5() }
                            admin && detail == "Equipos vinculados" -> stack { devices5() }
                            detail == "Descuentos" -> stack { discountPanel() }
                            admin && detail == "Recepción de mercadería" -> stack { intakePanel() }
                            admin && detail == "Facturas" -> stack { historyPanel() }
                            admin && detail == "Clientes" -> stack { clientsPanel() }
                            admin && detail == "Historial de cortes" -> stack { cutsPanel() }
                            admin && detail == "Ganancias" -> stack { marginPanel() }
                            admin && detail == "Salidas de dinero" -> stack { expensePanel() }
                            admin && detail == "Proveedores" -> stack { supplierPanel() }
                            admin && detail == "Importar Excel" -> stack { ExcelImport() }
                            admin && detail == "Cierre de caja" -> stack { closingPanel() }
                            admin && detail == "Todas las cajas" -> stack { combinedReport() }
                            detail == "Factura" || detail == "Editar factura" ->
                                stack { invoicePanel() }
                            admin && detail == "Nube" -> stack { CloudPanel() }
                            admin && detail == "Tipo de cambio" -> stack { exchangePanel() }
                            detail == "Impresoras y USB" -> stack { UsbSettings() }
                            detail == "Cotización" -> stack { estimatePanel() }
                            detail == "Cobrar" -> stack { payment() }
                            detail == "Comprobante" -> stack { receipt() }
                            detail == "Producto" -> stack { edit() }
                            detail == "Ajustar" -> stack { adjust() }
                            detail == "Movimientos" ->
                                stack {
                                    movements.forEach {
                                        panel {
                                            title("${if(it.delta>0)"+" else ""}${it.delta} uds.")
                                            Text(it.reason)
                                            note("${date(it.date)} · ${it.actor}")
                                        }
                                    }
                                }
                            detail == "Usuario" -> stack { credentials(false) }
                            tab == "Caja" -> cashDesk()
                            tab == "Inventario" -> stack { catalog(false) }
                            tab == "Ventas" && admin -> stack { report() }
                            else -> stack { settings() }
                        }
                    }
            }
        }
    }

    @Composable
    fun credentials(login: Boolean) {
        val first = users.isEmpty()
        var join by remember { mutableStateOf(false) }
        var confirm by remember { mutableStateOf("") }
        if (first) {
            panel(true) {
                note("BRISA POS   /   5.0", mint)
                title("Bienvenido a Brisa")
                FilledTonalButton({ join = !join }, enabled = !busy) {
                    Text(if (join) "Crear negocio nuevo" else "Conectarse a un negocio existente")
                }
            }
            if (join) {
                joinPanel()
                return
            }
        }
        val old = if (login) null else target
        var name by remember { mutableStateOf(old?.name ?: "") }
        var pw by remember { mutableStateOf("") }
        var manager by remember { mutableStateOf(first) }
        Spacer(Modifier.height(22.dp))
        title(
            when {
                first -> "Crear negocio nuevo"
                login -> "Inicia sesión"
                old != null -> "Nueva contraseña · $name"
                else -> "Crear cuenta"
            }
        )
        note(
            if (login)
                if (first) "Crea la cuenta del administrador."
                else if (team.linked) "Usuarios del negocio · Sin internet se usa la última copia."
                else "Acceso en este dispositivo."
            else "La contraseña debe tener al menos 8 caracteres."
        )
        panel {
            if (old == null) field("Usuario", name) { name = it }
            field(
                if (login && !first) "Contraseña" else "Contraseña · mínimo 8 caracteres",
                pw,
                secret = true,
            ) {
                pw = it
            }
            if (!login && old == null)
                choices(
                    listOf("Cajero", "Administrador"),
                    if (manager) "Administrador" else "Cajero",
                ) {
                    manager = it == "Administrador"
                }
            if (!login && team.linked)
                field("Tu contraseña de administrador", confirm, secret = true) { confirm = it }
            action(
                if (first) "Crear y entrar" else if (login) "Entrar" else "Guardar",
                !busy && (login || !team.linked || !cloud.working),
            ) {
                val accountName = name
                val password = pw
                val isAdmin = manager
                task {
                    if (login) {
                        if (first) d.saveUser(null, accountName, password, true)
                        user = team.login(accountName, password)
                    } else {
                        if (team.linked)
                            team.change(
                                confirm,
                                accountName,
                                password,
                                isAdmin,
                                if (old == null) "new" else "reset",
                            )
                        else d.saveUser(me, accountName, password, isAdmin, old != null)
                        detail = ""
                    }
                }
            }
        }
    }

    @Composable
    fun settings() {
        panel(true) {
            title(me)
            note(role(user!!) + " · C$ y US$ · Nicaragua", mint)
            Button(
                {
                    if (!busy) {
                        signOut()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = mint, contentColor = ink),
            ) {
                Text("Cerrar sesión")
            }
        }
        panel {
            title("Mi negocio")
            if (admin) {
                option(
                    "Tipo de cambio",
                    if (rate > 0) "US$ 1 = C$ " + rateText(rate)
                    else "Configura el cobro en dólares",
                )
                HorizontalDivider()
                option("Nube", "Google Drive · " + cloud.badge)
                HorizontalDivider()
                option("Actividad", "Cambios por usuario y operaciones de esta caja")
                HorizontalDivider()
            }
            option("Factura", "Logo, posición, texto y espacio entre productos")
            HorizontalDivider()
            option("Impresoras y USB", "Perfiles de caja, lectores e impresora")
        }
        if (admin) {
            title(if (team.linked) "Usuarios del negocio" else "Usuarios locales")
            if (team.linked)
                note(
                    "Los cambios requieren internet. Se aplican en las demás cajas al sincronizar."
                )
            action("＋  Crear usuario") {
                target = null
                detail = "Usuario"
            }
            users.forEach { a ->
                panel {
                    title(a.name)
                    note(role(a) + if (a.active) " · Activo" else " · Inactivo")
                    TextButton({
                        target = a
                        detail = "Usuario"
                    }) {
                        Text("Restablecer contraseña")
                    }
                    if (a.name != me && team.linked) {
                        var show by remember(a.name, a.active) { mutableStateOf(false) }
                        var confirm by remember(a.name, a.active) { mutableStateOf("") }
                        OutlinedButton({
                            show = !show
                            confirm = ""
                        }) {
                            Text(
                                if (show) "Cancelar" else if (a.active) "Desactivar" else "Activar"
                            )
                        }
                        if (show) {
                            field("Contraseña del administrador", confirm, secret = true) {
                                confirm = it
                            }
                            action("Confirmar", !busy && !cloud.working) {
                                task { team.change(confirm, a.name, op = "toggle") }
                            }
                        }
                    } else if (a.name != me)
                        OutlinedButton({ task { d.toggle(me, a.name) } }) {
                            Text(if (a.active) "Desactivar" else "Activar")
                        }
                }
            }
        }
    }

    @Composable
    fun option(name: String, hint: String) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(enabled = !busy) { detail = name }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(name, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                note(hint)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
        }
    }

    @Composable
    fun exchangePanel() {
        var text by remember(rate) { mutableStateOf(if (rate > 0) rateText(rate) else "") }
        panel {
            title("Cobros en dólares")
            note(
                "Indica cuántos córdobas recibe tu negocio por US$ 1. Admite hasta cuatro decimales."
            )
            field("C$ por US$ 1", text, true) { text = it }
            val parsed = parseRate(text)
            if (parsed in 10000L..99999999L)
                note("US$ 10.00 equivalen a " + money(nio(1000, parsed)))
            action("Guardar tipo de cambio", !busy) {
                task {
                    d.setRate(me, parsed)
                    detail = ""
                }
            }
        }
        note(
            "La tasa se guarda en este teléfono y se aplica a las próximas ventas. Los comprobantes anteriores conservan su tasa."
        )
    }

    @Composable
    fun catalog(box: Boolean) {
        val active = products.filter { !it.archived }
        val conflicts = active.count { it.stock < 0 }
        if (conflicts > 0)
            note(
                "Faltantes en $conflicts productos tras sincronizar. Verifica el saldo en Inventario → Stock bajo.",
                amber,
            )
        val low = active.count { it.stock <= it.minimum }
        if (!box) {
            if (admin) {
                stockLinks()
                action("＋  Nuevo producto") {
                    selected = null
                    detail = "Producto"
                }
                FilledTonalButton({ detail = "Recepción de mercadería" }, Modifier.fillMaxWidth()) {
                    Text("Recepción de mercadería")
                }
                OutlinedButton({ detail = "Proveedores" }, Modifier.fillMaxWidth()) {
                    Text("Facturas y proveedores")
                }
                OutlinedButton({ detail = "Importar Excel" }, Modifier.fillMaxWidth()) {
                    Text("Importar Excel (.xlsx)")
                }
            }
            val filters =
                listOf("Activos", "Stock bajo ($low)") +
                    if (admin) listOf("Archivados") else emptyList()
            choices(filters, filters[if (archived) 2 else if (onlyLow) 1 else 0]) {
                archived = it == "Archivados"
                onlyLow = it.startsWith("Stock")
            }
        }
        if (scans.size > 1) {
            note("Últimas lecturas")
            choices(scans, scanned) {
                query = it
                scanned = it
                onlyLow = false
                archived =
                    admin &&
                        !box &&
                        products.any { p ->
                            p.archived && (p.code.equals(it, true) || p.sku.equals(it, true))
                        }
            }
        }
        val terminal = remember { host.terminalConfig() }
        if (terminal.mode == "Teclado") {
            OutlinedTextField(
                query,
                { text ->
                    if (text.endsWith('\n') || text.endsWith('\r') || text.endsWith('\t')) {
                        if (!busy) barcode(text)?.let { searchScan(it) }
                    } else if (text.length <= 120) {
                        query = text
                        scanned = ""
                    }
                },
                Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Nombre, SKU o código de barras") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions =
                    KeyboardActions(
                        onSearch = { if (!busy) barcode(query)?.let { searchScan(it) } }
                    ),
            )
        } else
            field("Nombre, SKU o código de barras", query) {
                query = it
                scanned = ""
            }
        if (query.isNotBlank())
            TextButton({
                query = ""
                scanned = ""
            }) {
                Text("Limpiar búsqueda")
            }
        if (
            admin &&
                scanned.isNotEmpty() &&
                products.none { it.sku.equals(scanned, true) || it.code.equals(scanned, true) }
        ) {
            FilledTonalButton({
                selected = null
                detail = "Producto"
            }) {
                Text("Registrar código · $scanned")
            }
        }
        val list =
            products.filter {
                it.archived == archived &&
                    (!onlyLow || it.stock <= it.minimum) &&
                    (if (scanned != "")
                        (it.sku.equals(scanned, true) || it.code.equals(scanned, true))
                    else
                        listOf(it.name, it.sku, it.code, it.category).any { s ->
                            s.contains(query.trim(), true)
                        })
            }
        if (list.isEmpty())
            note(
                if (products.isEmpty() && admin) "Agrega tu primer producto en Inventario."
                else "No hay productos para mostrar."
            )
        var page by remember(query, archived, onlyLow, list.size) { mutableIntStateOf(0) }
        if (list.size > 20) paging(list.size, page) { page = it }
        list.drop(page * 20).take(20).forEach { p ->
            panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        title(p.name)
                        note("${p.category} · ${p.sku}" + if (p.code != "") " · ${p.code}" else "")
                    }
                    Text(money(p.price), fontWeight = FontWeight.Bold)
                }
                val alert = p.stock <= p.minimum
                note(
                    if (p.stock < 0)
                        "Sin unidades · Faltan ${-p.stock} tras sincronizar. Revisa el conteo."
                    else "${p.stock} disponibles" + if (alert) "  •  Stock bajo" else "",
                    if (alert) amber else muted,
                )
                if (box) {
                    val n = cart[p.id] ?: 0
                    FilledTonalButton(
                        { cart[p.id] = n + 1 },
                        Modifier.fillMaxWidth(),
                        enabled = n < p.stock,
                    ) {
                        Text(
                            if (p.stock <= 0) "Agotado"
                            else if (n == 0) "＋ Agregar" else "＋ Agregar · $n en carrito"
                        )
                    }
                } else if (admin) {
                    note("Costo ${money(p.cost)} · Mínimo ${p.minimum}")
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        if (!archived) {
                            FilledTonalButton({
                                selected = p
                                detail = "Ajustar"
                            }) {
                                Text("Ajustar")
                            }
                            TextButton({
                                selected = p
                                detail = "Producto"
                            }) {
                                Text("Editar")
                            }
                        }
                        TextButton({
                            task {
                                movements = d.history(p.id)
                                detail = "Movimientos"
                            }
                        }) {
                            Text("Historial")
                        }
                    }
                    OutlinedButton({
                        task {
                            d.save(me, p.copy(archived = !archived))
                            removeItem(p.id)
                        }
                    }) {
                        Text(if (archived) "Restaurar" else "Archivar")
                    }
                }
            }
        }
    }

    @Composable
    fun paging(size: Int, page: Int, select: (Int) -> Unit) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton({ select(page - 1) }, enabled = page > 0) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Página anterior")
            }
            note("${1+page*20} – ${minOf(size,(page+1)*20)} de $size")
            IconButton({ select(page + 1) }, enabled = (page + 1) * 20 < size) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, "Página siguiente")
            }
        }
    }

    @Composable
    fun edit() {
        val p = selected
        val initialCode =
            if (products.none { it.sku.equals(scanned, true) || it.code.equals(scanned, true) })
                scanned
            else ""
        val data = remember {
            mutableStateListOf(
                p?.name ?: "",
                p?.category ?: "",
                p?.sku ?: initialCode,
                p?.code ?: initialCode,
                p?.cost?.toBigDecimal()?.movePointLeft(2)?.toPlainString() ?: "",
                p?.price?.toBigDecimal()?.movePointLeft(2)?.toPlainString() ?: "",
                p?.stock?.toString() ?: "0",
                p?.minimum?.toString() ?: "0",
            )
        }
        fun setCode(code: String) {
            if (data[2].isBlank() || data[2] == data[3]) data[2] = code
            data[3] = code
        }
        DisposableEffect(p?.id, busy, admin) {
            val register: (String) -> Unit = { code ->
                setCode(code)
                msg("Código registrado · $code")
            }
            if (admin && !busy) scanHandler = register
            // A closing form must never clear the new screen's listener.
            onDispose { if (scanHandler === register) scanHandler = null }
        }
        var warning by remember { mutableStateOf("") }
        panel {
            VisionInput { label ->
                warning = ""
                if (label.code != "") setCode(label.code)
                if (label.name != "") data[0] = label.name
                if (label.price != "") {
                    if (!label.usd) data[5] = label.price
                    else if (rate > 0) {
                        data[5] =
                            nio(cents(label.price), rate)
                                .toBigDecimal()
                                .movePointLeft(2)
                                .toPlainString()
                        warning =
                            "US$ ${label.price} a C$ ${rateText(rate)} por dólar. Revisa el precio convertido."
                    } else
                        warning =
                            "Se leyó US$ ${label.price}. Escribe el precio en córdobas o configura el cambio en Ajustes."
                }
                if (data[1].isBlank()) data[1] = "General"
                if (data[4].isBlank()) data[4] = "0"
            }
            if (warning.isNotBlank()) note(warning, amber)
        }
        panel {
            listOf(
                    "Nombre",
                    "Categoría",
                    "SKU",
                    "Código de barras (opcional)",
                    "Costo C$",
                    "Precio de venta C$",
                    "Existencias iniciales",
                    "Stock mínimo",
                )
                .forEachIndexed { i, label ->
                    if (i != 6 || p == null) field(label, data[i], i >= 4) { data[i] = it }
                }
            action("Guardar producto", !busy) {
                val v = data.map { it.trim() }
                val item =
                    Product(
                        v[0],
                        v[1],
                        v[2],
                        v[3],
                        cents(v[4]),
                        cents(v[5]),
                        v[6].toIntOrNull() ?: -1,
                        v[7].toIntOrNull() ?: -1,
                        id = p?.id ?: 0,
                        syncId = p?.syncId ?: UUID.randomUUID().toString(),
                    )
                task {
                    require(p == null || d.product(p.id) == p) {
                        "El producto cambió. Vuelve a abrirlo"
                    }
                    d.save(me, item)
                    scanned = ""
                    onlyLow = false
                    query = ""
                    archived = false
                    detail = ""
                }
            }
        }
    }

    @Composable
    fun adjust() {
        val p = selected!!
        var type by remember { mutableStateOf("Entrada") }
        var amount by remember { mutableStateOf("") }
        var reason by remember { mutableStateOf("") }
        panel {
            title(p.name)
            note("Actual · ${p.stock} unidades")
            if (p.stock < 0)
                note(
                    "Tras sincronizar faltan ${-p.stock} unidades. Usa Corrección para indicar el conteo físico.",
                    amber,
                )
            choices(listOf("Entrada", "Salida", "Corrección"), type) { type = it }
            field(if (type == "Corrección") "Nuevo saldo total" else "Cantidad", amount, true) {
                amount = it
            }
            field("Motivo", reason) { reason = it }
            action("Registrar movimiento", !busy) {
                task {
                    require(type != "Corrección" || d.product(p.id) == p) {
                        "El saldo cambió. Revisa las existencias"
                    }
                    d.adjust(me, p.id, type, amount.toIntOrNull() ?: -1, reason)
                    removeItem(p.id)
                    detail = ""
                }
            }
        }
    }

    val items
        get() = products.filter { cart.containsKey(it.id) }

    val total
        get() = items.sumOf { lineTotal(it) }

    @Composable
    fun basket() {
        cashTools()
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            title("Carrito · ${cart.values.sum()} uds.")
            TextButton({ detail = "Descuentos" }) { Text("Descuentos") }
        }
        if (cart.isEmpty()) note("Selecciona un producto para empezar.")
        items.forEach { p ->
            val n = cart[p.id] ?: 0
            panel {
                Text(p.name, fontWeight = FontWeight.Bold)
                discounts[p.id]?.let { note("Descuento · ${percent(it)}") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ if (n <= 1) removeItem(p.id) else cart[p.id] = n - 1 }) {
                        Text("−", fontSize = 24.sp)
                    }
                    Text("$n")
                    IconButton({ cart[p.id] = n + 1 }, enabled = n < p.stock) {
                        Text("+", fontSize = 22.sp)
                    }
                    Spacer(Modifier.weight(1f))
                    Text(money(lineTotal(p)))
                }
            }
        }
        if (cart.isNotEmpty()) TextButton({ clearBasket() }) { Text("Vaciar carrito") }
    }

    fun beginPayment() {
        token = resuming.ifEmpty { UUID.randomUUID().toString() }
        detail = "Cobrar"
    }

    @Composable
    fun payButton() {
        val enabled = cart.isNotEmpty() && !busy
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                note("Total del carrito")
                Text(money(total), color = ink, fontWeight = FontWeight.Bold, fontSize = 19.sp)
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val shape = RoundedCornerShape(15.dp)
                FilledTonalButton(
                    { detail = "Cotización" },
                    Modifier.weight(1f).heightIn(min = 54.dp),
                    enabled = enabled,
                    shape = shape,
                    contentPadding = PaddingValues(8.dp),
                ) {
                    Text("Cotizar", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
                Button(
                    { beginPayment() },
                    Modifier.weight(1f).heightIn(min = 54.dp),
                    enabled = enabled,
                    shape = shape,
                    contentPadding = PaddingValues(8.dp),
                ) {
                    Text("Cobrar", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    @Composable
    fun cashDesk() {
        ReaderStatus()
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxWidth >= 700.dp)
                Row {
                    stack(Modifier.weight(1f)) { catalog(true) }
                    Column(Modifier.weight(1f)) {
                        stack(Modifier.weight(1f)) { basket() }
                        payButton()
                    }
                }
            else
                Column {
                    stack(Modifier.weight(1f)) {
                        basket()
                        catalog(true)
                    }
                    payButton()
                }
        }
    }

    @Composable
    fun payment() {
        var method by remember { mutableStateOf(methods.first()) }
        var currency by remember { mutableStateOf("NIO") }
        if (items.any { it.archived || (cart[it.id] ?: 0) > it.stock } || cart.isEmpty()) {
            note("Cambió el inventario. Vuelve a Caja y revisa las cantidades.", amber)
            action("Volver a Caja") { back() }
            return
        }
        var customer by remember { mutableStateOf("") }
        val base = total
        val dollars = currency == "USD"
        val due = if (dollars && rate > 0) usd(base, rate) else if (dollars) 0 else base
        var cash by remember(currency, method, due) { mutableStateOf("") }
        panel(true) {
            note("TOTAL A COBRAR", mint)
            Text(money(due, currency), fontSize = 30.sp, fontWeight = FontWeight.Bold)
            if (dollars && rate > 0)
                note("US$ 1 = C$ ${rateText(rate)} · Lista ${money(base)}", mint)
            items.forEach {
                Text(
                    "${cart[it.id]} × ${it.name} · ${money(lineTotal(it))}${discounts[it.id]?.let {bp->" (−"+percent(bp)+")"}.orEmpty()}"
                )
            }
        }
        choices(
            listOf("C$ · Córdobas", "US$ · Dólares"),
            if (dollars) "US$ · Dólares" else "C$ · Córdobas",
        ) {
            currency = if (it.startsWith("US")) "USD" else "NIO"
            if (currency == "USD" && method !in methods) method = "Efectivo"
        }
        if (dollars) {
            if (rate == 0L) {
                note(
                    "El administrador debe indicar los córdobas por dólar en Ajustes → Tipo de cambio.",
                    amber,
                )
                return
            }
            if (due == 0L) {
                note("El total es inferior a un centavo de dólar. Cobra en córdobas.", amber)
                return
            }
            note(
                "Se registrarán ${money(nio(due,rate))} en el total diario, tras redondear a centavos de dólar."
            )
        }
        field(
            if (method == CREDIT) "Nombre para el crédito"
            else "Nombre de la clienta o cliente (opcional)",
            customer,
        ) {
            customer = it
        }
        if (admin && customer.isNotBlank()) {
            val names =
                sales
                    .map { it.client }
                    .distinctBy(::canonical)
                    .filter { it.contains(customer.trim(), true) && it != customer }
                    .take(4)
            if (names.isNotEmpty()) choices(names, "") { customer = it }
        }
        choices(methods, method) { method = it }
        if (!dollars) choices(listOf(MIXED, CREDIT), method) { method = it }
        val paid = cents(cash)
        if (method == methods.first()) {
            field(if (dollars) "Efectivo recibido US$" else "Efectivo recibido C$", cash, true) {
                cash = it
            }
            TextButton({ cash = due.toBigDecimal().movePointLeft(2).toPlainString() }) {
                Text("Importe exacto")
            }
            if (paid >= due) title("Cambio · ${money(paid-due,currency)}")
            else if (cash != "") note("Efectivo insuficiente o inválido", amber)
        } else if (method == MIXED) {
            field("Parte exacta en efectivo · C$", cash, true) { cash = it }
            if (paid in 1 until due) title("Transferencia · " + money(due - paid))
            note("Verifica la transferencia antes de confirmar.")
        } else if (method == CREDIT)
            note(
                "Se creará una cuenta por cobrar por el total. Registra abonos en Ventas → Cuentas."
            )
        else note("Verifica el pago externamente. Aquí solo se registra el método.")
        val valid =
            when (method) {
                MIXED -> paid in 1 until due
                CREDIT -> customer.isNotBlank()
                "Efectivo" -> paid >= due
                else -> true
            }
        action("Confirmar venta", !busy && due > 0 && valid) {
            val snapshot = cart.toMap()
            val cuts = discounts.toMap()
            val name = customer.trim()
            val key = token
            val mode = method
            val code = currency
            val exchange = rate
            task {
                ticket = d.charge(me, key, snapshot, mode, paid, base, code, exchange, cuts, name)
                returnTo = ""
                detail = "Comprobante"
                clearBasket()
                query = ""
                scanned = ""
            }
        }
    }

    @Composable
    fun receipt() {
        val s = ticket!!
        panel {
            val style = remember { invoiceStyle(host) }
            invoiceHeader(style)
            title(s.caption())
            if (s.client.isNotBlank()) Text("Cliente · " + s.client)
            note("${date(s.date)} · ${s.actor}")
            HorizontalDivider()
            note("Cant. × Producto · Precio unitario e importe")
            Text(s.cleanDetail().replace("\n", "\n".repeat(style.spacing + 1)))
            HorizontalDivider()
            title(money(s.total, s.currency))
            if (s.currency == "USD") note("${money(s.totalNio)} · US$ 1 = C$ ${rateText(s.rate)}")
            Text(s.method)
            if (s.breakdown().isNotEmpty()) Text(s.breakdown())
            if (!s.returned() && s.method == methods.first())
                note(
                    "Recibido ${money(s.received,s.currency)} · Cambio ${money(s.received-s.total,s.currency)}"
                )
        }
        action(if (tab == "Caja") "Nueva venta" else "Volver al historial") { back() }
        PrintReceipt(s)
        TextButton({ detail = "Editar factura" }, enabled = !busy) {
            Text("Editar diseño de factura")
        }
        if (admin && tab == "Ventas" && !s.returned()) refundPanel(s)
    }

    @Composable
    fun report() {

        val today = sales.filter { stamp(it.date).toLocalDate() == day }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ day = day.minusDays(1) }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Anterior")
            }
            title(day.format(DateTimeFormatter.ofPattern("dd/MM/yyyy")))
            IconButton({ day = day.plusDays(1) }, enabled = day < LocalDate.now()) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, "Siguiente")
            }
            TextButton({ day = LocalDate.now() }) { Text("Hoy") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilledTonalButton({ detail = "Panel principal" }, Modifier.weight(1f)) {
                Text("Panel principal")
            }
            OutlinedButton({ detail = "Cuentas" }, Modifier.weight(1f)) { Text("Cuentas") }
        }
        val nioSales = today.filter { it.currency == "NIO" }
        val usdSales = today.filter { it.currency == "USD" }
        panel(true) {
            note("TOTAL DEL DÍA · ${today.count { !it.returned() }} VENTAS", mint)
            Text(money(today.sumOf { it.totalNio }), fontSize = 28.sp, fontWeight = FontWeight.Bold)
            HorizontalDivider(color = mint.copy(alpha = .35f))
            if (today.any { it.returned() })
                note(
                    "Devoluciones ya restadas · " +
                        money(-today.filter { it.returned() }.sumOf { it.totalNio }),
                    mint,
                )
            Text("Córdobas   ${money(nioSales.sumOf{it.total})}")
            Text("Dólares   ${money(usdSales.sumOf{it.total},"USD")}")
            note("Equivalen a ${money(usdSales.sumOf{it.totalNio})} incluidos en el total.", mint)
        }
        panel {
            title("Métodos de pago")
            tenders.forEach { m ->
                Text(m, fontWeight = FontWeight.Bold)
                note(
                    "${money(nioSales.sumOf{it.byMethod(m)})}   ·   ${money(usdSales.filter{it.method==m}.sumOf{it.total},"USD")}"
                )
            }
        }
        panel {
            title("Consultas")
            listOf(
                    "Facturas" to "Facturas, reimpresión y devoluciones",
                    "Clientes" to "Registro de clientes",
                    "Ganancias" to "Ganancias por fecha y producto",
                    "Historial de cortes" to "Historial de cortes de caja",
                )
                .forEach { (route, label) ->
                    FilledTonalButton(
                        {
                            historySearch = ""
                            detail = route
                        },
                        Modifier.fillMaxWidth(),
                    ) {
                        Text(label)
                    }
                }
        }
        if (cloud.connected)
            OutlinedButton({ detail = "Todas las cajas" }, Modifier.fillMaxWidth()) {
                Text("Todas las cajas")
            }
        val saved = closures.find { it.day == day.toString() }
        panel {
            val spent = saved?.spent ?: dailyExpenses().sumOf { it.amount }
            title(
                "Efectivo esperado · " +
                    money(cashDue(today, spent) + log5.daily(day.toString()).cashFlow())
            )
            OutlinedButton({ detail = "Salidas de dinero" }, Modifier.fillMaxWidth()) {
                Text("Salidas de dinero · " + money(spent))
            }
        }
        saved?.let { note("Día cerrado · " + it.balance()) }
        action(if (saved == null) "Cerrar el día" else "Ver cierre del día") {
            returnTo = ""
            detail = "Cierre de caja"
        }
        title("Movimientos del día")
        if (today.isEmpty()) note("Sin movimientos en esta fecha.")
        showBills(today, "")
    }
}

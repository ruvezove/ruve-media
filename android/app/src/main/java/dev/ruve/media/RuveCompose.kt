package dev.ruve.media

import android.animation.ValueAnimator
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.dismiss as dismissAction
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

object RuveCompose {
    @JvmStatic fun install(activity: ComponentActivity, actions: UiActions): UiSink {
        val position = mutableIntStateOf(-1)
        val volume = mutableIntStateOf(-1)
        var model by mutableStateOf(Model(JSONObject(), null, null, emptyMap(), position, volume))
        var staticKey = ""
        activity.setContent { RuveApp(model) { op, value -> actions.run(op, value) } }
        return UiSink { json, cover, wallpaper, thumbs ->
            val parsed = runCatching { JSONObject(json) }.getOrElse { JSONObject() }
            val nextPosition = parsed.optInt("position", -1)
            val nextVolume = parsed.optInt("volume", -1)
            parsed.remove("position"); parsed.remove("volume")
            val nextKey = parsed.toString()
            val thumbnails = thumbs?.toMap().orEmpty()
            activity.runOnUiThread {
                position.intValue = nextPosition
                volume.intValue = nextVolume
                // Transport polling must not invalidate the background, tabs or artwork.
                if (nextKey != staticKey || model.art !== cover || model.wall !== wallpaper || model.thumbnails != thumbnails) {
                    staticKey = nextKey
                    model = Model(parsed, cover, wallpaper, thumbnails, position, volume)
                }
            }
        }
    }
}

private typealias Dispatch = (String, String) -> Unit
private const val NOW = "now"
private const val HISTORY = "history"
private const val PRESENT = "present"
private const val CLIP = "clipboard"
private const val FILES = "files"
private const val YASB = "yasb"
private const val MONITOR = "monitor"
private const val FINDPHONE = "findPhone"
private const val SMS = "sms"
private const val CONTACTS = "contacts"
private const val NOTICES = "phoneNotices"
private const val SETTINGS = "settings"
private const val PCS = "pcs"
private const val MODULES = "modules"

private data class Item(val id: String, val label: String, val route: String = "", val active: Boolean = false, val mode: String = "", val ip: String = "")
private data class Model(val raw: JSONObject, val art: Bitmap?, val wall: Bitmap?, val thumbnails: Map<String, Bitmap>, val position: IntState, val volume: IntState) {
    fun str(key: String, fallback: String = "") = if (raw.isNull(key)) fallback else raw.optString(key, fallback)
    fun int(key: String, fallback: Int = -1) = when (key) {
        "position" -> position.intValue
        "volume" -> volume.intValue
        else -> raw.optInt(key, fallback)
    }
    fun bool(key: String, fallback: Boolean = false) = raw.optBoolean(key, fallback)
    fun items(key: String): List<Item> {
        val a = raw.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            a.optJSONObject(i)?.let { obj ->
                val id = obj.optString("id")
                if (id.isBlank()) null else Item(id, obj.optString("label", obj.optString("title")), obj.optString("route"), obj.optBoolean("active"), obj.optString("mode"), if (obj.isNull("ip")) "" else obj.optString("ip"))
            }
        }.distinctBy { it.id }
    }
}
private val Black = Color(0xFF060609)
private val Panel = Color(0xFF141518)
private val Raised = Color(0xFF23252B)
private val Fg = Color(0xFFF6F7FA)
private val Soft = Color(0xFFC2C6D0)
private val BaselineAccent = Color(0xFFD3E2FF)
private val QuietOutline = Color(0xFF5A606F)
private val Warning = Color(0xFFFFCEB5)
private val Outer = RoundedCornerShape(24.dp)

@Composable private fun RuveApp(m: Model, dispatch: Dispatch) {
    val color = m.int("accent", 0xff717d98.toInt())
    val scheme = remember(color) { darkColorScheme(
        primary = tint(Color(color)), onPrimary = Color(0xFF141A24),
        secondary = BaselineAccent, onSecondary = Color(0xFF151A21),
        background = Black, onBackground = Fg, surface = Panel, onSurface = Fg,
        surfaceVariant = Raised, onSurfaceVariant = Soft, outline = QuietOutline,
        error = Color(0xFFFFB4A9), onErrorContainer = Color(0xFFFFDAD6)
    ) }
    var page by rememberSaveable { mutableStateOf(MODULES) }
    var pop by rememberSaveable { mutableStateOf("") }
    var popPc by rememberSaveable { mutableStateOf("") }
    var popRoute by rememberSaveable { mutableStateOf("") }
    val route = m.str("routeStamp", m.str("routeId"))
    val sourceFocus = remember { FocusRequester() }
    var restoreSourceFocus by remember { mutableStateOf(false) }
    LaunchedEffect(pop, page) {
        if (pop.isBlank() && page == NOW && restoreSourceFocus) {
            restoreSourceFocus = false
            runCatching { sourceFocus.requestFocus() }
        }
    }
    var popSeek by rememberSaveable { mutableStateOf("") }
    val seekKey = m.str("seekKey")
    val show: (String) -> Unit = { popRoute = route; popSeek = seekKey; pop = it }
    LaunchedEffect(seekKey) { if (pop == "repeat" && popSeek != seekKey) pop = "" }
    LaunchedEffect(route) {
        if (popRoute != route) pop = ""
        if (page == HISTORY) {
            dispatch("history-close", "")
            if (m.bool("paired")) dispatch("history-open", "")
        }
    }

    fun navigate(next: String) {
        if (page == next || !ModuleNav.accepts(page, next)) return
        if (page == HISTORY) dispatch("history-close", "")
        page = next
        if (next == HISTORY) dispatch("history-open", "")
    }

    val paired = m.bool("paired")
    val adding = m.bool("adding")
    val bt = m.items("btChoices")
    val btKey = bt.joinToString("|") { it.id }
    var dismissedBt by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(paired, adding) {
        if ((adding || !paired) && page == HISTORY) navigate(NOW)
    }
    LaunchedEffect(page, route, paired, adding) {
        dispatch(if (page == PRESENT && !adding) "presentation-open" else "presentation-close", "")
    }
    LaunchedEffect(page, route, adding) {
        dispatch(if (page == CLIP && !adding) "clipboard-open" else "clipboard-close", "")
        dispatch(if (page == FILES && !adding) "files-open" else "files-close", "")
        dispatch(if (page == FILES && !adding) "sftp-open" else "sftp-close", "")
        dispatch(if (page == YASB && !adding) "yasb-open" else "yasb-close", "")
        dispatch(if (page == MONITOR && !adding) "monitor-open" else "monitor-close", "")
        dispatch(if (page == CONTACTS && !adding) "contacts-open" else "contacts-close", "")
        dispatch(if (page == NOTICES && !adding) "notices-open" else "notices-close", "")
    }
    LaunchedEffect(btKey) {
        if (btKey.isBlank()) dismissedBt = ""
    }
    val backDestination = ModuleNav.back(page)
    val btDialog = bt.isNotEmpty() && dismissedBt != btKey
    BackHandler(pop.isEmpty() && !btDialog && (backDestination != null || adding)) {
        if (adding) dispatch("pc-cancel", "")
        else if (backDestination != null) navigate(backDestination)
    }
    DisposableEffect(Unit) { onDispose { dispatch("history-close", ""); dispatch("presentation-close", ""); dispatch("clipboard-close", ""); dispatch("files-close", ""); dispatch("sftp-close", ""); dispatch("yasb-close", ""); dispatch("monitor-close", "") } }

    val stateHolder = rememberSaveableStateHolder()
    val motion = ValueAnimator.areAnimatorsEnabled()
    val screen = if (adding) "add" else if (!paired && page == NOW) "pair" else page
    val root = ModuleNav.main(page) || adding
    val media = ModuleNav.media(page) && !adding
    MaterialTheme(colorScheme = scheme) {
        Scaffold(
            containerColor = Black,
            contentWindowInsets = if (root || media) WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal) else WindowInsets.safeDrawing,
            bottomBar = {
                if (root || media) NavigationBar(containerColor = Panel, contentColor = Fg, tonalElevation = 0.dp) {
                    val tabs = if (root) listOf(Triple(PCS, "Компьютеры", "pc"), Triple(MODULES, "Модули", "modules"))
                        else listOf(Triple(NOW, "Пульт", "play"), Triple(SETTINGS, "Настройки", "settings"))
                    tabs.forEach { (key, label, icon) ->
                        val selected = (if (adding) PCS else if (page == HISTORY) NOW else page) == key
                        NavigationBarItem(
                            selected = selected, enabled = !m.bool("pairing"),
                            onClick = {
                                if (adding) dispatch("pc-cancel", "")
                                pop = ""; navigate(key)
                            },
                            icon = { Glyph(icon, if (selected) MaterialTheme.colorScheme.primary else Soft, Modifier.size(23.dp)) },
                            label = { Text(label, maxLines = 2, softWrap = true, style = MaterialTheme.typography.labelMedium) },
                            colors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = .17f))
                        )
                    }
                }
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                if (paired && !adding && page == NOW) key(route) { Backdrop(m.wall, m.art, scheme.primary) }
                Column(Modifier.fillMaxSize()) {
                    if (m.bool("findPhoneRinging")) Pane {
                        Text("Телефон звонит", modifier = Modifier.semantics { heading() })
                        Primary("Остановить звонок") { dispatch("findphone-stop", m.str("routeStamp")) }
                    }
                    when {
                        adding -> ModuleBack("Компьютеры", "Назад к компьютерам") { dispatch("pc-cancel", "") }
                        page == HISTORY -> ModuleBack("Медиа", "Назад к плееру") { navigate(NOW) }
                        media -> ModuleBack("Медиа", "Назад к модулям") { navigate(MODULES) }
                        page in listOf(PRESENT, CLIP, FILES, YASB, MONITOR, SMS, FINDPHONE, CONTACTS, NOTICES) -> ModuleBack("Модули", "Назад к модулям") { navigate(MODULES) }
                    }
                    Crossfade(screen, modifier = Modifier.weight(1f).fillMaxWidth(), animationSpec = tween(if (motion) 210 else 0), label = "Навигация") { destination ->
                        stateHolder.SaveableStateProvider(destination) {
                            Column(Modifier.fillMaxSize()) {
                                if (destination == NOW && pop.isEmpty() && m.str("offline").isNotBlank()) OfflineBanner(m.str("offline"))
                                Box(Modifier.weight(1f)) {
                                    when (destination) {
                                        "add" -> PairScreen(m, true, dispatch, dialog = show)
                                        "pair" -> PairScreen(m, false, dispatch, dialog = show)
                                        PCS -> Computers(m, dispatch) { id -> if (page == PCS) { popPc = id; show("forget") } }
                                        MODULES -> Modules(::navigate)
                                        HISTORY -> History(m)
                                        PRESENT -> PresentationPage(m) { key, value -> if (page == PRESENT && !adding) dispatch(key, value) }
                                        CLIP -> ClipboardPage(m) { op, value -> if (page == CLIP && !adding) dispatch(op, value) }
                                        FINDPHONE -> FindPhonePage(m, dispatch)
                                        MONITOR -> MonitorPage(m)
                                        SMS -> SmsPage()
                                        NOTICES -> if (page == NOTICES && !adding) PhoneNoticePage(m, dispatch)
                                        CONTACTS -> ScrollPage {
                                            val current = page == CONTACTS && !adding
                                            LocalContactsModule(current)
                                            if (current) RemoteContactsPanel(
                                                m.bool("contactsRemoteReady"), m.bool("contactsSharing"), m.str("contactsShareStatus"),
                                                m.str("routeStamp"), m.items("pcs").firstOrNull { it.active }?.label.orEmpty(), dispatch)
                                        }
                                        YASB -> YasbPage(m) { op, value -> if (page == YASB && !adding) dispatch(op, value) }
                                        FILES -> FilesPage(m) { op, value -> if (page == FILES && !adding) dispatch(op, value) }
                                        SETTINGS -> Settings(m, dispatch, dialog = show)
                                        else -> NowPlaying(m, dispatch, ::navigate, show, sourceFocus)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (bt.isNotEmpty() && dismissedBt != btKey) {
            ItemDialog("Сопряжённый компьютер", bt, onCancel = { dismissedBt = btKey }) {
                dismissedBt = btKey
                dispatch("bt", it.id)
            }
        } else if (pop.isNotBlank() && popRoute == route) {
            Modal(pop, m, popRoute, popSeek, popPc, dismiss = { if (pop == "source") restoreSourceFocus = true; pop = "" }, dispatch = dispatch)
        }
    }
}

private fun tint(raw: Color): Color {
    return Color(.68f + raw.red * .30f, .70f + raw.green * .28f, .75f + raw.blue * .24f, 1f)
}

@Composable private fun Backdrop(image: Bitmap?, cover: Bitmap?, accent: Color) {
    val motion = ValueAnimator.areAnimatorsEnabled()
    val opacity = remember { Animatable(0f) }
    var shown by remember { mutableStateOf<Bitmap?>(null) }
    var outgoing by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(image, motion) {
        if (image == null || image.isRecycled) {
            shown = null; outgoing = null; opacity.snapTo(0f)
        } else {
            outgoing = if (motion && shown !== image) shown else null
            shown = image
            if (motion) {
                opacity.snapTo(0f)
                opacity.animateTo(1f, tween(430))
                outgoing = null
            } else opacity.snapTo(1f)
        }
    }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(accent.copy(alpha = .12f), Black))))
        val softCover by produceState<Bitmap?>(null, image, cover) {
            value = null
            val source = cover
            if (image == null && source != null && !source.isRecycled) {
                value = withContext(Dispatchers.Default) { runCatching { WallpaperLayer.softBitmap(source) }.getOrNull() }
            }
        }
        if (image == null) softCover?.let { art ->
            Image(art.asImageBitmap(), null, Modifier.matchParentSize().graphicsLayer { alpha = .47f }, contentScale = ContentScale.Crop)
        }
        outgoing?.takeIf { image != null && !it.isRecycled }?.let { current ->
            Image(current.asImageBitmap(), null, Modifier.matchParentSize().graphicsLayer { alpha = (1f-opacity.value) * .59f }, contentScale = ContentScale.Crop)
        }
        shown?.takeIf { image != null && !it.isRecycled }?.let { current ->
            Image(current.asImageBitmap(), null, Modifier.matchParentSize().graphicsLayer { alpha = opacity.value * .59f }, contentScale = ContentScale.Crop)
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Black.copy(alpha = .18f), Black.copy(alpha = .70f)))))
    }
}

@Composable private fun OfflineBanner(text: String) {
    Surface(color = Color(0xFF342920), contentColor = Warning, shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp))
    }
}

@Composable private fun Header(title: String, description: String = "") {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, color = Fg, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
        if (description.isNotBlank()) Text(description, color = Soft, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable private fun ScrollPage(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 840.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content
        )
    }
}

@Composable private fun Pane(outline: Boolean = false, translucent: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val modifier = if (outline) Modifier.border(1.dp, QuietOutline.copy(alpha = .65f), Outer) else Modifier
    Surface(modifier.fillMaxWidth(), color = Panel.copy(alpha = if (translucent) .80f else .97f), shape = Outer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable private fun Primary(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = RoundedCornerShape(14.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
        Text(label, modifier = Modifier.padding(vertical = 1.dp))
    }
}

@Composable private fun Choice(label: String, enabled: Boolean = true, emphasized: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick, enabled = enabled, shape = RoundedCornerShape(14.dp),
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 13.dp, vertical = 11.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = if (emphasized) MaterialTheme.colorScheme.primary else Fg,
            disabledContentColor = Soft.copy(alpha = .76f))) { Text(label) }
}

@Composable private fun Detail(text: String) {
    if (text.isNotBlank()) Text(text, style = MaterialTheme.typography.bodyMedium, color = Soft)
}

@Composable private fun PairScreen(m: Model, adding: Boolean, dispatch: Dispatch, dialog: (String) -> Unit) {
    var nickname by rememberSaveable { mutableStateOf<String?>(null) }
    val suggested = m.str("pairLabel", "Мой Android").ifBlank { "Мой Android" }
    ScrollPage {
        Header(if (adding) "Добавить компьютер" else "Подключить компьютер",
            "Включи доступ в Ruve Media на ПК, открой QR и подтверди запрос в Windows.")
        Pane(outline = true) {
            Text("Сопряжение", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            val busy = m.bool("pairing")
            val preview = m.str("pairPreview")
            if (!adding) Detail("Это отдельная установка Ruve Media. Старый Preview и его данные останутся на месте. Для новой пары выберите отдельный компьютер или свободный способ подключения; не сбрасывайте старую пару.")
            Detail(m.str("status"))
            Detail("Поиск телефона включён для сопряжённых ПК по умолчанию. Когда Ruve Media открыт, разрешённый ПК может подать звуковой сигнал и увидеть заряд. Отключение: Модули → Поиск телефона.")
            if (preview.isNotBlank()) Detail(preview)
            OutlinedTextField(
                (nickname ?: suggested), { nickname = it.take(40) },
                label = { Text("Имя телефона") }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth()
            )
            if (m.bool("pairReady")) Primary("Подключить выбранный ПК", !busy) { dispatch("pair", nickname.orEmpty().ifBlank { suggested }) }
            Primary("Сканировать QR", !busy) {

                dispatch("qr", "")
            }
            Choice("Выбрать файл с QR", !busy) { dispatch("file", "") }
            Choice("Ввести адрес и код", !busy) { dialog("manual") }
            Choice("Вставить код RM1", !busy) { dialog("rm1") }
        }
        Detail("Для Bluetooth сначала свяжи телефон и компьютер в системных настройках, затем используй код из Ruve Media на ПК.")
    }
}


@Composable private fun NowPlaying(m: Model, send: Dispatch, navigate: (String) -> Unit, dialog: (String) -> Unit, sourceFocus: FocusRequester) {
    ScrollPage {
        Header("Сейчас играет", m.str("status"))
        if (m.bool("wallpaperOn") && m.wall == null) Detail(m.str("wallpaperHint"))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val wide = maxWidth >= 620.dp && LocalDensity.current.fontScale < 1.5f
            if (wide) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1.15f)) { PlayerCard(m, send, dialog, sourceFocus) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        VolumeCard(m, send); DeviceActions(m, dialog, send)
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    PlayerCard(m, send, dialog, sourceFocus)
                    Spacer(Modifier.height(10.dp))
                    DeviceActions(m, dialog, send)
                    VolumeCard(m, send)
                }
            }
        }
        Choice("Недавние треки") { navigate(HISTORY) }
    }
}

@Composable private fun ModuleBack(label: String, accessibility: String, back: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back, modifier = Modifier.size(48.dp).semantics { contentDescription = accessibility }) {
            Glyph("back", MaterialTheme.colorScheme.onSurface, Modifier.size(22.dp))
        }
        Text(label, style = MaterialTheme.typography.titleSmall, color = Soft)
    }
}

@Composable private fun Modules(open: (String) -> Unit) {
    ScrollPage {
        Header("Модули")
        Text("Обмен данными и файлами", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        ModuleTile("Буфер", "Отправить или получить текст", "clipboard") { open(CLIP) }
        ModuleTile("Файлы", "Передать файл выбранному ПК", "files") { open(FILES) }
        Text("Уведомления и связь", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        ModuleTile("Уведомления телефона", "Сигналы на ПК без текста уведомлений", "files") { open(NOTICES) }
        ModuleTile("SMS", "История SMS на ПК", "files") { open(SMS) }
        Text("Полезное", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        ModuleTile("Поиск телефона", "Подать звуковой сигнал с сопряжённого ПК", "pc") { open(FINDPHONE) }
        ModuleTile("Синхронизация контактов", "Выбрать и искать контакты только на телефоне", "pc") { open(CONTACTS) }
        Text("Удалённое управление", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        ModuleTile("Медиа", "Управление воспроизведением", "play") { open(NOW) }
        ModuleTile("Презентации", "Листать слайды на компьютере", "slides") { open(PRESENT) }
        ModuleTile("Мониторинг ПК", "Процессор, память, сеть и питание", "yasb") { open(MONITOR) }
        ModuleTile("Интеграция к YASB", "Настроить карусель виджетов", "yasb") { open(YASB) }
    }
}

@Composable private fun ModuleTile(label: String, description: String, icon: String, open: () -> Unit) {
    Surface(onClick = open, modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp), shape = Outer, color = Panel) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(Raised), contentAlignment = Alignment.Center) {
                Glyph(icon, MaterialTheme.colorScheme.primary, Modifier.size(21.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(label, style = MaterialTheme.typography.titleMedium)
                Detail(description)
            }
            Glyph("forward", Soft, Modifier.size(19.dp))
        }
    }
}

@Composable private fun ModulePeer(m: Model, message: String) {
    Pane {
        val pc=m.items("pcs").firstOrNull { it.active }
        Text(pc?.label ?: "ПК не выбран", style = MaterialTheme.typography.titleMedium)
        Detail(message)
    }
}

@Composable private fun PresentationPage(m: Model, send: Dispatch) {
    val status = m.str("presentationStatus")
    val provider = when(m.str("presentationProvider")) {
        "powerpoint" -> "PowerPoint"
        "libreoffice" -> "LibreOffice Impress"
        else -> ""
    }
    val key = m.str("presentationKey")
    ScrollPage {
        Header("Презентации")
        ModulePeer(m, when (status) {
            "ready" -> if (provider.isBlank()) "Активный показ" else "Активный показ · " + provider
            "offline", "unpaired" -> "Нет связи с ПК"
            "checking" -> "Проверяю подключение"
            "disabled", "old", "unsupported", "auth" -> "Команда недоступна"
            else -> "Нет активного показа"
        })
        Pane {
            val current = m.int("presentationPosition")
            val count = m.int("presentationCount")
            Text(if (status == "ready" && current in 1..count) "Слайд " + current + " из " + count else "Перелистывание",
                style = MaterialTheme.typography.titleLarge)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val horizontal = maxWidth >= 360.dp && LocalDensity.current.fontScale < 1.35f
                if (horizontal) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SlideButton("Предыдущий", "prev", Modifier.weight(1f)) { send("presentation-previous", key) }
                    SlideButton("Следующий", "next", Modifier.weight(1f)) { send("presentation-next", key) }
                } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SlideButton("Предыдущий", "prev", Modifier.fillMaxWidth()) { send("presentation-previous", key) }
                    SlideButton("Следующий", "next", Modifier.fillMaxWidth()) { send("presentation-next", key) }
                }
            }
            Detail(m.str("presentationFeedback"))
        }
    }
}

@Composable private fun ClipboardPage(m: Model, send: Dispatch) {
    val route = m.str("routeStamp", m.str("routeId"))
    val available = m.bool("clipboardAvailable")
    var draft by remember(route) { mutableStateOf("") }
    val seq = m.int("clipboardDraftSeq")
    var seen by remember(route) { mutableIntStateOf(seq) }
    LaunchedEffect(route, seq) {
        if (seq != seen) { seen = seq; draft = m.str("clipboardDraft") }
    }
    ScrollPage {
        Header("Буфер")
        ModulePeer(m, m.str("clipboardStatus").ifBlank { if (available) "Передача текста вручную" else "Передача текста недоступна" })
        Pane {
            Text("Отправка", style = MaterialTheme.typography.titleMedium)
            Choice("Вставить из буфера телефона", available) { send("clipboard-read-local", "") }
            OutlinedTextField(draft, { draft = it.take(32768) }, label = { Text("Текст для ПК") },
                modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 6)
            val fits = draft.toByteArray(Charsets.UTF_8).size <= 32768
            if (!fits) Detail("Размер текста больше 32 КиБ.")
            Primary("Отправить текст на ПК", available && fits && draft.isNotEmpty()) { send("clipboard-send", draft) }
        }
        Pane {
            Text("Получение", style = MaterialTheme.typography.titleMedium)
            Choice("Получить текст с ПК", available) { send("clipboard-request", "") }
            val received = m.str("clipboardText")
            if (received.isNotEmpty()) {
                OutlinedTextField(received, {}, readOnly = true, label = { Text("Полученный текст") }, modifier = Modifier.fillMaxWidth(), maxLines = 6)
                Primary("Применить в буфере телефона", available && route.isNotBlank()) { send("clipboard-apply", route) }
            }
            Choice("Очистить здесь", draft.isNotEmpty() || received.isNotEmpty()) {
                draft = ""; send("clipboard-clear", "")
            }
        }
    }
}

@Composable private fun YasbPage(m: Model, send: Dispatch) {
    val revision = m.str("yasbRevision")
    val confirmed = m.raw.opt("yasbPowerEnabled") as? Boolean
    val busy = m.bool("yasbBusy")
    val validRevision = revision.isNotBlank() && revision.length <= 128 && revision.none { it == '|' || it.isISOControl() }
    val enabled = m.bool("yasbAvailable") && validRevision && confirmed != null && !busy
    ScrollPage {
        Header("Интеграция к YASB")
        ModulePeer(m, m.str("yasbStatus").ifBlank { "Интеграция с YASB недоступна" })
        Pane {
            Text("Питание в карусели", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() })
            Detail("Меняет только видимость плитки «Питание». Не выключает компьютер.")
            if (confirmed != null) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(if (confirmed) "Плитка видна" else "Плитка скрыта", Modifier.weight(1f))
                    Switch(checked = confirmed, enabled = enabled,
                        onCheckedChange = { value ->
                            if (enabled && value != confirmed) send("yasb-set", revision + "|" + if (value) "1" else "0")
                        }, modifier = Modifier.semantics { contentDescription = "Питание в карусели" })
                }
            } else Detail("Состояние не подтверждено.")
            if (busy) Detail("Ожидаю подтверждение от ПК…")
        }
    }
}

@Composable private fun SftpPane(m: Model, send: Dispatch) {
    val available = m.bool("sftpAvailable")
    val busy = m.bool("sftpBusy")
    val pending = m.bool("sftpPending")
    val connected = m.bool("sftpConnected")
    val route = m.str("routeStamp")
    fun action(op: String, value: String = "") = send(op, route + "|" + value)
    val path = m.str("sftpPath", "/")
    var candidate by remember(route, path, connected) { mutableStateOf<Item?>(null) }
    var revoke by remember(route) { mutableStateOf(false) }
    Pane {
        Text("SFTP · только чтение", style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() })
        Detail(m.str("sftpGateStatus").ifBlank { m.str("sftpStatus").ifBlank {
            if (available) "Запрос подтверждается на ПК." else "Доступно для сопряжённого ПК через LAN или Tailscale."
        } })
        if (!connected) Choice("Проверить доступность", m.bool("sftpCanCheck")) { action("sftp-refresh") }
        if (connected) {
            if (path == "/") {
                Text("Разрешённые папки", style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() })
                Detail("Папки, которые выбрали на ПК. Системные диски и остальные папки не показываются.")
            } else Text(path)
            if (path != "/") Choice("На уровень выше", available && !busy) {
                action("sftp-list", path.substringBeforeLast('/').ifBlank { "/" })
            }
            val rows = m.raw.optJSONArray("sftpRows")
            if (rows == null || rows.length() == 0) Detail(
                if (path == "/") "Сейчас нет разрешённых папок." else "В этой папке нет доступных файлов.")
            else for (i in 0 until rows.length()) {
                val item = rows.optJSONObject(i) ?: continue
                val name = item.optString("name")
                val child = item.optString("path")
                if (name.isBlank() || child.isBlank()) continue
                val directory = item.optBoolean("dir")
                if (path == "/" && !directory) continue
                Choice((if (path == "/") "" else if (directory) "Папка: " else "Файл: ") + name, available && !busy) {
                    if (directory) action("sftp-list", child) else candidate = Item(child, name)
                }
            }
        } else if (pending) Primary("Подключиться", available && !busy) { action("sftp-connect", "") }
        else Primary("Запросить доступ", available && !busy) { action("sftp-request", "") }
        if (pending || connected || busy) Choice(if (busy) "Отменить" else "Закрыть сессию") { action("sftp-disconnect", "") }
        Choice("Отозвать доступ SFTP", available && !busy) { revoke = true }
    }
    candidate?.let { item ->
        Confirm("Скачать файл?", item.label, "Скачать и выбрать место", available && connected && !busy,
            { candidate = null }) { action("sftp-download", item.id) }
    }
    if (revoke) Confirm("Отозвать доступ SFTP?", "Действующий доступ будет закрыт. Для нового подключения нужно подтверждение на ПК.",
        "Отозвать доступ", available && !busy, { revoke = false }) { action("sftp-revoke", "") }
}

@Composable private fun FilesPage(m: Model, send: Dispatch) {
    val available = m.bool("filesAvailable")
    val busy = m.bool("fileBusy")
    val incoming = m.str("incomingFileId")
    val name = m.str("incomingFileName")
    val progress = m.int("fileProgress")
    ScrollPage {
        Header("Файлы")
        ModulePeer(m, m.str("fileStatus").ifBlank { if (available) "До " + (m.int("fileMaxBytes") / 1048576) + " МиБ на файл" else "Передача файлов недоступна" })
        Pane {
            Text("Отправка", style = MaterialTheme.typography.titleMedium)
            Detail(m.str("outgoingFileName"))
            Primary("Выбрать файл для ПК", available && !busy) { send("file-pick", "") }
            Detail("Файл выбирается в системном окне. Получатель подтверждает сохранение на ПК.")
        }
        Pane {
            Text("Получение", style = MaterialTheme.typography.titleMedium)
            if (name.isNotBlank() && incoming.isNotBlank()) {
                Text(name)
                val bytes = m.str("incomingFileSize").toLongOrNull() ?: -1L
                if (bytes >= 0) Detail(android.text.format.Formatter.formatFileSize(androidx.compose.ui.platform.LocalContext.current, bytes))
                Primary("Сохранить файл…", available && !busy) { send("file-save", incoming) }
            } else Detail("Нет предложения от ПК.")
        }
        if (busy || incoming.isNotBlank()) Pane {
            if (busy && progress in 0..100) {
                LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                Detail(progress.toString() + " %")
            } else if (busy) Detail("Подготовка передачи…")
            Choice("Отменить передачу") { send("file-cancel", "") }
        }
        SftpPane(m, send)
    }
}

@Composable private fun SlideButton(label:String, icon:String, modifier:Modifier, run:()->Unit){
    Button(run, modifier=modifier.heightIn(min=84.dp), shape=RoundedCornerShape(19.dp),
        contentPadding=PaddingValues(horizontal=16.dp, vertical=14.dp)){
        Glyph(icon, MaterialTheme.colorScheme.onPrimary, Modifier.size(21.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, style=MaterialTheme.typography.titleLarge)
    }
}

@Composable private fun PlayerCard(m: Model, send: Dispatch, dialog: (String) -> Unit, sourceFocus: FocusRequester) {
    Pane(translucent = true) {
        Artwork(m, send) { if (m.art != null) dialog("art") }
        Text(m.str("title").ifBlank { "Нет активного трека" }, color = Fg, style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
        Detail(m.str("artist"))
        val seekKey = m.str("seekKey")
        SeekControls(m, send, seekKey)
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val low = maxWidth < 216.dp
            if (low) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MainTransport(m, send, false)
                    ActionIcon("stop", "Остановить", m.bool("canStop")) { send("stop", m.str("seekKey")) }
                }
            } else MainTransport(m, send, true)
        }
        if (m.bool("sourceSupported")) {
            val selected = m.items("sources").find { it.id == m.str("selectedSourceId") }
            val playing = m.items("sources").find { it.id == m.str("sourceId") }
            val current = if (m.str("sourceMode") == "manual") selected?.label ?: "Плеер недоступен"
                else playing?.label ?: "Нет активного плеера"
            Choice("Источник: " + current, m.str("offline").isBlank(), modifier = Modifier.focusRequester(sourceFocus)) { dialog("source") }
        }
        val repeat = m.int("repeat")
        val repeatReady = m.bool("canRepeat") && repeat in 0..2 && seekKey.isNotBlank()
        val shuffleReady = m.bool("canShuffle") && !m.raw.isNull("shuffle") && seekKey.isNotBlank()
        val shuffleLabel = if (m.bool("shuffle")) "Случайно: вкл." else "Случайно: выкл."
        if (shuffleReady && repeatReady) {
            AdaptiveChoices(shuffleLabel to { send("shuffle", seekKey + "|" + if (m.bool("shuffle")) "0" else "1") },
                repeatLabel(repeat) to { dialog("repeat") })
        } else {
            if (shuffleReady) Choice(shuffleLabel) { send("shuffle", seekKey + "|" + if (m.bool("shuffle")) "0" else "1") }
            if (repeatReady) Choice(repeatLabel(repeat)) { dialog("repeat") }
        }
    }
}

@Composable private fun AdaptiveChoices(first: Pair<String, () -> Unit>, second: Pair<String, () -> Unit>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 340.dp && LocalDensity.current.fontScale < 1.35f) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { Choice(first.first, onClick = first.second) }
                Box(Modifier.weight(1f)) { Choice(second.first, onClick = second.second) }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Choice(first.first, onClick = first.second)
                Choice(second.first, onClick = second.second)
            }
        }
    }
}

@Composable private fun DeviceActions(m: Model, dialog: (String) -> Unit, send: Dispatch) {
    Pane(outline = true) {
        Text("Действия с устройствами", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Choice("Погасить дисплей ПК", m.bool("displayEnabled"), emphasized = true) { dialog("display") }
        Detail(m.str("displayHint"))
        val share = m.bool("phoneShare")
        Choice("Управлять телефоном с ПК · " + if (share) "включено" else "выключено",
            enabled = share || m.bool("canShare", m.str("offline").isBlank())) {
            if (share) send("share-off", "") else dialog("share")
        }
    }
}

@Composable private fun SeekControls(m: Model, send: Dispatch, seekKey: String) {
    val position = m.position.intValue
    val duration = m.int("duration")
    val ready = duration > 0 && m.bool("canSeek") && seekKey.isNotBlank()
    val fraction = if (position >= 0 && duration > 0) position.toFloat() / duration else 0f
    BoundSlider(fraction, seekKey, ready, "Позиция трека",
        timeout = 1750, tolerance = if (duration>0) (1100f/duration).coerceAtMost(.015f) else .005f,
        hardUnavailable = m.str("offline").isNotBlank(),
        describe = { value -> if (duration > 0) timeText((duration * value).toInt()) else "Неизвестна" },
        commit = { value -> if (duration > 0) send("seek", seekKey + "|" + (duration * value).toInt().toString()) }
    ) { value ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (position>=0 && duration>0) timeText((duration*value).toInt()) else "—", color = Soft, style = MaterialTheme.typography.labelMedium)
            Text(timeText(duration), color = Soft, style = MaterialTheme.typography.labelMedium)
        }
    }
}
@Composable private fun VolumeCard(m: Model, send: Dispatch) {
    val route = m.str("routeStamp", m.str("routeId"))
    Pane {
        Text("Громкость ПК", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Detail(m.str("defaultAudioEndpoint").takeIf { it.isNotBlank() }?.let { "Устройство вывода: $it" }.orEmpty())
        VolumeControls(m, send, route)
        Choice(if (m.bool("muted")) "Включить звук" else "Без звука", m.bool("canMute") && route.isNotBlank()) { send("mute", route) }
    }
}
@Composable private fun VolumeControls(m: Model, send: Dispatch, route: String) {
    val level = m.volume.intValue
    BoundSlider(level.coerceIn(0, 100) / 100f, route,
        m.bool("canVolume") && route.isNotBlank(), "Громкость ПК", timeout = 1450, tolerance = .009f,
        hardUnavailable = m.str("offline").isNotBlank(), describe = { ((it * 100) + .5f).toInt().toString() + " %" },
        commit = { send("volume", route + "|" + (it * 100 + .5f).toInt().toString()) }
    ) { value ->
        Text(if (level >= 0) "" + (value * 100 + .5f).toInt() + " %" else "Уровень недоступен", style = MaterialTheme.typography.labelLarge, color = Soft)
    }
}
@Composable private fun BoundSlider(fraction: Float, identity: String, enabled: Boolean, label: String,
    timeout: Long, tolerance: Float, hardUnavailable: Boolean, describe: (Float) -> String, commit: (Float) -> Unit,
    readout: @Composable (Float) -> Unit) {
    var editing by remember(identity) { mutableStateOf<Float?>(null) }
    var pending by remember(identity) { mutableStateOf<Float?>(null) }
    var token by remember(identity) { mutableIntStateOf(0) }
    val interaction = remember(identity) { MutableInteractionSource() }
    LaunchedEffect(interaction) {
        interaction.interactions.collect { if (it is DragInteraction.Cancel) editing = null }
    }
    LaunchedEffect(hardUnavailable) {
        if (hardUnavailable) { editing = null; pending = null }
    }
    LaunchedEffect(identity, token) {
        if (token > 0) { delay(timeout); pending = null }
    }
    val remote = fraction.coerceIn(0f,1f)
    LaunchedEffect(remote, pending) {
        val target = pending
        if (target != null && SliderStateRules.confirmed(remote, target, tolerance)) pending = null
    }
    val value = SliderStateRules.visible(remote, editing, pending)
    Slider(value, onValueChange = { if (enabled) editing = it }, enabled = enabled,
        interactionSource = interaction,
        onValueChangeFinished = {
            val target = editing
            editing = null
            if (enabled && target != null) {
                pending = target
                token++
                commit(target)
            }
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
            contentDescription = label; stateDescription = describe(value)
        })
    readout(value)
}

@Composable private fun MainTransport(m: Model, send: Dispatch, includeStop: Boolean) {
    val playing = m.bool("playing")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        ActionIcon("prev", "Предыдущий трек", m.bool("canPrev")) { send("prev", m.str("seekKey")) }
        ActionIcon(if (playing) "pause" else "play", if (playing) "Пауза" else "Воспроизвести", m.bool("canPlay"), primary = true) {
            send("toggle", m.str("seekKey"))
        }
        ActionIcon("next", "Следующий трек", m.bool("canNext")) { send("next", m.str("seekKey")) }
        if (includeStop) ActionIcon("stop", "Остановить", m.bool("canStop")) { send("stop", m.str("seekKey")) }
    }
}

@Composable private fun ActionIcon(name: String, label: String, enabled: Boolean, primary: Boolean = false, run: () -> Unit) {
    val ink = if (!enabled) Soft.copy(alpha = .58f) else if (primary) MaterialTheme.colorScheme.onPrimary else Fg
    val surface = if (primary && enabled) MaterialTheme.colorScheme.primary else Raised
    IconButton(run, enabled = enabled, modifier = Modifier.size(48.dp).clip(CircleShape).background(surface)
        .semantics { contentDescription = label }) { Glyph(name, ink, Modifier.size(24.dp)) }
}

@Composable private fun Glyph(name: String, ink: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        fun rect(x: Float, y: Float, width: Float, height: Float) = drawRoundRect(ink, Offset(x*w,y*h), Size(width*w,height*h),
            CornerRadius(w*.035f))
        fun arrow(x: Float, tip: Float) {
            val p = Path().apply { moveTo(x*w,.17f*h); lineTo(tip*w,.5f*h); lineTo(x*w,.83f*h); close() }
            drawPath(p, ink)
        }
        when (name) {
            "play" -> arrow(.28f, .82f)
            "back", "forward" -> {
                val tip = if (name == "back") .27f else .73f
                val base = if (name == "back") .63f else .37f
                drawLine(ink, Offset(w*base,h*.20f), Offset(w*tip,h*.50f), w*.085f)
                drawLine(ink, Offset(w*tip,h*.50f), Offset(w*base,h*.80f), w*.085f)
            }
            "clipboard" -> { rect(.20f,.24f,.60f,.60f); rect(.33f,.12f,.34f,.18f) }
            "yasb" -> { rect(.18f,.23f,.64f,.11f); rect(.18f,.45f,.44f,.11f); rect(.18f,.67f,.55f,.11f) }
            "files" -> { rect(.15f,.34f,.70f,.48f); rect(.15f,.23f,.34f,.18f) }
            "modules" -> {
                listOf(.18f,.55f).forEach { x -> listOf(.18f,.55f).forEach { y -> rect(x,y,.27f,.27f) } }
            }
            "slides" -> {
                drawRoundRect(ink, Offset(w*.12f,h*.22f), Size(w*.76f,h*.50f), CornerRadius(w*.06f), style = Stroke(w*.075f))
                drawLine(ink,Offset(w*.50f,h*.72f),Offset(w*.50f,h*.87f),w*.07f)
                drawLine(ink,Offset(w*.33f,h*.87f),Offset(w*.67f,h*.87f),w*.07f)
            }
            "pause" -> { rect(.24f,.20f,.18f,.60f); rect(.58f,.20f,.18f,.60f) }
            "stop" -> rect(.25f,.25f,.50f,.50f)
            "prev" -> { rect(.20f,.20f,.12f,.60f); arrow(.80f,.29f) }
            "next" -> { arrow(.20f,.71f); rect(.68f,.20f,.12f,.60f) }
            "close" -> {
                drawLine(ink, Offset(w*.24f,h*.24f), Offset(w*.76f,h*.76f), w*.095f)
                drawLine(ink, Offset(w*.76f,h*.24f), Offset(w*.24f,h*.76f), w*.095f)
            }
            "settings" -> {
                val lw = w*.075f
                for ((x,y) in listOf(.34f to .26f, .66f to .50f, .42f to .74f)) {
                    drawLine(ink, Offset(w*.17f,h*y), Offset(w*.83f,h*y), lw)
                    drawCircle(ink, w*.095f, Offset(w*x,h*y))
                }
            }
            else -> {
                val stroke = w*.075f
                drawRoundRect(ink, Offset(w*.20f,h*.18f), Size(w*.60f,h*.54f), CornerRadius(w*.05f), style = Stroke(stroke))
                drawLine(ink, Offset(w*.38f,h*.84f), Offset(w*.62f,h*.84f), stroke)
            }
        }
    }
}

@Composable private fun Artwork(m: Model, send: Dispatch, onClick: () -> Unit) {
    val track = m.str("routeId") + "|" + m.str("sourceId") + "|" + m.str("track", m.str("title") + "|" + m.str("artist"))
    val available = m.art?.isRecycled == false
    val motion = ValueAnimator.areAnimatorsEnabled()
    var drag by remember(track) { mutableFloatStateOf(0f) }
    var swipe by remember { mutableIntStateOf(0) }
    val slide = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val threshold = with(LocalDensity.current) { 38.dp.toPx() }
    val slideDistance = with(LocalDensity.current) { 76.dp.toPx() }
    val canNext by rememberUpdatedState(m.bool("canNext"))
    val canPrev by rememberUpdatedState(m.bool("canPrev"))
    val latestSend by rememberUpdatedState(send)
    val stamp = m.str("seekKey")
    var previousTrack by remember { mutableStateOf(track) }
    var arrival by remember { mutableIntStateOf(0) }
    LaunchedEffect(track, m.art, motion) {
        if (previousTrack != track) {
            previousTrack = track
            arrival = swipe
            swipe = 0
            slide.snapTo(0f)
        }
        if (available && arrival != 0) {
            if (motion) {
                slide.snapTo(-arrival * slideDistance)
                slide.animateTo(0f, tween(250))
            }
            arrival = 0
        }
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            Modifier.widthIn(max = 228.dp).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(22.dp))
                .background(Raised).pointerInput(track, stamp, threshold, motion) {
                    var distance = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { distance = 0f },
                        onHorizontalDrag = { change, amount ->
                            change.consume(); distance += amount
                            if (motion) drag = distance.coerceIn(-slideDistance, slideDistance)
                        },
                        onDragEnd = {
                            swipe = when {
                                distance < -threshold && canNext -> -1
                                distance > threshold && canPrev -> 1
                                else -> 0
                            }
                            if (swipe != 0) latestSend(if (swipe < 0) "next" else "prev", stamp)
                            val offset = drag; drag = 0f
                            if (motion) scope.launch { slide.snapTo(offset); slide.animateTo(0f, tween(145)) }
                        },
                        onDragCancel = { drag = 0f }
                    )
                }.then(if (available) Modifier.clickable(role = Role.Button, onClickLabel = "Увеличить обложку", onClick = onClick) else Modifier),
            contentAlignment = Alignment.Center
        ) {
            if (available) Image(m.art!!.asImageBitmap(), "Обложка текущего трека",
                Modifier.matchParentSize().graphicsLayer { translationX = drag + slide.value }, contentScale = ContentScale.Crop)
            else if (m.bool("coverLoading") && motion) CircularProgressIndicator(
                Modifier.size(30.dp).semantics { contentDescription = "Загрузка обложки" }, strokeWidth = 2.dp)
            else if (m.bool("coverLoading")) Text("Загрузка обложки", color = Soft, modifier = Modifier.padding(12.dp))
            else Text("♫", color = Soft, style = MaterialTheme.typography.displayMedium)
        }
    }
}

private fun timeText(ms: Int): String = if (ms < 0) "—" else {
    val seconds = ms / 1000
    if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
private fun repeatLabel(value: Int) = when (value) {
    1 -> "Повтор: трек"
    2 -> "Повтор: список"
    else -> "Повтор: выкл."
}


@Composable private fun Computers(m: Model, send: Dispatch, forget: (String) -> Unit) {
    ScrollPage {
        Header("Компьютеры")
        val pcs = m.items("pcs")
        if (pcs.isEmpty()) Pane { Detail("Сохранённых компьютеров пока нет.") }
        for (mode in listOf("Local", "Tailscale", "Bluetooth")) {
            val group = pcs.filter { it.mode == mode }
            if (group.isEmpty()) continue
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(mode, style = MaterialTheme.typography.titleSmall, color = Soft, modifier = Modifier.semantics { heading() })
                for (pc in group) PcCard(m, pc, send, forget)
            }
        }
        Primary("Добавить компьютер") { send("pc-add", "") }
        Detail("Для нового ПК введи код и подтверди запрос на компьютере.")
    }
}

@Composable private fun PcCard(m: Model, pc: Item, send: Dispatch, forget: (String) -> Unit) {
    val shape = RoundedCornerShape(15.dp)
    val card = if (pc.active) Modifier.border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = .45f), shape) else Modifier
    Surface(card.fillMaxWidth(), color = Panel, shape = shape) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 5.dp, bottom = 5.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Column(
                    Modifier.weight(1f).heightIn(min = 48.dp)
                        .then(if (pc.active) Modifier else Modifier.clickable(role = Role.Button,
                            onClickLabel = "Выбрать " + pc.label) { send("pc-switch", pc.id) })
                        .padding(vertical = 3.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(pc.label.ifBlank { "Компьютер" }, style = MaterialTheme.typography.titleMedium)
                    Detail(listOfNotNull(pc.mode, if (pc.active) "Активный" else null).joinToString(" · "))
                    Detail(if (pc.ip.isNotBlank()) "Последний IP: " + pc.ip else "IP не используется")
                }
                IconButton(onClick = { forget(pc.id) }, modifier = Modifier.size(48.dp).semantics {
                    contentDescription = "Забыть " + pc.label.ifBlank { "компьютер" }
                }) { Glyph("close", Soft, Modifier.size(16.dp)) }
            }
            val routes = m.raw.optJSONArray("pcs")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                    .firstOrNull { it.optString("id") == pc.id }?.optJSONArray("routes")
            }
            if (routes != null && routes.length() > 1) {
                Column(Modifier.padding(top = 6.dp, end = 8.dp, bottom = 3.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Способы связи", style = MaterialTheme.typography.labelMedium, color = Soft)
                    for (i in 0 until routes.length()) {
                        val route = routes.optJSONObject(i) ?: continue
                        val id = route.optString("id")
                        if (id.isBlank()) continue
                        val selected = route.optBoolean("active")
                        val label = route.optString("label").ifBlank { "Подключение" }
                        Choice(if (selected) "$label · выбран" else label, enabled = !selected) { send("pc-route", id) }
                    }
                }
            }
        }
    }
}

@Composable private fun Settings(m: Model, send: Dispatch, dialog: (String) -> Unit) {
    ScrollPage {
        Header("Настройки")
        if (!m.bool("paired")) {
            Pane { Detail("Подключи компьютер, чтобы настроить фон и пульт в шторке.") }
        } else {
            Pane {
                Text("Шторка Android", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                val mini = m.bool("noticeOn")
                Choice(if (mini) "Выключить пульт в шторке" else "Пульт ПК в шторке") {
                    if (mini) send("notice-stop", "") else dialog("notice")
                }
                Detail(m.str("noticeProblem"))
            }
            Pane {
                Text("Фон плеера", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                val wall = m.bool("wallpaperOn")
                Choice("Фон из обоев ПК · " + if (wall) "включён" else "выключен") { send("wallpaper", if (wall) "0" else "1") }
                Detail(m.str("wallpaperHint"))
            }
        }
    }
}

@Composable private fun History(m: Model) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item(key = "header") {
            Column(Modifier.widthIn(max = 840.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Header("Недавние треки", "До 20 прослушанных треков с выбранного ПК. Это не очередь воспроизведения.")
            }
        }
        val history = m.items("history").take(20)
        if (history.isEmpty()) item(key = "empty") { Pane { Detail("Недавние треки появятся после воспроизведения на ПК.") } }
        items(history, key = { "track:" + it.id }) { item ->
            Surface(Modifier.widthIn(max = 840.dp).fillMaxWidth(), color = Panel, shape = RoundedCornerShape(16.dp)) {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val bitmap = m.thumbnails[item.id]?.takeUnless { it.isRecycled }
                    Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(Raised), contentAlignment = Alignment.Center) {
                        if (bitmap != null) Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else Text("♫", color = Soft)
                    }
                    Text(item.label.ifBlank { "Без названия" }, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable private fun Modal(kind: String, m: Model, route: String, seek: String, pcId: String, dismiss: () -> Unit, dispatch: Dispatch) {
    when (kind) {
        "display" -> Confirm("Погасить дисплей ПК?",
            "Приложения на ПК продолжат работать. Для возврата изображения пошевели мышью или коснись экрана ПК.",
            "Погасить дисплей", m.bool("displayEnabled"), dismiss) { dispatch("display", route) }
        "forget" -> {
            val pc = m.items("pcs").firstOrNull { it.id == pcId }
            if (pc != null) Confirm("Забыть " + pc.label + "?",
                "Удалится только профиль этого ПК и все его сохранённые способы связи на телефоне. Другие ПК и системное Bluetooth-сопряжение останутся.",
                "Забыть ПК", true, dismiss) { dispatch("forget-pc", "$route|$pcId") }
        }
        "share" -> {
            val allowed = m.bool("sharePermission")
            Confirm("Медиа телефона с ПК",
                "Пока открыт Ruve Media, сопряжённый ПК сможет видеть активный плеер телефона и управлять им. Android называет разрешение доступом к уведомлениям: Ruve Media не передаёт обычные уведомления.",
                if (allowed) "Включить" else "Открыть настройки Android", true, dismiss) { dispatch("share-on", "") }
        }
        "notice" -> DialogFrame("Пульт ПК в шторке", dismiss) {
            Detail("Пульт может управлять текущим ПК, пока приложение свёрнуто. Выбери, показывать ли данные трека.")
            Primary("Без названия и обложки") { dispatch("notice-start", "private"); dismiss() }
            Choice("С названием и обложкой") { dispatch("notice-start", "details"); dismiss() }
            Detail("Не включается самостоятельно после перезапуска телефона.")
            Choice("Отмена", onClick = dismiss)
        }
        "manual" -> Manual(dismiss) { host, pin, code ->
            dispatch("manual", JSONObject().put("host",host).put("pin",pin).put("code",code).toString())
        }
        "rm1" -> {
            var code by remember { mutableStateOf("") }
            DialogFrame("Код RM1", dismiss) {
                Detail("Скопируй код подключения из окна Ruve Media на ПК.")
                OutlinedTextField(code, { code = it.take(516) }, label = { Text("Код RM1") }, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5)
                Primary("Проверить код", code.isNotBlank()) { dispatch("rm1", code.trim()); dismiss() }
                Choice("Отмена", onClick = dismiss)
            }
        }
        "source" -> {
            val manual = m.str("sourceMode") == "manual"
            val selected = m.str("selectedSourceId")
            val candidates = m.items("sources")
            DialogFrame("Источник на ПК", dismiss) {
                if (manual && candidates.none { it.id == selected })
                    Detail("Закреплённый плеер недоступен. Выбери другой из списка, чтобы продолжить.")
                candidates.forEach { item ->
                    val current = if (manual) selected == item.id else m.str("sourceId") == item.id
                    Choice(item.label + if (current) (if (manual) " · выбран" else " · активен") else "", emphasized = current) {
                        dispatch("source", item.id); dismiss()
                    }
                }
                if (candidates.isEmpty()) Detail("На ПК нет активных плееров.")
                }
        }
        "repeat" -> DialogFrame("Режим повтора", dismiss) {
            if (m.bool("canRepeat") && m.int("repeat") in 0..2 && seek.isNotBlank() && seek == m.str("seekKey")) {
                listOf("Без повтора", "Повторять трек", "Повторять список").forEachIndexed { index, label ->
                    Choice(label + if (index == m.int("repeat")) " · выбран" else "", emphasized = index == m.int("repeat")) {
                        dispatch("repeat", seek + "|" + index.toString()); dismiss()
                    }
                }
            } else Detail("Этот плеер не предоставляет режим повтора.")
        }
        "art" -> DialogFrame("Обложка трека", dismiss) {
            m.art?.takeUnless { it.isRecycled }?.let {
                Image(it.asImageBitmap(), "Обложка трека", Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)), contentScale = ContentScale.FillWidth)
            }
        }
    }
}

@Composable private fun Manual(dismiss: () -> Unit, submit: (String,String,String) -> Unit) {
    var host by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    DialogFrame("Подключение без QR", dismiss) {
        Detail("Используй адрес, отпечаток и одноразовый код из Ruve Media на ПК.")
        OutlinedTextField(host, { host = it.take(15) }, label = { Text("IPv4-адрес ПК") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(pin, { pin = it.take(128) }, label = { Text("Отпечаток SHA-256") }, minLines = 1, maxLines = 3,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(code, { code = it.take(32) }, label = { Text("Одноразовый код") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii), modifier = Modifier.fillMaxWidth())
        Primary("Подключить", host.isNotBlank() && pin.isNotBlank() && code.isNotBlank()) {
            submit(host.trim(),pin.trim(),code.trim())
            dismiss()
        }
        Choice("Отмена", onClick = dismiss)
    }
}

@Composable private fun Confirm(title: String, message: String, confirm: String, enabled: Boolean, dismiss: () -> Unit, run: () -> Unit) {
    DialogFrame(title, dismiss) {
        Detail(message)
        Primary(confirm, enabled) { dismiss(); run() }
        Choice("Отмена", onClick = dismiss)
    }
}

@Composable private fun ItemDialog(title: String, items: List<Item>, onCancel: () -> Unit, onSelect: (Item) -> Unit) {
    DialogFrame(title, onCancel) {
        items.forEach { item -> Choice(item.label.ifBlank { "Компьютер" }) { onSelect(item) } }
        Choice("Отмена", onClick = onCancel)
    }
}

@Composable private fun DialogFrame(title: String, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = dismiss,
        properties = androidx.compose.ui.window.DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = true,
            usePlatformDefaultWidth = true, decorFitsSystemWindows = true)) {
        Box(Modifier.widthIn(max = 520.dp).fillMaxWidth().imePadding(), contentAlignment = Alignment.Center) {
            Surface(Modifier.fillMaxWidth().semantics { dismissAction { dismiss(); true } }, color = Panel, shape = Outer, tonalElevation = 4.dp) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                    content()
                }
            }
        }
    }
}




@Composable private fun MonitorPage(m: Model) {
    val sample = m.raw.optJSONObject("monitorSample")
    val context = androidx.compose.ui.platform.LocalContext.current
    fun number(key: String): Long? = (sample?.opt(key) as? Number)?.toLong()?.takeIf { it >= 0 }
    fun bytes(key: String): String = number(key)?.let { android.text.format.Formatter.formatFileSize(context, it) } ?: "—"
    fun pct(key: String): String = (sample?.opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() && it in 0.0..100.0 }
        ?.let { java.text.NumberFormat.getNumberInstance(java.util.Locale.forLanguageTag("ru")).apply { maximumFractionDigits=1 }.format(it) + " %" } ?: "—"
    ScrollPage {
        Header("Мониторинг ПК")
        ModulePeer(m, m.str("monitorStatus"))
        if (sample != null) Pane {
            Text("Процессор: " + pct("cpuPercent"))
            Text("ОЗУ: " + bytes("ramUsedBytes") + " из " + bytes("ramTotalBytes"))
            val power = when(sample.opt("onAcPower")) { true -> "от сети"; false -> "от батареи"; else -> "—" }
            Text("Питание: " + power + " · заряд " + pct("batteryPercent"))
            Text("Сеть: ↓ " + bytes("netRxBytesPerSecond") + "/с · ↑ " + bytes("netTxBytesPerSecond") + "/с")
            Text("Диск: свободно " + bytes("storageFreeBytes") + " из " + bytes("storageTotalBytes"))
        }
    }
}


@Composable private fun SmsPage() {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Header("История SMS", "Только чтение и синхронизация с сопряжённым ПК.")
        Pane {
            Text("Недоступно в этой сборке", style = MaterialTheme.typography.titleMedium)
            Detail("Для чтения истории нужна отдельная сборка с разрешением Android. Ruve не открывает создание SMS и не отправляет сообщения.")
        }
    }
}

@Composable private fun PhoneNoticePage(m: Model, send: Dispatch) {
    var prompt by remember { mutableStateOf(false) }
    val opted=m.bool("phoneNoticeOpted")
    val granted=m.bool("phoneNoticeGranted")
    val apps=m.items("phoneNoticeApps")
    val route=m.str("routeStamp")
    LaunchedEffect(route) { prompt=false }
    ScrollPage {
        Header("Уведомления телефона", "ПК получает только название выбранного приложения и время получения. Текст, отправители и история не передаются.")
        ModulePeer(m,m.str("phoneNoticeStatus").ifBlank { if(opted) "Режим разрешён на этом экране." else "Режим выключен." })
        if (!granted) Primary("Доступ Android к уведомлениям",m.bool("phoneNoticePermissionUi")) { send("notices-permission","") }
        if (opted) Primary("Остановить передачу") { send("notices-disable","") }
        else Primary("Разрешить передачу выбранных",m.bool("phoneNoticeReady")) { prompt=true }
        Text("Выбери до восьми приложений",style=MaterialTheme.typography.titleSmall)
        if (apps.isEmpty()) Text("Подходящих приложений нет.",color=Soft)
        apps.forEach { app ->
            Choice((if (app.active) "✓ " else "") + app.label){send("notices-toggle-app",app.id)}
        }
        if (prompt && !opted) Pane {
            Detail("Передавать на этот ПК только названия выбранных приложений и время новых событий? Передача прекращается, когда экран закрыт.")
            Primary("Разрешить передачу",m.bool("phoneNoticeReady")) { send("notices-enable",route);prompt=false }
            Choice("Отмена") { prompt=false }
        }
    }
}

@Composable private fun FindPhonePage(m: Model, send: Dispatch) {
    val consent=m.bool("findPhoneOpted")
    val route=m.str("routeStamp")
    var prompt by remember(route) { mutableStateOf(false) }
    ScrollPage {
        Header("Поиск телефона")
        ModulePeer(m, m.str("findPhoneStatus").ifBlank { if (consent) "Поиск разрешён для этого ПК." else "Поиск не разрешён для этого ПК." })
        Pane {
            Detail("Работает только пока Ruve Media открыт на телефоне. Беззвучный режим и «Не беспокоить» не обходятся.")
            if (consent) Choice("Выключить поиск для этого ПК") { send("findphone-disable",route) }
            else Primary("Разрешить поиск с этого ПК",m.bool("findPhoneReady")) { prompt=true }
        }
    }
    if (prompt) Confirm("Разрешить поиск телефона?", "Этот ПК сможет подавать звуковой сигнал и получать уровень заряда, пока Ruve Media открыт.", "Разрешить", m.bool("findPhoneReady"), { prompt=false }) {
        send("findphone-enable",route)
    }
}

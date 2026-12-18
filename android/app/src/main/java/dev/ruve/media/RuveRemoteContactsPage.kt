package dev.ruve.media

import android.Manifest
import android.app.Activity
import android.content.ContextWrapper
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun RemoteContactsPanel(ready: Boolean,sharing: Boolean,status: String,route: String,
                                 pcName: String, send: (String,String)->Unit) {
    val context=LocalContext.current
    val activity = remember(context) {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext?.takeUnless { base -> base === it } }
            .filterIsInstance<Activity>().firstOrNull()
    }
    val scope=rememberCoroutineScope()
    var granted by remember(route) { mutableStateOf(PersonalContacts.allowed(context)) }
    var chosen by remember(route) { mutableStateOf<List<LocalContacts.Row>>(emptyList()) }
    var notice by remember(route) { mutableStateOf("") }
    var confirm by remember(route) { mutableStateOf(false) }
    var explain by remember(route) { mutableStateOf(false) }
    var pending by remember(route) { mutableStateOf(0L) }
    var reader by remember(route) { mutableStateOf<CancellationSignal?>(null) }
    var wasSharing by remember(route) { mutableStateOf(false) }
    fun clear() {
        chosen = emptyList()
        pending = 0
        reader?.cancel()
        reader = null
        confirm=false
        explain=false
        notice=""
    }
    val requestPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { answer ->
        granted=answer&&PersonalContacts.allowed(context)
        if (!granted) { clear(); notice="Разрешение не выдано. Локальный выбор работает без него." }
    }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val token=pending
        pending=0
        if(token==0L || SystemClock.elapsedRealtime()-token>=120_000L || !PersonalContacts.allowed(context)) {
            clear()
            return@rememberLauncherForActivityResult
        }
        if(result.resultCode != Activity.RESULT_OK)return@rememberLauncherForActivityResult
        val signal=CancellationSignal()
        reader=signal
        scope.launch {
            val contact=withContext(Dispatchers.IO){ PersonalContacts.selected(context,result.data,signal) }
            if(reader !== signal || signal.isCanceled)return@launch
            reader=null
            if(contact==null)notice="Не удалось подтвердить личный контакт. На ПК ничего не передаётся."
            else { chosen=LocalContacts.add(chosen,contact); notice="" }
        }
    }
    LaunchedEffect(pending) { if (pending!=0L) { delay(120_000L); clear() } }
    LaunchedEffect(sharing) {
        if (wasSharing && !sharing) clear()
        wasSharing=sharing
    }
    DisposableEffect(route,activity) {
        val lifecycle=(activity as? LifecycleOwner)?.lifecycle
        val observer=LifecycleEventObserver { _,event ->
            if(event==Lifecycle.Event.ON_RESUME)granted=PersonalContacts.allowed(context)
            if(event==Lifecycle.Event.ON_STOP && pending==0L)clear()
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer); clear() }
    }

    HorizontalDivider()
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Поиск с сопряжённого ПК",style=MaterialTheme.typography.titleMedium,modifier=Modifier.semantics{ heading() })
        Text("Отдельное разрешение. Выбранный ПК увидит только имена и две последние цифры выбранных номеров.")
        if (status.isNotBlank()) Text(status)
        if (notice.isNotBlank()) Text(notice, color=MaterialTheme.colorScheme.error)
        when {
            sharing -> TextButton(onClick={ send("contacts-stop",""); clear() }) { Text("Закрыть доступ") }
            !ready || pcName.isBlank() -> Text("Нужен активный ПК, сопряжённый по LAN или Tailscale.")
            !PersonalContacts.supported(context) -> Text("Доступно только в подтверждённом личном профиле Android.")
            !granted -> {
                TextButton(onClick={ explain=true }) { Text("Настроить поиск с ПК") }
                if(explain) {
                    Text("Android запрашивает системное разрешение на контакты. Ruve прочитает только отдельные строки, которые вы затем выберете вручную.")
                    Button(onClick={ explain=false; requestPermission.launch(Manifest.permission.READ_CONTACTS) }) {
                        Text("Запросить разрешение")
                    }
                }
            }
            else -> {
                if(chosen.isNotEmpty())Text("Для ПК выбрано: ${chosen.size}")
                for(person in chosen) Text("${person.alias()} · ${person.mask()}")
                Button(enabled=pending==0L&&reader==null&&chosen.size<LocalContacts.LIMIT,onClick={
                    if(activity?.hasWindowFocus()!=true || !PersonalContacts.allowed(context))return@Button
                    val intent=LocalContactPicker.picker(context)
                    if(intent==null){notice="Системный выбор контактов недоступен.";return@Button}
                    try {
                        pending=SystemClock.elapsedRealtime()
                        pick.launch(intent)
                    }catch(unavailable:RuntimeException){
                        pending=0
                        notice="Не удалось открыть системный выбор контактов."
                    }
                }){Text("Выбрать контакт для ПК")}
                if(chosen.isNotEmpty()) {
                    TextButton(onClick={confirm=true}){Text("Разрешить поиск на ПК")}
                    TextButton(onClick={clear()}){Text("Очистить список для ПК")}
                }
                if(confirm) {
                    Text("ПК «$pcName» сможет не более минуты искать по этому списку после локального подтверждения на ПК.")
                    Button(onClick={
                        if(activity?.hasWindowFocus()==true&&PersonalContacts.allowed(context)&&chosen.isNotEmpty()) {
                            val rows=JSONArray()
                            for(person in chosen) rows.put(JSONObject().put("name",person.alias()).put("mask",person.mask()))
                            send("contacts-share","$route|$rows")
                        }
                        confirm=false
                    }) {Text("Запросить поиск на этом ПК")}
                    TextButton(onClick={confirm=false}) {Text("Отмена")}
                }
            }
        }
    }
}

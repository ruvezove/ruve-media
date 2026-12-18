package dev.ruve.media

import android.Manifest
import android.app.Activity
import android.content.ContextWrapper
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner

@Composable
internal fun RemoteContactsPanel(ready: Boolean, sharing: Boolean, status: String, route: String,
                                 pcName: String, send: (String,String)->Unit) {
    val context = LocalContext.current
    val activity = remember(context) {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext?.takeUnless { base -> base === it } }
            .filterIsInstance<Activity>().firstOrNull()
    }
    var granted by remember(route) { mutableStateOf(PersonalContacts.allowed(context)) }
    var confirm by remember(route) { mutableStateOf(false) }
    var denied by remember(route) { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { answer ->
        granted = answer && PersonalContacts.allowed(context)
        denied = !granted
        // A system grant never starts transfer, including after a profile change.
        confirm = false
    }
    DisposableEffect(activity, route) {
        val lifecycle = (activity as? LifecycleOwner)?.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) granted = PersonalContacts.allowed(context)
            if (event == Lifecycle.Event.ON_STOP) confirm = false
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    HorizontalDivider()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Поиск с сопряжённого ПК", style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() })
        Text("После подтверждения на ПК будут переданы все личные контакты: только имя и, если есть, последние две цифры номера. До 5000 записей; только в памяти ПК на время сеанса.")
        if (status.isNotBlank()) Text(status)
        if (denied) Text("Android не выдал разрешение на контакты.", color = MaterialTheme.colorScheme.error)
        when {
            sharing -> TextButton(onClick = { send("contacts-stop",""); confirm = false }) { Text("Остановить синхронизацию") }
            !ready || route.isBlank() || pcName.isBlank() -> Text("Нужен сопряжённый ПК по локальной сети или Tailscale.")
            !PersonalContacts.supported(context) -> Text("Доступно только в разблокированном личном профиле Android.")
            !confirm -> Button(onClick = { confirm = true }) { Text("Синхронизировать все контакты") }
            else -> {
                Text("Передать ПК «$pcName» имена и последние две цифры номеров всех личных контактов? Сеанс действует, пока этот экран открыт, и требует подтверждения на ПК.")
                Button(onClick = {
                    if (activity?.hasWindowFocus() != true) return@Button
                    confirm = false
                    if (!granted || !PersonalContacts.allowed(context)) {
                        permission.launch(Manifest.permission.READ_CONTACTS)
                    } else send("contacts-share", route)
                }) { Text(if (granted) "Синхронизировать с этим ПК" else "Запросить разрешение Android") }
                TextButton(onClick = { confirm = false }) { Text("Отмена") }
            }
        }
    }
}

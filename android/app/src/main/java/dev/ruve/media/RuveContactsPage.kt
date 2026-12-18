package dev.ruve.media

import android.Manifest
import android.app.Activity
import android.content.ContextWrapper
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun LocalContactsModule(visible: Boolean) {
    val context = LocalContext.current
    val activity = remember(context) {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext?.takeUnless { base -> base === it } }
            .filterIsInstance<Activity>().firstOrNull()
    }
    var grant by remember { mutableStateOf(PersonalContacts.allowed(context)) }
    var foreground by remember { mutableStateOf(true) }
    var term by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<LocalContacts.Row>>(emptyList()) }
    var notice by remember { mutableStateOf("") }
    val query = term.trim()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        grant = it && PersonalContacts.allowed(context)
        if (!grant) notice = "Разрешение на контакты не выдано."
    }

    DisposableEffect(visible, activity) {
        if (!visible || activity == null) {
            onDispose {}
        } else {
            val window = activity.window
            val secure = WindowManager.LayoutParams.FLAG_SECURE
            val owned = window.attributes.flags and secure == 0
            if (owned) window.addFlags(secure)
            val lifecycle = (activity as? LifecycleOwner)?.lifecycle
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> { foreground = true; grant = PersonalContacts.allowed(context) }
                    Lifecycle.Event.ON_STOP -> { foreground = false; found = emptyList(); term = ""; notice = "" }
                    else -> Unit
                }
            }
            lifecycle?.addObserver(observer)
            onDispose {
                lifecycle?.removeObserver(observer)
                if (owned) window.clearFlags(secure)
            }
        }
    }

    val lookup = remember(query, visible, foreground, grant) { CancellationSignal() }
    DisposableEffect(lookup) { onDispose { lookup.cancel() } }
    LaunchedEffect(lookup) {
        found = emptyList()
        if (!visible || !foreground || !grant || ContactsWire.query(query) == null) return@LaunchedEffect
        notice = ""
        delay(250L)
        val deadline = SystemClock.elapsedRealtime() + 4_000L
        val hits = withContext(Dispatchers.IO) {
            try { PersonalContacts.search(context, query, lookup) { SystemClock.elapsedRealtime() < deadline } }
            catch (_: RuntimeException) { null }
        }
        if (lookup.isCanceled || !PersonalContacts.allowed(context)) return@LaunchedEffect
        if (hits == null) notice = "Поиск не завершён. Попробуйте уточнить запрос."
        else {
            found = hits
            if (hits.isEmpty()) notice = "Совпадений нет."
        }
    }
    if (!visible) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Синхронизация контактов", style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() })
        Text("Ищите по всей личной адресной книге. Этот поиск остаётся на телефоне.")
        if (!PersonalContacts.supported(context)) {
            Text("Доступно только в разблокированном личном профиле Android.")
        } else if (!grant) {
            Button(onClick = { if (activity?.hasWindowFocus() == true) permission.launch(Manifest.permission.READ_CONTACTS) }) {
                Text("Разрешить доступ к контактам")
            }
        } else {
            OutlinedTextField(term, { term = it.take(64); found = emptyList(); notice = "" },
                singleLine = true, label = { Text("Введите имя, от 3 букв") }, modifier = Modifier.fillMaxWidth())
            for (row in found) {
                Text(row.alias(), style = MaterialTheme.typography.titleMedium)
                Text(row.mask() ?: "Без номера", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (notice.isNotEmpty()) Text(notice)
    }
}

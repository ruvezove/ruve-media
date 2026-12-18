package dev.ruve.media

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

private const val PICK_LIMIT_MS = 120_000L

@Composable
internal fun LocalContactsModule(visible: Boolean) {
    val context = LocalContext.current
    val activity = remember(context) {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext?.takeUnless { base -> base === it } }
            .filterIsInstance<Activity>().firstOrNull()
    }
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<List<LocalContacts.Row>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf(0L) }
    var reader by remember { mutableStateOf<CancellationSignal?>(null) }

    fun clear() {
        pending = 0L
        reader?.cancel()
        reader = null
        selected = emptyList()
        query = ""
        notice = ""
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val started = pending
        pending = 0L
        if (!visible || started == 0L || SystemClock.elapsedRealtime() - started >= PICK_LIMIT_MS) {
            clear()
            return@rememberLauncherForActivityResult
        }
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val signal = CancellationSignal()
        reader = signal
        scope.launch {
            val row = withContext(Dispatchers.IO) { LocalContactPicker.read(context, result.data, signal) }
            if (reader !== signal || signal.isCanceled) return@launch
            reader = null
            if (row == null) notice = "Не удалось прочитать выбранный номер."
            else {
                selected = LocalContacts.add(selected, row)
                notice = ""
            }
        }
    }
    LaunchedEffect(pending) {
        if (pending != 0L) {
            delay(PICK_LIMIT_MS)
            clear()
        }
    }
    DisposableEffect(visible, activity) {
        if (!visible || activity == null) {
            clear()
            onDispose {}
        } else {
            val window = activity.window
            val secure = WindowManager.LayoutParams.FLAG_SECURE
            val owned = window.attributes.flags and secure == 0
            if (owned) window.addFlags(secure)
            val lifecycle = (activity as? LifecycleOwner)?.lifecycle
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP && pending == 0L) clear()
            }
            lifecycle?.addObserver(observer)
            onDispose {
                lifecycle?.removeObserver(observer)
                clear()
                if (owned) window.clearFlags(secure)
            }
        }
    }

    if (!visible) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Синхронизация контактов", style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() })
        Text("Только на этом телефоне. На ПК ничего не передаётся.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(
            enabled = activity != null && pending == 0L && reader == null && selected.size < LocalContacts.LIMIT,
            onClick = {
                if (activity?.hasWindowFocus() != true) return@Button
                val intent = LocalContactPicker.picker(context)
                if (intent == null) {
                    notice = "Системный выбор контактов недоступен."
                    return@Button
                }
                try {
                    pending = SystemClock.elapsedRealtime()
                    pick.launch(intent)
                } catch (unavailable: RuntimeException) {
                    pending = 0L
                    notice = "Не удалось открыть системный выбор контактов."
                }
            }
        ) { Text("Выбрать контакт") }
        if (notice.isNotEmpty()) Text(notice, color = MaterialTheme.colorScheme.error)
        if (selected.isEmpty()) Text("Выбранные контакты появятся здесь.")
        else {
            OutlinedTextField(query, { query = it.take(64) }, singleLine = true,
                label = { Text("Поиск по выбранным контактам") }, modifier = Modifier.fillMaxWidth())
            val found = LocalContacts.filter(selected, query)
            if (found.isEmpty()) Text("Совпадений нет.")
            for (row in found) {
                Text(row.alias(), style = MaterialTheme.typography.titleMedium)
                Text(row.mask(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { clear() }) { Text("Очистить список") }
        }
    }
}

package io.github.mithun50.hermes.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.mithun50.hermes.HermesApp
import io.github.mithun50.hermes.ffi.CancelToken
import io.github.mithun50.hermes.runtime.HermesRuntimeService
import io.github.mithun50.hermes.runtime.SetupError
import io.github.mithun50.hermes.runtime.SetupStep
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface SetupUi {
    data object Welcome : SetupUi
    data class Working(val step: SetupStep) : SetupUi
    data class Error(val message: String, val retryable: Boolean) : SetupUi
    data object Finished : SetupUi
}

class SetupViewModel(private val app: HermesApp) : ViewModel() {
    private val _ui = MutableStateFlow<SetupUi>(SetupUi.Welcome)
    val ui = _ui.asStateFlow()
    private var job: Job? = null
    private var cancel: CancelToken? = null

    fun start() {
        if (job?.isActive == true) return
        val token = CancelToken().also { cancel = it }
        job = viewModelScope.launch {
            try {
                val m = app.runtime.bootstrapper.install(token) { step -> _ui.value = SetupUi.Working(step) }
                _ui.value = SetupUi.Working(SetupStep.Configuring)
                HermesRuntimeService.start(app)
                _ui.value = SetupUi.Working(SetupStep.Done(m.hermesVersion))
                _ui.value = SetupUi.Finished
            } catch (e: SetupError) {
                _ui.value = SetupUi.Error(e.message ?: "Setup failed", e.retryable)
            } catch (e: Exception) {
                _ui.value = SetupUi.Error(e.message ?: e.javaClass.simpleName, true)
            }
        }
    }

    fun cancel() {
        cancel?.cancel()
    }

    override fun onCleared() {
        cancel?.cancel()
    }
}

private fun mb(b: Long) = "%.1f".format(b / 1_048_576.0)

@Composable
fun SetupScreen(app: HermesApp, onDone: () -> Unit) {
    val vm: SetupViewModel = viewModel(factory = viewModelFactory { initializer { SetupViewModel(app) } })
    val ui by vm.ui.collectAsStateWithLifecycle()
    LaunchedEffect(ui) { if (ui is SetupUi.Finished) onDone() }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().padding(24.dp).fillMaxSize(),
            verticalArrangement = Arrangement.Center,
        ) {
            Text("Hermes Agent, on your phone", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            when (val s = ui) {
                SetupUi.Welcome -> {
                    Text(
                        "Downloads a verified, pre-built Linux environment with Hermes already installed " +
                            "(about 150 MB). Nothing is compiled on your phone. Use Wi-Fi if you can.",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Spacer(Modifier.height(24.dp))
                    Button(onClick = vm::start, modifier = Modifier.fillMaxWidth()) { Text("Install") }
                }
                is SetupUi.Working -> {
                    val (label, fraction) = when (val st = s.step) {
                        SetupStep.FetchingManifest -> "Checking for the latest release…" to null
                        is SetupStep.Downloading -> "Downloading ${st.layer} (${st.index + 1}/${st.count}) " +
                            "${mb(st.done)} / ${mb(st.total)} MB" to st.total.takeIf { it > 0 }?.let { st.done.toFloat() / it }
                        is SetupStep.Installing -> "Unpacking ${st.layer} (${st.index + 1}/${st.count})" to
                            st.total.takeIf { it > 0 }?.let { (st.done.toFloat() / it).coerceIn(0f, 1f) }
                        SetupStep.Configuring -> "Starting Hermes…" to null
                        is SetupStep.Done -> "Installed Hermes ${st.hermesVersion}" to 1f
                    }
                    Text(label, style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(16.dp))
                    if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(24.dp))
                    OutlinedButton(onClick = vm::cancel) { Text("Pause") }
                    Text(
                        "You can pause and come back. The download picks up where it stopped.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                is SetupUi.Error -> {
                    Text(s.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(24.dp))
                    if (s.retryable) Button(onClick = vm::start, modifier = Modifier.fillMaxWidth()) { Text("Try again") }
                }
                SetupUi.Finished -> Unit
            }
        }
    }
}

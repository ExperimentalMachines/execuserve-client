package org.experimentalmachines.execuserve.demo

import android.content.ActivityNotFoundException
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import org.experimentalmachines.execuserve.client.ExecuServe
import org.experimentalmachines.execuserve.client.StartExecuServe

/**
 * A chat app built only on the published `execuserve-client` from Maven Central. The model,
 * its runtime and its weights live in ExecuServe; this app finds it, asks it to start, lists
 * its models, and streams answers from the one the person picks.
 */
class MainActivity : ComponentActivity() {
    private val vm: ChatViewModel by viewModels()

    // Registered before the Activity starts, as the Activity Result API requires.
    private val start = registerForActivityResult(StartExecuServe()) { vm.onStartResult(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Watch ExecuServe only while the screen is visible.
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { vm.watch() } }
        val outside = Outside(
            start = {
                val app = ExecuServe.installedPackage(this)
                if (app == null) vm.notice("Install ExecuServe first.") else start.launch(app)
            },
            install = { open(ExecuServe.installIntent()) },
            openExecuServe = {
                ExecuServe.installedPackage(this)?.let { packageManager.getLaunchIntentForPackage(it) }?.let(::open)
                    ?: vm.notice("ExecuServe is not installed.")
            },
        )
        setContent { LocalChatTheme { LocalChatApp(vm, outside) } }
        Log.i(ChatViewModel.TAG, "APP_READY installed=${ExecuServe.isInstalled(this)}")
    }

    private fun open(intent: android.content.Intent) {
        try { startActivity(intent) } catch (_: ActivityNotFoundException) { vm.notice("No app can open that here.") }
    }
}

package org.experimentalmachines.execuserve.client

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.result.contract.ActivityResultContract

/**
 * Finding ExecuServe on this phone and asking it to start.
 *
 * ExecuServe is a separate app: it holds the model and serves it over HTTP on `127.0.0.1`.
 * Nothing here loads a model in your process. What this object does is what an app needs
 * before its first request: is ExecuServe installed, is it listening, and if not, ask the
 * person holding the phone to start it.
 */
public object ExecuServe {
    /** The Play Store build. */
    public const val PACKAGE: String = "org.experimentalmachines.execuserve"

    /** A build from source with `assembleDebug`. */
    public const val DEBUG_PACKAGE: String = "$PACKAGE.debug"

    /** ExecuServe's default port; the person can change it in its settings. */
    public const val DEFAULT_PORT: Int = 8080

    /** The link ExecuServe's start confirmation answers. */
    public const val START_URI: String = "execuserve://start"

    // ExecuServe's StartActivity: the result extras it sets. Change them together.
    internal const val EXTRA_BASE_URL = "base_url"
    internal const val EXTRA_ERROR = "error"

    /** The installed ExecuServe package, the release build first, or null when there is none. */
    public fun installedPackage(context: Context): String? = listOf(PACKAGE, DEBUG_PACKAGE).firstOrNull { isPackageInstalled(context, it) }

    /** Whether ExecuServe (release or debug build) is installed. */
    public fun isInstalled(context: Context): Boolean = installedPackage(context) != null

    /**
     * The intent that opens ExecuServe's start confirmation. Prefer [StartExecuServe] with
     * `registerForActivityResult`, which also returns the address once it is listening.
     */
    public fun startIntent(packageName: String = PACKAGE): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(START_URI)).setPackage(packageName)

    /** The Play Store page, for when [isInstalled] is false. */
    public fun installIntent(): Intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$PACKAGE"))

    /** A client for the server on this phone's loopback address. */
    public fun localClient(apiKey: String, port: Int = DEFAULT_PORT): ExecuServeClient = ExecuServeClient("http://127.0.0.1:$port", apiKey)

    private fun isPackageInstalled(context: Context, packageName: String): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            // Android 12 and 12L, which ExecuServe supports, have only the int-flags overload.
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0)
        }
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}

/** What came back from ExecuServe's start confirmation. */
public sealed interface StartResult {
    /**
     * ExecuServe is listening. [openAiBaseUrl] is the address it reported, such as
     * `http://127.0.0.1:8080/v1`, which [ExecuServeClient] accepts as is. It is null when the
     * server was already running, because ExecuServe then answers at once without one: keep
     * the address you used before, since ExecuServe's port is the person's setting.
     */
    public data class Running(val openAiBaseUrl: String?) : StartResult

    /** The person declined, or hosting failed to start; [reason] is ExecuServe's, if it gave one. */
    public data class NotStarted(val reason: String?) : StartResult
}

/**
 * Opens ExecuServe's start confirmation and reports whether it started.
 *
 * ExecuServe does not start on another app's say-so: when it is not running it asks the
 * person holding the phone, and that confirmation can be switched off entirely in its
 * settings. When it is already running it answers at once, with no dialog and no address
 * ([StartResult.Running] with a null [StartResult.Running.openAiBaseUrl]). The input is the
 * package to ask, or null for whichever build is installed.
 *
 * The result arrives later, in the callback: make dependent calls there, not after `launch`.
 *
 * ```
 * val start = registerForActivityResult(StartExecuServe()) { result -> ... }
 * start.launch(null)
 * ```
 */
public class StartExecuServe : ActivityResultContract<String?, StartResult>() {
    override fun createIntent(context: Context, input: String?): Intent =
        ExecuServe.startIntent(input ?: ExecuServe.installedPackage(context) ?: ExecuServe.PACKAGE)

    override fun parseResult(resultCode: Int, intent: Intent?): StartResult =
        if (resultCode == Activity.RESULT_OK) {
            StartResult.Running(intent?.getStringExtra(ExecuServe.EXTRA_BASE_URL))
        } else {
            StartResult.NotStarted(intent?.getStringExtra(ExecuServe.EXTRA_ERROR))
        }
}

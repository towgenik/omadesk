package dev.omadesk.termux

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** What [TermuxBridge.state] knows about Termux from Omadesk's side. */
data class TermuxState(
    val installed: Boolean,
    val packageName: String?,
    /** Termux has the `RunCommandService` (Termux >= 0.95). */
    val runCommandServiceAvailable: Boolean,
    /** Omadesk was granted `com.termux.permission.RUN_COMMAND`. */
    val permissionGranted: Boolean,
    /**
     * `allow-external-apps` in Termux's properties. Android gives no way to read Termux's private
     * files, so this is `null` until a RUN_COMMAND attempt has told us: `true` after any accepted
     * command, `false` when Termux rejected one for the missing property.
     */
    val allowExternalApps: Boolean? = null,
    /** Termux version, so UI can warn that captured results need Termux 0.109+. */
    val versionCode: Long? = null,
    val versionName: String? = null,
)

/**
 * Runs commands inside Termux and captures their output, using Termux's public `RUN_COMMAND`
 * service intent. No root, no shell helper and no Termux private-file access is needed.
 *
 * Requirements on the device (see [setupInstructions]):
 *  - Termux installed,
 *  - Omadesk granted `com.termux.permission.RUN_COMMAND` (a dangerous permission),
 *  - `allow-external-apps=true` in `~/.termux/termux.properties`.
 *
 * Output capture uses a one-shot broadcast PendingIntent result, supported by Termux 0.109+. The
 * PendingIntent targets the non-exported [TermuxResultReceiver] declared in the manifest; Android
 * attributes a PendingIntent broadcast to the PendingIntent's creator (Omadesk), so delivery to the
 * non-exported receiver works while the Omadesk process is alive. If the process dies mid-command
 * the result is dropped; the caller's timeout handles that.
 *
 * Termux truncates results to about 100 KB combined stdout+stderr, see [TermuxResult.Ok]. A timeout
 * only stops Omadesk from waiting: Termux has no API to cancel a command that is already running,
 * so it may keep running inside Termux.
 *
 * Commands run in a non-login `bash -c` (Termux's own environment, not `~/.bashrc`); binaries that
 * installers place outside `$PREFIX/bin` must be symlinked or the caller must add the PATH itself.
 */
object TermuxBridge {
    private const val RESULT_ACTION_PREFIX = "dev.omadesk.termux.RESULT."

    /** Extra carrying the request id through the PendingIntent into [TermuxResultReceiver]. */
    internal const val EXTRA_REQUEST_ID = "dev.omadesk.termux.EXTRA_REQUEST_ID"

    private const val DEFAULT_PERMISSION_REQUEST = 7301
    private const val DEFAULT_TIMEOUT_MS = 60_000L

    private val requestCodes = AtomicInteger(1)

    /** In-flight background commands, keyed by request id; completed by [TermuxResultReceiver]. */
    private val pendingResults = ConcurrentHashMap<String, CompletableDeferred<TermuxResult>>()

    /** One installer at a time: concurrent `pkg`/`npm` runs in one prefix corrupt each other. */

    @Volatile private var allowExternalApps: Boolean? = null
    @Volatile private var lastError: String? = null

    /** True when either the release or the debug Termux package is installed. */
    fun isInstalled(context: Context): Boolean = installedPackage(context) != null

    /** Package name of the installed Termux, preferring [TermuxProtocol.PACKAGE_TERMUX]. */
    fun installedPackage(context: Context): String? {
        for (pkg in TermuxProtocol.TERMUX_PACKAGES) {
            if (packageInfo(context, pkg) != null) return pkg
        }
        return null
    }

    fun hasRunCommandPermission(context: Context): Boolean =
        context.checkSelfPermission(TermuxProtocol.PERMISSION_RUN_COMMAND) == PackageManager.PERMISSION_GRANTED

    fun state(context: Context): TermuxState {
        val app = context.applicationContext
        val pkg = installedPackage(app)
        val info = pkg?.let { packageInfo(app, it) }
        return TermuxState(
            installed = pkg != null,
            packageName = pkg,
            runCommandServiceAvailable = pkg != null && runCommandServiceAvailable(app, pkg),
            permissionGranted = hasRunCommandPermission(app),
            allowExternalApps = allowExternalApps,
            versionCode = info?.longVersionCode,
            versionName = info?.versionName,
        )
    }

    /** Last error message seen by the bridge, for status UI. Never contains command output. */
    fun lastError(): String? = lastError

    /**
     * Run [command] through Termux's bash and return its captured output.
     *
     * [workdir] defaults to Termux's home directory. [timeoutMs] bounds how long the caller waits
     * for a result, not the lifetime of the command inside Termux.
     */
    suspend fun run(
        context: Context,
        command: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        workdir: String? = null,
    ): TermuxResult = runCommand(
        context,
        TermuxProtocol.backgroundCommand(command, workdir),
        timeoutMs,
    )

    /**
     * Feed [script] to Termux's bash over stdin (`bash -s -- <args>`), so the script never has to
     * be written into Termux's private storage. [args] become the script's positional arguments.
     *
     * There is no TTY on stdin, so scripts must not prompt; installer UIs must pass their
     * non-interactive flag (`--yes`) and show the exact command themselves before running.
     */
    suspend fun runScript(
        context: Context,
        script: String,
        args: List<String> = emptyList(),
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        workdir: String? = null,
    ): TermuxResult = runCommand(
        context,
        TermuxProtocol.backgroundScript(script, args, workdir),
        timeoutMs,
    )

    /** Read an asset and run it in Termux as a stdin script, see [runScript]. */
    suspend fun runAssetScript(
        context: Context,
        assetPath: String,
        args: List<String> = emptyList(),
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        workdir: String? = null,
    ): TermuxResult {
        val script = try {
            context.assets.open(assetPath).bufferedReader().use { it.readText() }
        } catch (e: IOException) {
            return failure("Missing asset: $assetPath")
        }
        return runScript(context, script, args, timeoutMs, workdir)
    }

    private suspend fun runCommand(
        context: Context,
        spec: TermuxProtocol.RunCommandSpec,
        timeoutMs: Long,
    ): TermuxResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val pkg = installedPackage(app)
            ?: return@withContext failure("Termux is not installed", needInstall = true)
        if (!hasRunCommandPermission(app)) {
            return@withContext failure(
                "Omadesk is not allowed to run commands in Termux",
                needPermission = true,
            )
        }

        val requestId = UUID.randomUUID().toString()
        val result = CompletableDeferred<TermuxResult>()
        pendingResults[requestId] = result
        var pendingIntent: PendingIntent? = null
        try {
            pendingIntent = PendingIntent.getBroadcast(
                app,
                requestCodes.incrementAndGet(),
                Intent(app, TermuxResultReceiver::class.java)
                    .setAction(RESULT_ACTION_PREFIX + requestId)
                    .putExtra(EXTRA_REQUEST_ID, requestId),
                // FLAG_MUTABLE is required: PendingIntentRecord drops the sender's fill-in intent
                // entirely for immutable PendingIntents, and Termux delivers the result bundle as
                // extras of exactly such a fill-in intent (ResultSender.sendCommandResultData).
                // The base intent is explicit, so this is allowed on Android 14+.
                PendingIntent.FLAG_ONE_SHOT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0,
            )
            val intent = Intent().apply {
                setClassName(pkg, TermuxProtocol.RUN_COMMAND_SERVICE_CLASS)
                action = TermuxProtocol.ACTION_RUN_COMMAND
                putSpecExtras(spec)
                putExtra(TermuxProtocol.EXTRA_PENDING_INTENT, pendingIntent)
            }
            try {
                if (!startTermuxService(app, intent)) {
                    return@withContext failure(
                        "Termux did not accept the RUN_COMMAND intent; update Termux (0.95+)",
                    )
                }
            } catch (_: SecurityException) {
                return@withContext failure(
                    "Omadesk is not allowed to run commands in Termux",
                    needPermission = true,
                )
            } catch (_: Exception) {
                return@withContext failure(
                    "Termux refused the command intent (is Omadesk in the foreground?)",
                )
            }

            val outcome = withTimeoutOrNull(timeoutMs.coerceAtLeast(1)) { result.await() }
            if (outcome != null) return@withContext outcome
            failure(
                "Timed out after $timeoutMs ms waiting for Termux. The command may still be running " +
                    "inside Termux; capturing output requires Termux 0.109+ and a granted RUN_COMMAND permission.",
                needAllowExternalApps = allowExternalApps == false,
            )
        } finally {
            pendingResults.remove(requestId)
            pendingIntent?.cancel()
        }
    }

    /** Called by [TermuxResultReceiver] with the result broadcast sent by Termux. */
    internal fun deliverResult(intent: Intent) {
        val requestId = intent.getStringExtra(EXTRA_REQUEST_ID) ?: return
        val pending = pendingResults.remove(requestId) ?: return
        val bundle = intent.getBundleExtra(TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE)
        val parsed = if (bundle == null) {
            failure("Termux returned no result bundle")
        } else {
            TermuxProtocol.parseResult(bundleToMap(bundle)).also { remember(it) }
        }
        pending.complete(parsed)
    }

    private fun remember(result: TermuxResult) {
        when (result) {
            is TermuxResult.Ok -> {
                allowExternalApps = true
                lastError = null
            }
            is TermuxResult.Error -> {
                if (result.needAllowExternalApps) allowExternalApps = false
                lastError = result.message
            }
        }
    }

    /**
     * Intent that opens Termux's activity. TermuxActivity is `singleTask`, so an existing Termux
     * window is reused. Send it with `Desk.startOnDesk(...)` to land on the desktop display.
     */
    fun interactiveActivityIntent(context: Context): Intent {
        val pkg = installedPackage(context) ?: TermuxProtocol.PACKAGE_TERMUX
        return Intent()
            .setClassName(pkg, TermuxProtocol.TERMUX_ACTIVITY_CLASS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Intent for a foreground RUN_COMMAND session that runs [command] in a new Termux session.
     * Start it with `startService`/`startForegroundService`, then bring
     * [interactiveActivityIntent] to the front: the session action deliberately does not open
     * Termux itself. Null when Termux is not installed.
     */
    fun interactiveSessionIntent(context: Context, command: String): Intent? {
        val pkg = installedPackage(context) ?: return null
        return Intent().apply {
            setClassName(pkg, TermuxProtocol.RUN_COMMAND_SERVICE_CLASS)
            action = TermuxProtocol.ACTION_RUN_COMMAND
            putSpecExtras(TermuxProtocol.interactiveCommand(command))
        }
    }

    /**
     * Open Termux, starting [command] in a new foreground session first when given.
     *
     * The activity is opened even when the command could not be dispatched, so the user can fix
     * settings or run it by hand; [TermuxLaunch.Failed.activityOpened] says whether that worked.
     * Desk callers should instead start [interactiveSessionIntent] and launch
     * [interactiveActivityIntent] with `Desk.startOnDesk` (Termux may open its window on the phone
     * display first; move the task if it stays there).
     *
     * The cached `allow-external-apps` state never blocks the attempt: Termux is the source of
     * truth and the cache can be stale after the user changes `termux.properties` (a cached
     * "blocked" would otherwise lock them out until the app restarts). A rejection is shown by
     * Termux itself, and [TermuxState.allowExternalApps] is refreshed by the next background run.
     */
    fun runInteractive(context: Context, command: String? = null): TermuxLaunch {
        val app = context.applicationContext
        if (!isInstalled(app)) return TermuxLaunch.Failed("Termux is not installed", needInstall = true)

        var dispatchError: TermuxLaunch.Failed? = null
        if (!command.isNullOrBlank()) {
            dispatchError = when {
                !hasRunCommandPermission(app) -> TermuxLaunch.Failed(
                    "Omadesk is not allowed to run commands in Termux",
                    needPermission = true,
                )
                else -> try {
                    val intent = interactiveSessionIntent(app, command)
                    if (intent == null) {
                        TermuxLaunch.Failed("Termux is not installed", needInstall = true)
                    } else if (!startTermuxService(app, intent)) {
                        TermuxLaunch.Failed(
                            "Termux did not accept the RUN_COMMAND intent; update Termux (0.95+)",
                        )
                    } else {
                        null
                    }
                } catch (_: SecurityException) {
                    TermuxLaunch.Failed(
                        "Omadesk is not allowed to run commands in Termux",
                        needPermission = true,
                    )
                } catch (_: Exception) {
                    TermuxLaunch.Failed("Termux refused the command intent")
                }
            }
        }

        val opened = try {
            context.startActivity(interactiveActivityIntent(context))
            true
        } catch (_: Exception) {
            false
        }

        dispatchError?.let {
            lastError = it.message
            return it.copy(activityOpened = opened)
        }
        if (!opened) {
            lastError = "Could not open Termux"
            return TermuxLaunch.Failed("Could not open Termux")
        }
        lastError = null
        return TermuxLaunch.Started
    }

    /**
     * Intent for Termux: the activity for [command] = null, otherwise the foreground RUN_COMMAND
     * service intent (start it as a service, not as an activity). Prefer
     * [interactiveActivityIntent] / [interactiveSessionIntent] / [runInteractive].
     */
    fun launchIntent(context: Context, command: String? = null): Intent? =
        if (command.isNullOrBlank()) {
            if (isInstalled(context)) interactiveActivityIntent(context) else null
        } else {
            interactiveSessionIntent(context, command)
        }

    /** [runInteractive] as a boolean: true when the session/activity was dispatched. */
    fun launchInteractive(context: Context, command: String? = null): Boolean =
        runInteractive(context, command) is TermuxLaunch.Started

    /**
     * Ask for `com.termux.permission.RUN_COMMAND` if it is not granted yet.
     * Must be called with an Activity context. Returns true when a request was started; false
     * when Termux is not installed (nothing defines the permission) or it is already granted.
     */
    fun requestPermission(activity: Activity, requestCode: Int = DEFAULT_PERMISSION_REQUEST): Boolean {
        if (!isInstalled(activity)) return false
        if (hasRunCommandPermission(activity)) return false
        activity.requestPermissions(
            arrayOf(TermuxProtocol.PERMISSION_RUN_COMMAND),
            requestCode,
        )
        return true
    }

    /** App-info settings page where the Termux permission can be granted to Omadesk. */
    fun permissionSettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:" + context.packageName),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** App-info settings page of the installed Termux (for its storage/battery permissions). */
    fun termuxSettingsIntent(context: Context): Intent? {
        val pkg = installedPackage(context) ?: return null
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$pkg"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Short user-facing checklist for enabling the bridge. */
    fun setupInstructions(): String = """
        Termux setup:
        1. Install Termux (F-Droid/GitHub build recommended) and open it once.
        2. Grant Omadesk the RUN_COMMAND permission (dangerous, under "Additional permissions"):
           adb shell pm grant dev.omadesk com.termux.permission.RUN_COMMAND
           or Settings > Apps > Omadesk > Permissions.
        3. In Termux allow external commands, then reload:
           grep -qxF 'allow-external-apps=true' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps=true' >> ~/.termux/termux.properties
           termux-reload-settings
        4. Optional for harnesses that need shared storage: termux-setup-storage
    """.trimIndent()

    private fun Intent.putSpecExtras(spec: TermuxProtocol.RunCommandSpec) {
        putExtra(TermuxProtocol.EXTRA_COMMAND_PATH, spec.executable)
        if (spec.arguments.isNotEmpty()) {
            putExtra(TermuxProtocol.EXTRA_ARGUMENTS, spec.arguments.toTypedArray())
        }
        spec.stdin?.let { putExtra(TermuxProtocol.EXTRA_STDIN, it) }
        spec.workdir?.let { putExtra(TermuxProtocol.EXTRA_WORKDIR, it) }
        putExtra(TermuxProtocol.EXTRA_BACKGROUND, spec.background)
        spec.sessionAction?.let { putExtra(TermuxProtocol.EXTRA_SESSION_ACTION, it) }
        spec.shellName?.let { putExtra(TermuxProtocol.EXTRA_SHELL_NAME, it) }
        spec.label?.let { putExtra(TermuxProtocol.EXTRA_COMMAND_LABEL, it) }
        spec.description?.let { putExtra(TermuxProtocol.EXTRA_COMMAND_DESCRIPTION, it) }
    }

    /**
     * Start the Termux command service, returning false when no component accepted the intent
     * (for example a Termux version without `RunCommandService`). `startService` is the
     * documented API; if the caller is in the background on Android 8+, retry as a foreground
     * service start (Termux's service posts its own notification immediately).
     */
    private fun startTermuxService(context: Context, intent: Intent): Boolean {
        val started = try {
            context.startService(intent)
        } catch (e: IllegalStateException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                throw e
            }
        }
        return started != null
    }

    private fun runCommandServiceAvailable(context: Context, pkg: String): Boolean {
        val intent = Intent(TermuxProtocol.ACTION_RUN_COMMAND).setPackage(pkg)
        return try {
            context.packageManager.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(0))
                .isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun bundleToMap(bundle: Bundle): Map<String, Any?> {
        // Bundle.get(key) is deprecated in favour of typed getters, but the result keys have
        // mixed types (String, int) and are defined by Termux, so read them generically.
        val map = HashMap<String, Any?>(bundle.size())
        for (key in bundle.keySet()) map[key] = bundle.get(key)
        return map
    }

    private fun packageInfo(context: Context, pkg: String): PackageInfo? = try {
        context.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun failure(
        message: String,
        needPermission: Boolean = false,
        needInstall: Boolean = false,
        needAllowExternalApps: Boolean = false,
    ): TermuxResult.Error {
        lastError = message
        return TermuxResult.Error(
            message = message,
            needPermission = needPermission,
            needInstall = needInstall,
            needAllowExternalApps = needAllowExternalApps,
        )
    }
}

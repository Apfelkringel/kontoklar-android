package de.kontoklar.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TIME_BETWEEN_CHECKS = 12 * 60 * 60 * 1000L
private const val TIME_AFTER_FAILED_CHECK = 15 * 60 * 1000L

/**
 * Knows the newest release and brings it to Android's installer. The overview and the menu share one.
 * It either looks for a release or loads one, never both, because a check may delete old downloads.
 */
internal class AppUpdate(
    context: Context,
    private val scope: CoroutineScope,
    private val mayInstall: () -> Boolean = context.packageManager::canRequestPackageInstalls,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val fetch: suspend () -> AppRelease = ::fetchLatestRelease
) {
    private val context = context.applicationContext
    var latest by mutableStateOf<AppRelease?>(null)
        private set
    var checking by mutableStateOf(false)
        private set
    /** Percent of the running download, null while nothing is loaded. */
    private var progress by mutableStateOf<Int?>(null)
    private var installAfterCheck by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
        private set
    var askForPermission: () -> Unit = {}
    private var nextCheckAt = Long.MIN_VALUE
    private var searchFailed = false

    val available: AppRelease? get() = latest?.takeIf { isNewerVersion(it.version, BuildConfig.VERSION_NAME) }

    /** What the running installation does, null while there is none. The size of the download may be unknown. */
    val activity: String? get() = progress.let { percent ->
        if (percent != null && percent > 0) "Lädt … $percent %" else if (percent != null || installAfterCheck) "Lädt …" else null
    }

    /** Runs when the app comes to the front. Being offline is no error then. */
    fun checkNowAndThen() {
        if (now() >= nextCheckAt) check(quiet = true)
    }

    fun check(quiet: Boolean = false) {
        if (checking || progress != null) return
        checking = true
        if (!quiet) error = null
        scope.launch {
            try {
                latest = fetch()
                nextCheckAt = now() + TIME_BETWEEN_CHECKS
                if (searchFailed) error = null
                searchFailed = false
                if (available == null) withContext(Dispatchers.IO) { File(context.cacheDir, "updates").deleteRecursively() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                nextCheckAt = now() + TIME_AFTER_FAILED_CHECK
                if (!quiet || installAfterCheck) {
                    searchFailed = true
                    error = failure.ownMessage() ?: "Die Suche hat nicht geklappt. Prüfe deine Internetverbindung."
                }
            } finally {
                checking = false
            }
            if (installAfterCheck) {
                installAfterCheck = false
                install()
            }
        }
    }

    fun install() {
        if (progress != null) return
        if (checking) {
            installAfterCheck = true
            return
        }
        val release = available ?: return
        error = null
        if (!mayInstall()) {
            try {
                askForPermission()
            } catch (missing: ActivityNotFoundException) {
                error = "Erlaube KontoKlar in den Android-Einstellungen, Apps zu installieren."
            }
            return
        }
        progress = 0
        scope.launch {
            try {
                val apk = downloadVerifiedApk(context.cacheDir, release) { progress = it }
                withContext(Dispatchers.IO) { verifyUpdateApk(context, apk) }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
                context.startActivity(
                    Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (missing: ActivityNotFoundException) {
                error = "Auf diesem Gerät wurde kein Android-Paketinstaller gefunden."
            } catch (failure: Exception) {
                error = failure.ownMessage() ?: "Das Update konnte nicht geladen werden. Prüfe deine Internetverbindung."
            } finally {
                progress = null
            }
        }
    }

    fun permissionAnswered() {
        if (!mayInstall()) error = "Ohne diese Erlaubnis kann KontoKlar das Update nicht installieren."
        else if (available != null) install()
        else {
            // Android 11 ends the app when the permission is granted, so the release has to be found again.
            installAfterCheck = true
            check()
        }
    }

    /** The updater's own checks explain themselves in German. Everything else comes from the network or Android. */
    private fun Exception.ownMessage() = message?.takeIf { this is IllegalStateException || this is IllegalArgumentException }
}

@Composable
internal fun rememberAppUpdate(resumeVersion: Int): AppUpdate {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val update = remember { AppUpdate(context, scope) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { update.permissionAnswered() }
    update.askForPermission = { permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))) }
    LaunchedEffect(resumeVersion) { update.checkNowAndThen() }
    return update
}

@Composable
internal fun AppUpdateCard(update: AppUpdate) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { if (update.latest == null) update.check() }
    val latest = update.latest
    val available = update.available
    val activity = update.activity
    Line(
        "Version ${BuildConfig.VERSION_NAME}", if (update.checking || activity != null) "" else "Prüfen",
        when {
            update.checking -> "Suche nach einer neuen Version …"
            available != null -> "Version ${available.version} ist verfügbar"
            latest != null -> "Das ist die aktuelle Version"
            else -> "Ob es eine neuere Version gibt, ist nicht bekannt"
        },
        Tone.Good, if (available != null) Forest else Muted, onClick = { update.check() }
    )
    update.error?.let { Text(it, color = Late, fontSize = 13.sp) }
    if (available != null) {
        Button(onClick = update::install, Modifier.fillMaxWidth(), enabled = activity == null) {
            Text(activity ?: "Update installieren")
        }
        Note("KontoKlar prüft den Download auf Echtheit. Danach fragt Android, ob du installieren willst. Deine Daten bleiben erhalten.")
    }
    if (latest != null && latest.apkUrl.isNotBlank()) Line("App-Link teilen", "", onClick = {
        val share = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "KontoKlar ${latest.version}")
            .putExtra(Intent.EXTRA_TEXT, "KontoKlar ${latest.version} für Android: ${latest.apkUrl}")
        context.startActivity(Intent.createChooser(share, "App-Link teilen"))
    })
}

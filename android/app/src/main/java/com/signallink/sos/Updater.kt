package com.signallink.sos

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

data class UpdateState(
    val busy: Boolean = false,
    val message: String? = null,
    /** A checked download that is waiting to be installed. */
    val ready: String? = null,
)

/**
 * Updates the app from its GitHub releases, once a day on Wi-Fi. This is the only part of the app
 * that uses a network, and nothing else waits for it. Installing restarts the app, so an update
 * never installs by itself while this phone is sending an SOS, searching or helping.
 */
object Updater {
    private const val RELEASES = "https://github.com/Jitu31415/SOS1/releases"
    /** Every release has to carry the APK under this name. */
    private const val APK = "SignalLink-SOS.apk"
    private const val READY = "update_ready"
    private const val AUTOMATIC = "update_auto"
    private const val JOB = 1
    private const val CHANNEL = "updates"
    private const val NOTIFICATION_ID = 3
    private const val DAY_MS = 24 * 3_600_000L

    private val mutableState = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = mutableState.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = AtomicBoolean(false)

    fun version(context: Context): String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    fun isAutomatic(context: Context) = prefs(context).getBoolean(AUTOMATIC, true)

    fun setAutomatic(context: Context, on: Boolean) {
        prefs(context).edit { putBoolean(AUTOMATIC, on) }
        schedule(context)
    }

    /** Android asks once whether this app may install updates. Without that, each update needs a tap. */
    fun canInstall(context: Context) = context.packageManager.canRequestPackageInstalls()
    fun permissionIntent(context: Context) =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))

    fun schedule(context: Context) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        if (!isAutomatic(context)) jobs.cancel(JOB)
        else if (jobs.getPendingJob(JOB) == null) jobs.schedule( // scheduling again would restart the day
            JobInfo.Builder(JOB, ComponentName(context, UpdateJob::class.java))
                .setPeriodic(DAY_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setPersisted(true)
                .build()
        )
        mutableState.value = mutableState.value.copy(ready = readyVersion(context))
    }

    /** Looks for a newer release and downloads it. [daily] means nobody is waiting for the answer. */
    fun check(context: Context, daily: Boolean = false, done: () -> Unit = {}) {
        val app = context.applicationContext
        run(app, done) {
            say(app, tr("Checking…"), busy = true)
            val latest = latestVersion()
            if (latest == null || !isNewer(latest, version(app))) {
                discard(app)
                say(app, tr("You have the newest version."))
                return@run
            }
            if (latest != readyVersion(app)) download(app, latest)
            say(app, null)
            if (daily) {
                if (mayInstallNow(app)) commit(app)
                else notify(app, tr("SignalLink %s is ready", latest), tr("Open the app to install it."), null)
            }
        }
    }

    /** Someone pressed Install. Android closes the app to do it, and may ask them to confirm. */
    fun install(context: Context) {
        val app = context.applicationContext
        run(app) { commit(app) }
    }

    fun sosActive(context: Context) = prefs(context).getBoolean("active", false)

    private fun mayInstallNow(context: Context): Boolean {
        val process = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
        return Build.VERSION.SDK_INT >= 31 && canInstall(context) && !sosActive(context) &&
            // After a restart in the background Android hides Bluetooth signals from the app until
            // someone opens it, so an update would quietly make a helper deaf.
            !prefs(context).getBoolean("helper", false) &&
            process.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun run(context: Context, done: () -> Unit = {}, work: () -> Unit) {
        if (!busy.compareAndSet(false, true)) return done()
        scope.launch {
            try {
                work()
            } catch (e: IOException) {
                say(context, tr("Could not update: %s", e.message ?: tr("there is no connection")))
            } catch (e: RuntimeException) { // from Android's installer
                discard(context)
                say(context, tr("Could not update: %s", e.message ?: tr("Android refused it")))
            } finally {
                busy.set(false)
                done()
            }
        }
    }

    private fun say(context: Context, message: String?, busy: Boolean = false) {
        mutableState.value = UpdateState(busy, message, readyVersion(context))
    }

    // ---------------------------------------------------------------- download

    private fun file(context: Context) = File(context.filesDir, "update.apk")

    private fun readyVersion(context: Context) = prefs(context).getString(READY, null)
        ?.takeIf { file(context).exists() && isNewer(it, version(context)) }

    private fun discard(context: Context) {
        file(context).delete()
        prefs(context).edit { remove(READY) }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", "SignalLink")
    }

    /** GitHub answers releases/latest by redirecting to the newest tag. Null if there is no release. */
    private fun latestVersion(): String? {
        val connection = open("$RELEASES/latest")
        try {
            connection.instanceFollowRedirects = false
            if (connection.responseCode !in 300..399) throw IOException(tr("GitHub answered %s", connection.responseCode))
            return versionIn(connection.getHeaderField("Location"))
        } finally {
            connection.disconnect()
        }
    }

    private fun download(context: Context, version: String) {
        discard(context)
        val part = File(context.filesDir, "update.part")
        val connection = open("$RELEASES/download/v$version/$APK")
        try {
            connection.setRequestProperty("Accept-Encoding", "identity") // so that the size is known
            if (connection.responseCode != 200) throw IOException(tr("the download answered %s", connection.responseCode))
            val total = connection.contentLengthLong
            var got = 0L
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        got += n
                        say(context, if (total > 0) tr("Downloading %s, %s%", version, got * 100 / total) else tr("Downloading %s", version), busy = true)
                    }
                }
            }
            if (total > 0 && got != total) throw IOException(tr("the download is incomplete"))
            wrongWith(context, part)?.let { throw IOException(it) }
            if (!part.renameTo(file(context))) throw IOException(tr("the download could not be saved"))
            prefs(context).edit { putString(READY, version) }
        } finally {
            connection.disconnect()
            part.delete()
        }
    }

    /** Only an app signed with the same key is accepted. Android checks this again when installing. */
    private fun wrongWith(context: Context, apk: File): String? {
        val packages = context.packageManager
        val current = packages.getPackageInfo(context.packageName, signatures)
        val update = packages.getPackageArchiveInfo(apk.path, signatures) ?: return tr("the download is damaged")
        return when {
            update.packageName != context.packageName -> tr("the download is a different app")
            number(update) <= number(current) -> tr("the download is not newer")
            signers(update).isEmpty() || signers(update) != signers(current) -> tr("the download is signed with a different key")
            else -> null
        }
    }

    @Suppress("DEPRECATION") // the replacements need Android 9
    private val signatures = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun number(info: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<String> =
        (if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures)
            ?.map { it.toCharsString() }?.toSet().orEmpty()

    /** The version at the end of a release address, such as …/releases/tag/v3.1 */
    internal fun versionIn(address: String?): String? =
        address?.substringAfter("$RELEASES/tag/v", "")?.takeIf { Regex("""\d+(\.\d+)*""").matches(it) }

    /** Number by number, so that 3.10 is newer than 3.9. */
    internal fun isNewer(candidate: String, current: String): Boolean {
        val a = candidate.split('.').map { it.toIntOrNull() ?: return false }
        val b = current.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val difference = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
            if (difference != 0) return difference > 0
        }
        return false
    }

    // ---------------------------------------------------------------- install

    private fun commit(context: Context) {
        val version = readyVersion(context) ?: return
        if (sosActive(context)) return say(context, tr("Stop your SOS before you update."))
        say(context, tr("Installing %s…", version), busy = true)
        val apk = file(context)
        val installer = context.packageManager.packageInstaller
        val id = installer.createSession(
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        )
        installer.openSession(id).use { session ->
            session.openWrite("update", 0, apk.length()).use { output ->
                apk.inputStream().use { it.copyTo(output) }
                session.fsync(output)
            }
            // Mutable because Android adds the result to it. It names our own receiver, so nobody else gets it.
            val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val result = PendingIntent.getBroadcast(
                context, 3, Intent(context, UpdateReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or mutable,
            )
            session.commit(result.intentSender)
        }
    }

    internal fun installResult(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                say(context, null)
                notify(context, tr("Finish updating SignalLink"), tr("Tap to let Android install it."), confirm)
                try {
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: RuntimeException) {
                    // Not allowed from the background; the notification does it.
                }
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> say(context, null) // they said no; keep the download
            else -> {
                discard(context)
                say(context, tr("Could not update: %s", intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: tr("Android refused it")))
            }
        }
    }

    /** The first thing the new version runs. Android stopped everything to install it. */
    internal fun installed(context: Context) {
        discard(context)
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        schedule(context)
        resume(context)
    }

    /** Everything stopped: an update, a restart of the phone, or a kill. See [KeepAlive]. */
    internal fun resume(context: Context) {
        // Started from the background, a helper would hear nothing, so it needs a tap.
        if (prefs(context).getBoolean("helper", false) && !HelperService.active.value) {
            notify(context, tr("SignalLink had to restart"), tr("Tap to carry on helping SOS messages travel further."), null)
        }
        try {
            QuakeService.resumeIfWanted(context)
        } catch (_: RuntimeException) {
            // Opening the app starts it again.
        }
        try {
            SosService.resumeIfInterrupted(context)
        } catch (_: RuntimeException) {
            notify(context, tr("Your SOS has stopped"), tr("Tap to start it again."), null)
        }
    }

    private fun notify(context: Context, title: String, text: String, target: Intent?) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, tr("Updates"), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            context, 4, target ?: Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            NOTIFICATION_ID,
            Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_sos).setContentTitle(title).setContentText(text)
                .setContentIntent(open).setAutoCancel(true).build(),
        )
    }
}

class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Updater.check(this, daily = true) { jobFinished(params, false) }
        return true
    }

    /** The Wi-Fi went away. The download fails by itself, and tomorrow is soon enough to try again. */
    override fun onStopJob(params: JobParameters) = false
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = when (intent.action) {
        Intent.ACTION_MY_PACKAGE_REPLACED -> Updater.installed(context)
        Intent.ACTION_BOOT_COMPLETED -> Updater.resume(context)
        else -> Updater.installResult(context, intent)
    }
}

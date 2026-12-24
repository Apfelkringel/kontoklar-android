package de.kontoklar.app

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.net.HttpURLConnection
import java.net.URL

data class AppRelease(val version: String, val apkUrl: String, val sha256: String, val notes: String)

data class ReleaseHistoryEntry(val version: String, val publishedAt: String, val notes: String, val apkUrl: String)

suspend fun fetchReleaseHistory(limit: Int = 10): List<ReleaseHistoryEntry> = withContext(Dispatchers.IO) {
    val safeLimit = limit.coerceIn(1, 20)
    val connection = URL("https://api.github.com/repos/Apfelkringel/kontoklar-android/releases?per_page=$safeLimit")
        .openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "KontoKlar-Android-Updater")
        require(connection.responseCode in 200..299) { "GitHub antwortet mit HTTP ${connection.responseCode}." }
        val releases = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
        (0 until releases.length()).map { index ->
            val release = releases.getJSONObject(index)
            val tag = release.getString("tag_name")
            val notes = release.optString("body").trim()
            val publishedAt = release.optString("published_at")
            val apkUrl = (0 until (release.optJSONArray("assets")?.length() ?: 0)).mapNotNull { i ->
                val asset = release.getJSONArray("assets").getJSONObject(i)
                if (asset.optString("name").endsWith(".apk", ignoreCase = true)) asset.optString("browser_download_url") else null
            }.firstOrNull().orEmpty()
            ReleaseHistoryEntry(tag.removePrefix("v"), publishedAt, notes.take(1500), apkUrl)
        }
    } finally {
        connection.disconnect()
    }
}

suspend fun fetchLatestRelease(): AppRelease = withContext(Dispatchers.IO) {
    val connection = URL("https://api.github.com/repos/Apfelkringel/kontoklar-android/releases/latest")
        .openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "KontoKlar-Android-Updater")
        if (connection.responseCode !in 200..299) error("GitHub antwortet mit HTTP ${connection.responseCode}.")
        val release = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        val apk = release.getJSONArray("assets").let { assets ->
            (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name").endsWith(".apk", ignoreCase = true) }
        } ?: error("Das neueste Release enthält noch keine APK.")
        val apkUrl = apk.getString("browser_download_url")
        val sha256 = apk.optString("digest").removePrefix("sha256:")
        require(URL(apkUrl).let { it.protocol == "https" && it.host == "github.com" }) { "Ungültige APK-Adresse." }
        require(isValidSha256(sha256)) { "Für diese APK fehlt ein gültiger SHA-256-Prüfwert." }
        AppRelease(
            version = release.getString("tag_name").removePrefix("v"),
            apkUrl = apkUrl,
            sha256 = sha256.lowercase(),
            notes = release.optString("body").take(700)
        )
    } finally {
        connection.disconnect()
    }
}

fun isValidSha256(value: String): Boolean = value.matches(Regex("[0-9a-fA-F]{64}"))

/** A download that was cancelled ends first, because the next one writes the same file. */
private val downloads = Mutex()

/** A file that was already loaded and still matches the checksum is used again. */
internal suspend fun downloadVerifiedApk(
    cacheDir: File,
    release: AppRelease,
    connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    onProgress: (Int) -> Unit = {}
): File = withContext(Dispatchers.IO) {
    downloads.withLock {
        require(isValidSha256(release.sha256)) { "Ungültiger SHA-256-Prüfwert." }
        val updatesDir = File(cacheDir, "updates").apply { check(isDirectory || mkdirs()) { "Update-Speicher ist nicht verfügbar." } }
        val partial = File(updatesDir, "kontoklar-${release.version}.apk.part")
        val verified = File(updatesDir, "kontoklar-${release.version}.apk")
        val expectedDigest = release.sha256.lowercase().chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        updatesDir.listFiles().orEmpty().filter { it != verified }.forEach(File::delete)
        if (verified.exists() && MessageDigest.isEqual(sha256(verified), expectedDigest)) return@withLock verified
        val connection = openVerifiedUpdateConnection(release.apkUrl, connect)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytes = 0L
            val expectedBytes = connection.contentLengthLong
            connection.inputStream.use { input ->
                partial.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        ensureActive()
                        if (count < 0) break
                        totalBytes += count
                        require(totalBytes <= 150L * 1024 * 1024) { "Die APK ist unerwartet groß." }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        if (expectedBytes > 0) onProgress((totalBytes * 100 / expectedBytes).toInt().coerceAtMost(100))
                    }
                }
            }
            require(totalBytes > 0 && MessageDigest.isEqual(digest.digest(), expectedDigest)) {
                "Die APK-Prüfung ist fehlgeschlagen. Es wurde nichts installiert."
            }
            check(!verified.exists() || verified.delete()) { "Vorheriger Download konnte nicht ersetzt werden." }
            check(partial.renameTo(verified)) { "APK konnte nicht bereitgestellt werden." }
            verified
        } catch (failure: Exception) {
            partial.delete()
            throw failure
        } finally {
            connection.disconnect()
        }
    }
}

private fun sha256(file: File): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        generateSequence { input.read(buffer).takeIf { it >= 0 } }.forEach { digest.update(buffer, 0, it) }
    }
    return digest.digest()
}

private val ALLOWED_UPDATE_HOSTS = setOf(
    "github.com",
    "release-assets.githubusercontent.com",
    "objects.githubusercontent.com",
    "github-releases.githubusercontent.com"
)

internal fun isAllowedUpdateHost(host: String): Boolean = host.lowercase() in ALLOWED_UPDATE_HOSTS

/** Follows only HTTPS redirects that stay within GitHub's download hosts. The answer is already there on return, so headers belong here. */
private fun openVerifiedUpdateConnection(initialUrl: String, connect: (URL) -> HttpURLConnection): HttpURLConnection {
    var currentUrl = URL(initialUrl)
    repeat(4) { attempt ->
        require(currentUrl.protocol == "https" && isAllowedUpdateHost(currentUrl.host)) {
            "Die APK-Weiterleitung führt zu einem nicht erlaubten Ziel."
        }
        val connection = connect(currentUrl).apply {
            instanceFollowRedirects = false
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "KontoKlar-Android-Updater")
        }
        val status = connection.responseCode
        if (status in 200..299) return connection
        if (status in 300..399 && attempt < 3) {
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            require(!location.isNullOrBlank()) { "Die APK-Weiterleitung enthält kein Ziel." }
            currentUrl = URL(currentUrl, location)
        } else {
            connection.disconnect()
            error("Download nicht verfügbar.")
        }
    }
    error("Zu viele APK-Weiterleitungen.")
}

fun isNewerVersion(remote: String, local: String): Boolean {
    val remoteParts = remote.removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }
    val localParts = local.removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }
    for (index in 0 until maxOf(remoteParts.size, localParts.size)) {
        val comparison = (remoteParts.getOrElse(index) { 0 }).compareTo(localParts.getOrElse(index) { 0 })
        if (comparison != 0) return comparison > 0
    }
    return false
}

internal fun isInstallablePackageUpdate(
    installedPackage: String?,
    installedVersionCode: Long,
    candidatePackage: String?,
    candidateVersionCode: Long
): Boolean = installedPackage != null && installedPackage == candidatePackage && candidateVersionCode > installedVersionCode

internal fun sameSigningCertificates(installed: Set<String>, candidate: Set<String>): Boolean =
    installed.isNotEmpty() && installed == candidate

/** Check the APK's Android package metadata and signing identity before handing it to the installer. */
fun verifyUpdateApk(context: Context, apk: File) {
    val packageManager = context.packageManager
    val installedInfo = packageManager.getPackageInfoCompat(context.packageName)
    val candidateInfo = packageManager.getPackageArchiveInfoCompat(apk.absolutePath)
        ?: error("Die heruntergeladene Datei ist kein gültiges Android-Installationspaket.")

    require(isInstallablePackageUpdate(
        installedPackage = installedInfo.packageName,
        installedVersionCode = installedInfo.longVersionCodeCompat(),
        candidatePackage = candidateInfo.packageName,
        candidateVersionCode = candidateInfo.longVersionCodeCompat()
    )) { "Das APK gehört nicht zu KontoKlar oder ist keine neuere Version." }

    val installedCertificates = installedInfo.signingCertificates()
    val candidateCertificates = candidateInfo.signingCertificates()
    require(sameSigningCertificates(installedCertificates, candidateCertificates)) {
        "Der Signaturschlüssel des Updates passt nicht zu dieser Installation. Es wurde nichts installiert."
    }
}

@Suppress("DEPRECATION")
private fun PackageManager.getPackageInfoCompat(packageName: String): PackageInfo =
    if (Build.VERSION.SDK_INT >= 33) getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
    else getPackageInfo(packageName, if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)

@Suppress("DEPRECATION")
private fun PackageManager.getPackageArchiveInfoCompat(path: String): PackageInfo? =
    if (Build.VERSION.SDK_INT >= 33) getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
    else getPackageArchiveInfo(path, if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)

@Suppress("DEPRECATION")
private fun PackageInfo.longVersionCodeCompat(): Long =
    if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

@Suppress("DEPRECATION")
private fun PackageInfo.signingCertificates(): Set<String> {
    val signatures = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
    return signatures.orEmpty().mapTo(linkedSetOf()) { signature ->
        MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { byte -> "%02x".format(byte) }
    }
}

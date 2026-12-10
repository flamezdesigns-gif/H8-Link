package com.tidradio.h8link.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

data class CloudReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val releaseTag: String,
    val expectedSha256: String = ""
)

data class CloudReleaseInfo(
    val repoSlug: String,
    val latestTag: String,
    val releaseName: String,
    val releaseNotes: String,
    val publishedAt: String,
    val htmlUrl: String,
    val apkAsset: CloudReleaseAsset?,
    val firmwareAssets: List<CloudReleaseAsset>,
    val sha256Map: Map<String, String> = emptyMap()
)

/**
 * Zero-dependency GitHub Releases OTA Updater & Cloud Radio Firmware Catalog.
 *
 * Supports:
 *  - Checking latest GitHub Release tag vs installed app version (semver comparison)
 *  - Downloading signed/debug APKs with live progress & SHA-256 verification
 *  - Listing & downloading TD-H8 Gen 4 firmware images (.fw / .bin) from GitHub Releases
 *    with automatic SHA256SUMS.txt verification so you can flash any radio from anywhere!
 */
object GitHubReleaseUpdater {

    // Default public GitHub repository for OTA APK updates & cloud TD-H8 Gen 4 firmware
    const val DEFAULT_REPO_SLUG = "flamezdesigns-gif/H8-Link"

    fun normalizeVersion(tag: String): List<Int> {
        val cleaned = tag.trim().removePrefix("v").removePrefix("V").substringBefore("-")
        return cleaned.split(".").map { it.toIntOrNull() ?: 0 }
    }

    /** Returns true if [remoteTag] is strictly newer than [installedVersion]. */
    fun isNewerVersion(remoteTag: String, installedVersion: String): Boolean {
        val r = normalizeVersion(remoteTag)
        val l = normalizeVersion(installedVersion)
        val n = maxOf(r.size, l.size)
        for (i in 0 until n) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }

    fun parseSha256Sums(text: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val parts = trimmed.split(Regex("\\s+"), limit = 2)
            if (parts.size == 2 && parts[0].length == 64 && parts[0].all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                val fileName = parts[1].trim().removePrefix("*").substringAfterLast('/')
                map[fileName] = parts[0].uppercase(Locale.US)
            }
        }
        return map
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
    }

    fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { inp ->
            val buf = ByteArray(16384)
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
    }

    private fun openGitHubConnection(urlStr: String, token: String = "", accept: String = "application/vnd.github+json"): HttpURLConnection {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12_000
            readTimeout = 25_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "H8-Link-Android-Updater")
            setRequestProperty("Accept", accept)
            if (token.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${token.trim()}")
            }
        }
        return conn
    }

    suspend fun fetchLatestRelease(repoSlug: String, token: String = ""): Result<CloudReleaseInfo> = withContext(Dispatchers.IO) {
        val slug = repoSlug.trim().removePrefix("https://github.com/").trim('/')
        if (!slug.contains("/")) {
            return@withContext Result.failure(IllegalArgumentException("Use owner/repo format (e.g. myuser/H8-Link)"))
        }
        try {
            val apiUrl = "https://api.github.com/repos/$slug/releases/latest"
            val conn = openGitHubConnection(apiUrl, token)
            val code = conn.responseCode
            if (code == 404) {
                return@withContext Result.failure(IllegalStateException("No GitHub Release published yet for $slug"))
            }
            if (code !in 200..299) {
                val err = try { conn.errorStream?.bufferedReader()?.readText()?.take(180) } catch (_: Exception) { null }
                return@withContext Result.failure(IllegalStateException("GitHub HTTP $code: ${err ?: conn.responseMessage}"))
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "")
            val name = json.optString("name", tag)
            val notes = json.optString("body", "")
            val publishedAt = json.optString("published_at", "")
            val htmlUrl = json.optString("html_url", "https://github.com/$slug/releases")
            val assetsArr = json.optJSONArray("assets") ?: JSONArray()

            val rawAssets = mutableListOf<CloudReleaseAsset>()
            var shaAssetUrl: String? = null
            for (i in 0 until assetsArr.length()) {
                val a = assetsArr.getJSONObject(i)
                val aName = a.optString("name", "")
                val dl = a.optString("browser_download_url", "")
                val sz = a.optLong("size", 0L)
                if (aName.equals("SHA256SUMS.txt", ignoreCase = true) || aName.equals("sha256sums.txt", ignoreCase = true)) {
                    shaAssetUrl = dl
                }
                rawAssets.add(CloudReleaseAsset(aName, dl, sz, tag))
            }

            // Optional SHA256SUMS.txt auto-fetch for cryptographic integrity verification
            val shaMap = if (!shaAssetUrl.isNullOrBlank()) {
                try {
                    val sc = openGitHubConnection(shaAssetUrl, token, accept = "application/octet-stream")
                    if (sc.responseCode in 200..299) {
                        parseSha256Sums(sc.inputStream.bufferedReader().use { it.readText() })
                    } else emptyMap()
                } catch (_: Exception) {
                    emptyMap()
                }
            } else {
                emptyMap()
            }

            val enriched = rawAssets.map { a ->
                a.copy(expectedSha256 = shaMap[a.name] ?: "")
            }

            val apkAsset = enriched.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
            val fwAssets = enriched.filter {
                it.name.endsWith(".fw", ignoreCase = true) || it.name.endsWith(".bin", ignoreCase = true)
            }

            Result.success(
                CloudReleaseInfo(
                    repoSlug = slug,
                    latestTag = tag,
                    releaseName = name,
                    releaseNotes = notes,
                    publishedAt = publishedAt,
                    htmlUrl = htmlUrl,
                    apkAsset = apkAsset,
                    firmwareAssets = fwAssets,
                    sha256Map = shaMap
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun downloadAssetToFile(
        asset: CloudReleaseAsset,
        destFile: File,
        token: String = "",
        onProgress: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            destFile.parentFile?.mkdirs()
            val conn = openGitHubConnection(asset.downloadUrl, token, accept = "application/octet-stream")
            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException("Download HTTP $code"))
            }
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: asset.sizeBytes.coerceAtLeast(1L)
            BufferedInputStream(conn.inputStream).use { inp ->
                FileOutputStream(destFile).use { fos ->
                    val buf = ByteArray(16384)
                    var readTotal = 0L
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        fos.write(buf, 0, n)
                        readTotal += n
                        onProgress((readTotal.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                    }
                    fos.flush()
                }
            }
            if (asset.expectedSha256.isNotBlank()) {
                val actual = sha256File(destFile)
                if (!actual.equals(asset.expectedSha256, ignoreCase = true)) {
                    destFile.delete()
                    return@withContext Result.failure(
                        IllegalStateException("SHA-256 mismatch! Expected ${asset.expectedSha256.take(12)}, got ${actual.take(12)}")
                    )
                }
            }
            onProgress(1f)
            Result.success(destFile)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun downloadAssetBytes(
        asset: CloudReleaseAsset,
        token: String = "",
        onProgress: (Float) -> Unit = {}
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        try {
            val conn = openGitHubConnection(asset.downloadUrl, token, accept = "application/octet-stream")
            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException("Download HTTP $code"))
            }
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: asset.sizeBytes.coerceAtLeast(1L)
            val baos = ByteArrayOutputStream(total.toInt().coerceIn(4096, 2_000_000))
            BufferedInputStream(conn.inputStream).use { inp ->
                val buf = ByteArray(16384)
                var readTotal = 0L
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    baos.write(buf, 0, n)
                    readTotal += n
                    onProgress((readTotal.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                }
            }
            val bytes = baos.toByteArray()
            if (asset.expectedSha256.isNotBlank()) {
                val actual = sha256Hex(bytes)
                if (!actual.equals(asset.expectedSha256, ignoreCase = true)) {
                    return@withContext Result.failure(
                        IllegalStateException("SHA-256 mismatch! Expected ${asset.expectedSha256.take(12)}, got ${actual.take(12)}")
                    )
                }
            }
            onProgress(1f)
            Result.success(bytes)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

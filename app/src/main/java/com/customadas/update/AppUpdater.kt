package com.customadas.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.customadas.BuildConfig
import com.customadas.nav.RouteClient
import com.customadas.util.tr
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * ADAS Mobile: tombol "Cek update" di Pengaturan → Sistem. Membaca daftar rilis GitHub [BuildConfig.UPDATE_REPO]
 * (tag `phone-N`, N = nomor build CI), mengunduh APK yang lebih baru ke cache, lalu membuka pemasang Android.
 * APK ditandatangani kunci tetap yang sama → terpasang di atas versi lama tanpa uninstall.
 * Jaringan hanya saat tombol diketuk; tidak ada data pengguna yang dikirim (User-Agent generik).
 */
object AppUpdater {
    private const val TAG = "AppUpdater"

    data class Release(val build: Int, val apkUrl: String, val sizeBytes: Long)

    val enabled: Boolean get() = BuildConfig.UPDATE_REPO.isNotEmpty()

    /** Rilis `phone-N` terbaru yang punya aset .apk, atau null. Murni (diuji JVM). */
    fun newest(json: String): Release? {
        val arr = JSONArray(json)
        var best: Release? = null
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            if (r.optBoolean("draft")) continue
            val n = r.optString("tag_name").removePrefix("phone-").toIntOrNull() ?: continue
            if (!r.optString("tag_name").startsWith("phone-")) continue
            val assets = r.optJSONArray("assets") ?: continue
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                if (!a.optString("name").endsWith(".apk")) continue
                if (best == null || n > best.build) best = Release(n, a.optString("browser_download_url"), a.optLong("size"))
                break
            }
        }
        return best
    }

    sealed class Check {
        data class Available(val release: Release) : Check()
        object UpToDate : Check()
        data class Failed(val reason: String) : Check()
    }

    /** Jaringan — panggil di luar thread utama. */
    fun check(): Check {
        val res = RouteClient.httpGetDetailed("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases?per_page=20")
        val body = res.body ?: return Check.Failed(if (res.error == "HTTP 404") tr("update source is not public", "sumber update belum publik") else res.error)
        val r = try { newest(body) } catch (e: Exception) { return Check.Failed(e.javaClass.simpleName) } ?: return Check.UpToDate
        return if (r.build > BuildConfig.UPDATE_BUILD) Check.Available(r) else Check.UpToDate
    }

    /** Unduh APK ke cache (jaringan, di luar thread utama). [progress] 0..1. @return file atau null. */
    fun download(ctx: Context, r: Release, progress: (Float) -> Unit): File? {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val out = File(dir, "adas-mobile-${r.build}.apk")
        var conn: HttpURLConnection? = null
        return try {
            var url = URL(r.apkUrl)
            var hops = 0
            while (true) {   // GitHub → objects.githubusercontent.com (pengalihan antar host)
                conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000; readTimeout = 30_000; instanceFollowRedirects = false
                    setRequestProperty("User-Agent", RouteClient.USER_AGENT)
                }
                val code = conn.responseCode
                if (code in 300..399 && hops++ < 5) { url = URL(url, conn.getHeaderField("Location")); conn.disconnect(); continue }
                if (code != 200) { Log.w(TAG, "HTTP $code"); return null }
                break
            }
            val c = conn!!
            val total = if (c.contentLengthLong > 0) c.contentLengthLong else r.sizeBytes
            c.inputStream.use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        o.write(buf, 0, n); done += n
                        if (total > 0) progress((done.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
            out
        } catch (e: Exception) {
            Log.w(TAG, "unduh gagal: ${e.javaClass.simpleName}"); out.delete(); null
        } finally { conn?.disconnect() }
    }

    /** Android 8+: app perlu izin "Pasang app tak dikenal" — false = buka layar izinnya dulu. */
    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * Android Auto hanya menampilkan app Car App Library yang tercatat dipasang dari Google Play. Bila app dipasang
     * lewat KingInstaller (installer = Play), memasang update lewat pemasang biasa menghapus catatan itu → app hilang
     * dari peluncur Android Auto. Dalam kasus itu update diunduh lewat browser (ke Download) untuk dipasang ulang
     * dengan KingInstaller.
     */
    fun installedFromPlay(ctx: Context): Boolean = try {
        val pm = ctx.packageManager
        val src = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            pm.getInstallSourceInfo(ctx.packageName).installingPackageName
        else @Suppress("DEPRECATION") pm.getInstallerPackageName(ctx.packageName)
        src == PLAY_STORE
    } catch (e: Exception) { false }

    const val PLAY_STORE = "com.android.vending"

    /** Buka URL APK di browser → tersimpan di folder Download. */
    fun openInBrowser(ctx: Context, r: Release) {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.apkUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.updates", apk)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

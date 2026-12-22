package com.neomusic.qq.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Checks `https://api.github.com/repos/KtFAX821/KtMusic/releases/latest` on app resume
 * (retrying automatically on next resume if a previous check failed) and supports
 * on-demand manual checks from the Settings screen.
 */
object GitHubUpdater {
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/KtFAX821/KtMusic/releases/latest"
    private const val FALLBACK_RELEASE_URL = "https://github.com/KtFAX821/KtMusic/releases/latest"

    data class ReleaseInfo(
        val tagName: String,
        val body: String,
        val downloadUrl: String,
    )

    /**
     * Pure-JVM state controller for auto/manual update checks.
     * - Auto-check is suppressed only after a check has actually succeeded in this process.
     * - Failed checks clear [inFlight] without locking out future auto-check retries.
     * - Manual checks always run (unless another check is already in flight).
     */
    class UpdateCheckController {
        private val inFlight = AtomicBoolean(false)
        private val succeeded = AtomicBoolean(false)

        fun tryBegin(manual: Boolean): Boolean {
            if (!manual && succeeded.get()) return false
            return inFlight.compareAndSet(false, true)
        }

        fun finish(success: Boolean) {
            if (success) succeeded.set(true)
            inFlight.set(false)
        }

        fun isInFlight(): Boolean = inFlight.get()
        fun hasSucceeded(): Boolean = succeeded.get()
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val controller = UpdateCheckController()

    @Volatile
    private var lastActivityRef: WeakReference<Activity>? = null

    fun register(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                lastActivityRef = WeakReference(activity)
                checkAsync(activity)
                CredentialRefresher.onAppResumed(activity)
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    fun checkAsync(activity: Activity) {
        startCheck(activity, manual = false)
    }

    fun checkManual(activity: Activity? = lastActivityRef?.get()) {
        val act = activity ?: return
        if (controller.isInFlight()) {
            mainHandler.post {
                if (!act.isFinishing && !act.isDestroyed) {
                    Toast.makeText(act, "正在检查更新…", Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        mainHandler.post {
            if (!act.isFinishing && !act.isDestroyed) {
                Toast.makeText(act, "正在检查更新…", Toast.LENGTH_SHORT).show()
            }
        }
        startCheck(act, manual = true)
    }

    private fun startCheck(activity: Activity, manual: Boolean) {
        if (!controller.tryBegin(manual)) return
        val currentVersion = runCatching {
            activity.packageManager.getPackageInfo(activity.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
        executor.execute {
            var ok = false
            try {
                if (!manual) Thread.sleep(3000L)
                val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "KtMusic/$currentVersion")
                }
                try {
                    if (conn.responseCode != 200) {
                        if (manual) postToast(activity, "检查更新失败 (HTTP ${conn.responseCode})")
                        return@execute
                    }
                    val text = conn.inputStream.bufferedReader().use { it.readText() }
                    val info = parseLatestRelease(text) ?: run {
                        if (manual) postToast(activity, "检查更新失败，响应解析异常")
                        return@execute
                    }
                    ok = true
                    if (isNewer(info.tagName, currentVersion)) {
                        mainHandler.post {
                            if (activity.isFinishing || activity.isDestroyed) return@post
                            AlertDialog.Builder(activity)
                                .setTitle("发现新版本 ${info.tagName}")
                                .setMessage(info.body.ifBlank { "KtMusic ${info.tagName} 已发布，是否前往 GitHub Releases 下载更新？" })
                                .setPositiveButton("立即更新") { _, _ ->
                                    runCatching {
                                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.downloadUrl)))
                                    }
                                }
                                .setNegativeButton("稍后再说", null)
                                .show()
                        }
                    } else if (manual) {
                        val verLabel = currentVersion.ifBlank { "未知" }
                        postToast(activity, "当前已是最新版本 (v$verLabel)")
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (_: Throwable) {
                if (manual) postToast(activity, "检查更新失败，请检查网络连接")
            } finally {
                controller.finish(ok)
            }
        }
    }

    private fun postToast(activity: Activity, msg: String) {
        mainHandler.post {
            if (!activity.isFinishing && !activity.isDestroyed) {
                Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Hosts that should preserve the system ProxySelector instead of being forced to Proxy.NO_PROXY.
     */
    fun shouldBypassDirectProxy(host: String?): Boolean {
        val h = host?.trim()?.lowercase(Locale.US).orEmpty()
        if (h.isEmpty()) return false
        return h == "github.com" ||
            h.endsWith(".github.com") ||
            h == "githubusercontent.com" ||
            h.endsWith(".githubusercontent.com")
    }

    fun parseLatestRelease(jsonText: String): ReleaseInfo? {
        return runCatching {
            val obj = Json.parseToJsonElement(jsonText) as? JsonObject ?: return null
            val tag = obj["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (tag.isEmpty()) return null
            val body = obj["body"]?.jsonPrimitive?.contentOrNull.orEmpty().take(600)
            var url = obj["html_url"]?.jsonPrimitive?.contentOrNull?.ifBlank { FALLBACK_RELEASE_URL }
                ?: FALLBACK_RELEASE_URL
            val assets = obj["assets"] as? JsonArray
            if (assets != null) {
                for (el in assets) {
                    val asset = el as? JsonObject ?: continue
                    val name = asset["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val dl = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (name.endsWith(".apk", ignoreCase = true) && dl.isNotBlank()) {
                        url = dl
                        break
                    }
                }
            }
            ReleaseInfo(tagName = tag, body = body, downloadUrl = url)
        }.getOrNull()
    }

    fun isNewer(remote: String, local: String): Boolean {
        val r = remote.trim().removePrefix("v").removePrefix("V").split(".").mapNotNull { it.toIntOrNull() }
        val l = local.trim().removePrefix("v").removePrefix("V").split(".").mapNotNull { it.toIntOrNull() }
        if (r.isEmpty() || l.isEmpty()) return false
        val n = maxOf(r.size, l.size)
        for (i in 0 until n) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }
}

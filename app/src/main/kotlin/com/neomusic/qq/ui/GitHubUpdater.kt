package com.neomusic.qq.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Checks `https://api.github.com/repos/KtFAX821/KtMusic/releases/latest` once per launch
 * and offers a direct link to the release page when a newer version is available.
 */
object GitHubUpdater {
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/KtFAX821/KtMusic/releases/latest"
    private const val FALLBACK_RELEASE_URL = "https://github.com/KtFAX821/KtMusic/releases/latest"

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var checkedThisLaunch = false

    fun register(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (!checkedThisLaunch) {
                    checkedThisLaunch = true
                    checkAsync(activity)
                }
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
        val currentVersion = runCatching {
            activity.packageManager.getPackageInfo(activity.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
        executor.execute {
            runCatching {
                val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 6000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "KtMusic/$currentVersion")
                }
                if (conn.responseCode != 200) return@runCatching
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val tag = json.optString("tag_name", "").removePrefix("v").trim()
                val htmlUrl = json.optString("html_url", FALLBACK_RELEASE_URL).ifBlank { FALLBACK_RELEASE_URL }
                val body = json.optString("body", "").take(400)
                if (tag.isNotEmpty() && isNewer(tag, currentVersion)) {
                    mainHandler.post {
                        if (activity.isFinishing || activity.isDestroyed) return@post
                        AlertDialog.Builder(activity)
                            .setTitle("发现新版本 v$tag")
                            .setMessage(body.ifBlank { "KtMusic v$tag 已发布，是否前往 GitHub Releases 下载更新？" })
                            .setPositiveButton("前往更新") { _, _ ->
                                runCatching {
                                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(htmlUrl)))
                                }
                            }
                            .setNegativeButton("稍后", null)
                            .show()
                    }
                }
            }
        }
    }

    fun isNewer(remote: String, local: String): Boolean {
        val r = remote.split(".").mapNotNull { it.toIntOrNull() }
        val l = local.split(".").mapNotNull { it.toIntOrNull() }
        val n = maxOf(r.size, l.size)
        for (i in 0 until n) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }
}

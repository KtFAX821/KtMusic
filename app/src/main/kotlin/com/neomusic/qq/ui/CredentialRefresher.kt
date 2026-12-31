package com.neomusic.qq.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.neomusic.qq.data.qq.MusicSourceConfig
import com.neomusic.qq.data.qq.QQCredential
import java.lang.ref.WeakReference
import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Silent background WebView session refresher.
 * - Proactively refreshes the WebView session every [PROACTIVE_INTERVAL_MS] (12h) on app resume
 *   so short-lived playback tickets stay fresh using the browser's long-lived refresh cookies.
 * - Supports reactive refresh on auth failure with a [REACTIVE_COOLDOWN_MS] (5m) guard.
 * - Updates [AppViewModel] only when the refreshed musicKey actually changes, preserving encryptUin.
 */
object CredentialRefresher {
    const val PREFS_NAME = "ktmusic_cred_refresh"
    const val KEY_LAST_REFRESH_MS = "last_refresh_ms"
    const val PROACTIVE_INTERVAL_MS = 12L * 3600L * 1000L
    const val REACTIVE_COOLDOWN_MS = 5L * 60L * 1000L
    private const val STARTUP_DELAY_MS = 4_000L
    private const val SETTLE_DELAY_MS = 2_500L
    private const val HARD_TIMEOUT_MS = 20_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val inFlight = AtomicBoolean(false)

    @Volatile
    private var vmRef: WeakReference<AppViewModel>? = null

    @Volatile
    private var lastReactiveAttemptMs: Long = 0L

    fun attachViewModel(vm: AppViewModel) {
        vmRef = WeakReference(vm)
    }

    fun onAppResumed(activity: Activity) {
        if (SessionTokenRefresher.onAppResumed(activity)) return
        val vm = vmRef?.get() ?: return
        if (vm.credential == null) return
        val prefs = activity.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastMs = prefs.getLong(KEY_LAST_REFRESH_MS, 0L)
        val now = System.currentTimeMillis()
        if (!shouldProactiveRefresh(lastMs, now)) return
        scheduleSilentRefresh(activity, force = false)
    }

    fun requestReactiveRefresh(activity: Activity) {
        if (SessionTokenRefresher.statusState.value.hasLongLivedToken) {
            SessionTokenRefresher.requestReactiveRefresh("reactive")
            return
        }
        val vm = vmRef?.get() ?: return
        if (vm.credential == null) return
        val now = System.currentTimeMillis()
        if (!shouldReactiveRefresh(lastReactiveAttemptMs, now)) return
        lastReactiveAttemptMs = now
        scheduleSilentRefresh(activity, force = true)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun scheduleSilentRefresh(activity: Activity, force: Boolean) {
        val url = MusicSourceConfig.loginPageUrl.trim()
        if (url.isEmpty()) return
        if (!inFlight.compareAndSet(false, true)) return

        val appCtx = activity.applicationContext
        val delay = if (force) 0L else STARTUP_DELAY_MS
        mainHandler.postDelayed({
            runCatching {
                val webView = WebView(appCtx)
                val finished = AtomicBoolean(false)
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(webView, true)

                webView.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    loadsImagesAutomatically = false
                    blockNetworkImage = true
                    cacheMode = WebSettings.LOAD_DEFAULT
                }

                val finishAction = Runnable {
                    if (!finished.compareAndSet(false, true)) return@Runnable
                    try {
                        cm.flush()
                        val hosts = MusicSourceConfig.cookieHosts.ifEmpty { listOf(url) }
                        val rawList = hosts.mapNotNull { h -> cm.getCookie(h)?.takeIf { it.isNotBlank() } }
                        val merged = mergeCookies(rawList)
                        val refreshed = QQCredential.fromCookie(merged)
                        val vm = vmRef?.get()
                        val cur = vm?.credential
                        if (refreshed != null && cur != null && refreshed.uin == cur.uin) {
                            val finalCred = preserveEncryptUin(refreshed, cur)
                            if (hasKeyChanged(cur.musicKey, finalCred.musicKey)) {
                                vm.completeLogin(finalCred)
                            }
                            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                                .edit()
                                .putLong(KEY_LAST_REFRESH_MS, System.currentTimeMillis())
                                .apply()
                        }
                    } catch (_: Throwable) {
                    } finally {
                        runCatching {
                            webView.stopLoading()
                            webView.destroy()
                        }
                        inFlight.set(false)
                    }
                }

                webView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, pageUrl: String?) {
                        mainHandler.postDelayed(finishAction, SETTLE_DELAY_MS)
                    }
                }

                mainHandler.postDelayed(finishAction, HARD_TIMEOUT_MS)
                webView.loadUrl(url)
            }.onFailure {
                inFlight.set(false)
            }
        }, delay)
    }

    // --- Pure-JVM testable policy helpers ---

    fun shouldProactiveRefresh(
        lastRefreshMs: Long,
        nowMs: Long,
        intervalMs: Long = PROACTIVE_INTERVAL_MS,
    ): Boolean {
        if (lastRefreshMs <= 0L) return true
        return (nowMs - lastRefreshMs) >= intervalMs
    }

    fun shouldReactiveRefresh(
        lastAttemptMs: Long,
        nowMs: Long,
        cooldownMs: Long = REACTIVE_COOLDOWN_MS,
    ): Boolean {
        if (lastAttemptMs <= 0L) return true
        return (nowMs - lastAttemptMs) >= cooldownMs
    }

    fun hasKeyChanged(oldKey: String?, newKey: String?): Boolean {
        val o = oldKey?.trim().orEmpty()
        val n = newKey?.trim().orEmpty()
        return n.isNotEmpty() && n != o
    }

    fun preserveEncryptUin(refreshed: QQCredential, current: QQCredential): QQCredential {
        return if (refreshed.encryptUin.isBlank() && current.encryptUin.isNotBlank()) {
            refreshed.copy(encryptUin = current.encryptUin)
        } else {
            refreshed
        }
    }

    /**
     * Merges multiple semicolon-delimited cookie strings, deduplicating keys while keeping
     * the latest non-empty value for each key.
     */
    fun mergeCookies(rawCookies: List<String>): String {
        val map = LinkedHashMap<String, String>()
        for (raw in rawCookies) {
            for (part in raw.split(';')) {
                val idx = part.indexOf('=')
                if (idx <= 0) continue
                val k = part.substring(0, idx).trim()
                val v = part.substring(idx + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    map[k] = v
                }
            }
        }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }
}

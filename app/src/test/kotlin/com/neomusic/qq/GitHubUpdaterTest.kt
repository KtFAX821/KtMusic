package com.neomusic.qq

import com.neomusic.qq.ui.GitHubUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubUpdaterTest {

    @Test
    fun `isNewer compares semantic versions with or without v prefix`() {
        assertTrue(GitHubUpdater.isNewer("v4.3.6", "4.3.5"))
        assertTrue(GitHubUpdater.isNewer("V4.3.10", "4.3.9"))
        assertTrue(GitHubUpdater.isNewer("5.0.0", "4.9.9"))
        assertFalse(GitHubUpdater.isNewer("v4.3.6", "4.3.6"))
        assertFalse(GitHubUpdater.isNewer("v4.3.5", "4.3.6"))
        assertFalse(GitHubUpdater.isNewer("", "4.3.6"))
    }

    @Test
    fun `shouldBypassDirectProxy allows GitHub hosts and blocks unrelated hosts`() {
        assertTrue(GitHubUpdater.shouldBypassDirectProxy("api.github.com"))
        assertTrue(GitHubUpdater.shouldBypassDirectProxy("github.com"))
        assertTrue(GitHubUpdater.shouldBypassDirectProxy("objects.githubusercontent.com"))
        assertTrue(GitHubUpdater.shouldBypassDirectProxy("API.GITHUB.COM"))

        assertFalse(GitHubUpdater.shouldBypassDirectProxy("evilgithub.com"))
        assertFalse(GitHubUpdater.shouldBypassDirectProxy("cdn.example.com"))
        assertFalse(GitHubUpdater.shouldBypassDirectProxy(""))
        assertFalse(GitHubUpdater.shouldBypassDirectProxy(null))
    }

    @Test
    fun `parseLatestRelease picks apk asset download url and falls back to html_url`() {
        val withApk = """
            {
              "tag_name": "v4.3.7",
              "body": "Fix update checker",
              "html_url": "https://github.com/KtFAX821/KtMusic/releases/tag/v4.3.7",
              "assets": [
                {"name": "checksums.txt", "browser_download_url": "https://github.com/a/checksums.txt"},
                {"name": "KtMusic-4.3.7-fix.apk", "browser_download_url": "https://github.com/a/KtMusic-4.3.7-fix.apk"}
              ]
            }
        """.trimIndent()
        val parsed = GitHubUpdater.parseLatestRelease(withApk)
        assertNotNull(parsed)
        assertEquals("v4.3.7", parsed!!.tagName)
        assertEquals("https://github.com/a/KtMusic-4.3.7-fix.apk", parsed.downloadUrl)

        val noApk = """
            {
              "tag_name": "v4.3.7",
              "body": "",
              "html_url": "https://github.com/KtFAX821/KtMusic/releases/tag/v4.3.7",
              "assets": []
            }
        """.trimIndent()
        val parsedFallback = GitHubUpdater.parseLatestRelease(noApk)
        assertNotNull(parsedFallback)
        assertEquals("https://github.com/KtFAX821/KtMusic/releases/tag/v4.3.7", parsedFallback!!.downloadUrl)

        assertNull(GitHubUpdater.parseLatestRelease("not-json"))
    }

    @Test
    fun `UpdateCheckController retries auto check after failure and suppresses after success`() {
        val ctrl = GitHubUpdater.UpdateCheckController()
        // First auto check starts and fails -> must NOT lock out retry
        assertTrue(ctrl.tryBegin(manual = false))
        assertFalse(ctrl.tryBegin(manual = false)) // concurrent call blocked
        ctrl.finish(success = false)
        assertFalse(ctrl.hasSucceeded())

        // Retry on next resume is allowed and succeeds
        assertTrue(ctrl.tryBegin(manual = false))
        ctrl.finish(success = true)
        assertTrue(ctrl.hasSucceeded())

        // Subsequent auto check is suppressed, but manual check still runs
        assertFalse(ctrl.tryBegin(manual = false))
        assertTrue(ctrl.tryBegin(manual = true))
        ctrl.finish(success = true)
    }
}

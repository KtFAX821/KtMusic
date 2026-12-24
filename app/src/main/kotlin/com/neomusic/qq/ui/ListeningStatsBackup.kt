package com.neomusic.qq.ui

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

enum class StatsImportMode {
    /** 按日/时/曲/歌手取较大值合并，重复导入同一份备份不会导致数据翻倍。 */
    SMART_MERGE,

    /** 清空当前听歌数据，完全以导入的备份文件为准。 */
    REPLACE,
}

data class StatsBackupPreview(
    val dayCount: Int,
    val totalMs: Long,
    val totalPlays: Int,
    val songCount: Int,
    val firstDay: String?,
    val lastDay: String?,
    val rawJson: String,
)

data class LocalSyncStatus(
    val boundTreeUri: String? = null,
    val folderDisplayName: String? = null,
    val lastSyncAtMs: Long = 0L,
    val lastError: String? = null,
) {
    val isBound: Boolean get() = !boundTreeUri.isNullOrBlank()
}

data class SyncActionResult(
    val success: Boolean,
    val message: String,
)

/**
 * 听歌数据本地持久化与跨包名/跨签名同步管理器：
 * - 基于 Android Storage Access Framework (SAF)，无需高危存储权限，兼容 Android 8–16。
 * - 绑定用户自选的本地目录后，每次统计落盘都会自动镜像写入 `ktmusic_listening_stats.json`。
 * - 卸载应用、更换包名或更换签名后，目录内的备份文件依然完好，重新绑定或手动导入即可恢复。
 */
object ListeningStatsBackup {
    const val SYNC_FILE_NAME = "ktmusic_listening_stats.json"
    private const val PREFS_NAME = "ktmusic_listening_stats_backup"
    private const val KEY_TREE_URI = "bound_tree_uri"
    private const val KEY_LAST_SYNC_AT = "last_sync_at_ms"
    private const val MIME_JSON = "application/json"

    val statusState: MutableState<LocalSyncStatus> = mutableStateOf(LocalSyncStatus())

    private val syncLock = Any()
    private val mainHandler: Handler? by lazy {
        runCatching { Looper.getMainLooper()?.let { Handler(it) } }.getOrNull()
    }

    fun init(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val uriStr = prefs.getString(KEY_TREE_URI, null)?.takeIf { it.isNotBlank() }
        val lastSync = prefs.getLong(KEY_LAST_SYNC_AT, 0L)
        if (uriStr != null) {
            val uri = Uri.parse(uriStr)
            val hasPerm = hasPersistedPermission(context.contentResolver, uri)
            if (hasPerm) {
                updateStatus(
                    LocalSyncStatus(
                        boundTreeUri = uriStr,
                        folderDisplayName = formatFolderDisplayName(uri),
                        lastSyncAtMs = lastSync,
                        lastError = null,
                    ),
                )
            } else {
                updateStatus(
                    LocalSyncStatus(
                        boundTreeUri = uriStr,
                        folderDisplayName = formatFolderDisplayName(uri),
                        lastSyncAtMs = lastSync,
                        lastError = "目录授权已失效，请重新绑定",
                    ),
                )
            }
        } else {
            updateStatus(LocalSyncStatus())
        }
    }

    fun suggestedExportFileName(today: LocalDate = LocalDate.now()): String {
        val stamp = today.format(DateTimeFormatter.BASIC_ISO_DATE)
        return "ktmusic_listening_stats_${stamp}.json"
    }

    fun formatSyncTimestamp(ms: Long): String {
        if (ms <= 0L) return "尚未同步"
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        return fmt.format(Date(ms))
    }

    /**
     * 导出当前听歌数据到用户通过系统文件选择器指定的目标 URI。
     */
    fun exportToUri(context: Context, targetUri: Uri): SyncActionResult {
        return runCatching {
            val payload = ListeningStats.exportJson()
            writeTextToUri(context.contentResolver, targetUri, payload)
            SyncActionResult(true, "已导出听歌数据备份")
        }.getOrElse { e ->
            SyncActionResult(false, "导出失败：${e.message ?: "无法写入文件"}")
        }
    }

    /**
     * 读取用户选择的备份文件并解析摘要预览（不立即修改当前统计数据）。
     */
    fun readPreviewFromUri(context: Context, sourceUri: Uri): Result<StatsBackupPreview> {
        return runCatching {
            val raw = readTextFromUri(context.contentResolver, sourceUri)
                ?: error("无法读取文件内容")
            ListeningStats.parseBackupPreview(raw)
                ?: error("不是有效的 KtMusic 听歌数据备份文件")
        }
    }

    /**
     * 绑定本地同步目录：
     * - 持久化读写授权；
     * - 若该目录已存在有效备份文件，返回其预览（供 UI 弹窗让用户选择合并或覆盖恢复）；
     * - 若该目录尚无备份文件，则立即将当前数据写入该目录。
     */
    fun bindSyncFolder(
        context: Context,
        treeUri: Uri,
    ): Pair<SyncActionResult, StatsBackupPreview?> {
        val appCtx = context.applicationContext
        val resolver = appCtx.contentResolver
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            resolver.takePersistableUriPermission(treeUri, flags)
        }

        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_TREE_URI, treeUri.toString()).apply()

        val displayName = formatFolderDisplayName(treeUri)
        val existingDoc = findChildDocumentUri(resolver, treeUri, SYNC_FILE_NAME)
        if (existingDoc != null) {
            val raw = runCatching { readTextFromUri(resolver, existingDoc) }.getOrNull()
            val preview = raw?.let { ListeningStats.parseBackupPreview(it) }
            if (preview != null && (preview.dayCount > 0 || preview.totalMs > 0L)) {
                updateStatus(
                    LocalSyncStatus(
                        boundTreeUri = treeUri.toString(),
                        folderDisplayName = displayName,
                        lastSyncAtMs = prefs.getLong(KEY_LAST_SYNC_AT, 0L),
                        lastError = null,
                    ),
                )
                return Pair(
                    SyncActionResult(true, "已绑定目录并检测到已有备份"),
                    preview,
                )
            }
        }

        val payload = ListeningStats.exportJson()
        val writeRes = writePayloadToTree(appCtx, treeUri, payload)
        return Pair(writeRes, null)
    }

    fun unbindSyncFolder(context: Context) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val oldUriStr = prefs.getString(KEY_TREE_URI, null)
        if (!oldUriStr.isNullOrBlank()) {
            runCatching {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                appCtx.contentResolver.releasePersistableUriPermission(Uri.parse(oldUriStr), flags)
            }
        }
        prefs.edit().remove(KEY_TREE_URI).remove(KEY_LAST_SYNC_AT).apply()
        updateStatus(LocalSyncStatus())
    }

    /**
     * 手动将当前听歌数据立即写入已绑定的本地同步目录。
     */
    fun syncNowToBoundFolder(context: Context): SyncActionResult {
        val appCtx = context.applicationContext
        val uriStr = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TREE_URI, null)
        if (uriStr.isNullOrBlank()) {
            return SyncActionResult(false, "尚未绑定本地同步目录")
        }
        val payload = ListeningStats.exportJson()
        return writePayloadToTree(appCtx, Uri.parse(uriStr), payload)
    }

    /**
     * 读取已绑定本地目录中的备份文件并生成预览。
     */
    fun readPreviewFromBoundFolder(context: Context): Result<StatsBackupPreview> {
        return runCatching {
            val appCtx = context.applicationContext
            val uriStr = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_TREE_URI, null)
                ?: error("尚未绑定本地同步目录")
            val treeUri = Uri.parse(uriStr)
            val docUri = findChildDocumentUri(appCtx.contentResolver, treeUri, SYNC_FILE_NAME)
                ?: error("同步目录中未找到 $SYNC_FILE_NAME")
            val raw = readTextFromUri(appCtx.contentResolver, docUri)
                ?: error("无法读取目录中的备份文件")
            ListeningStats.parseBackupPreview(raw)
                ?: error("同步目录中的备份文件格式无效")
        }
    }

    /**
     * 供 ListeningStats 在后台落盘时自动镜像调用；未绑定目录时直接跳过。
     */
    internal fun mirrorPayloadIfBound(context: Context, payload: String) {
        val appCtx = context.applicationContext
        val uriStr = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TREE_URI, null)
        if (uriStr.isNullOrBlank()) return
        writePayloadToTree(appCtx, Uri.parse(uriStr), payload)
    }

    private fun writePayloadToTree(
        appCtx: Context,
        treeUri: Uri,
        payload: String,
    ): SyncActionResult {
        synchronized(syncLock) {
            val displayName = formatFolderDisplayName(treeUri)
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return runCatching {
                val resolver = appCtx.contentResolver
                val docUri = findOrCreateChildDocumentUri(resolver, treeUri, SYNC_FILE_NAME)
                    ?: error("无法在所选目录创建备份文件")
                writeTextToUri(resolver, docUri, payload)
                val now = System.currentTimeMillis()
                prefs.edit().putLong(KEY_LAST_SYNC_AT, now).apply()
                updateStatus(
                    LocalSyncStatus(
                        boundTreeUri = treeUri.toString(),
                        folderDisplayName = displayName,
                        lastSyncAtMs = now,
                        lastError = null,
                    ),
                )
                SyncActionResult(true, "已同步到本地目录：$displayName")
            }.getOrElse { e ->
                val msg = e.message ?: "写入本地目录失败"
                updateStatus(
                    LocalSyncStatus(
                        boundTreeUri = treeUri.toString(),
                        folderDisplayName = displayName,
                        lastSyncAtMs = prefs.getLong(KEY_LAST_SYNC_AT, 0L),
                        lastError = msg,
                    ),
                )
                SyncActionResult(false, "同步失败：$msg")
            }
        }
    }

    private fun findOrCreateChildDocumentUri(
        resolver: ContentResolver,
        treeUri: Uri,
        fileName: String,
    ): Uri? {
        findChildDocumentUri(resolver, treeUri, fileName)?.let { return it }
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        return DocumentsContract.createDocument(resolver, parentUri, MIME_JSON, fileName)
    }

    private fun findChildDocumentUri(
        resolver: ContentResolver,
        treeUri: Uri,
        fileName: String,
    ): Uri? {
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return null
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        return runCatching {
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                if (idCol < 0 || nameCol < 0) return@use null
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameCol)
                    if (name == fileName) {
                        val docId = cursor.getString(idCol)
                        return@use DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun writeTextToUri(resolver: ContentResolver, uri: Uri, text: String) {
        val out = try {
            resolver.openOutputStream(uri, "wt")
        } catch (_: Throwable) {
            resolver.openOutputStream(uri, "w")
        } ?: error("无法打开输出流")
        out.use { stream ->
            stream.write(text.toByteArray(Charsets.UTF_8))
            stream.flush()
        }
    }

    private fun readTextFromUri(resolver: ContentResolver, uri: Uri): String? {
        return resolver.openInputStream(uri)?.use { stream ->
            stream.readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun hasPersistedPermission(resolver: ContentResolver, treeUri: Uri): Boolean {
        return runCatching {
            resolver.persistedUriPermissions.any {
                it.uri == treeUri && it.isReadPermission && it.isWritePermission
            }
        }.getOrDefault(false)
    }

    internal fun formatFolderDisplayName(treeUri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return treeUri.lastPathSegment ?: "本地目录"
        val parts = docId.split(":", limit = 2)
        return if (parts.size == 2) {
            val root = if (parts[0].equals("primary", ignoreCase = true)) "内部存储" else parts[0]
            val rel = parts[1].trim('/')
            if (rel.isEmpty()) root else "$root/$rel"
        } else {
            docId
        }
    }

    private fun updateStatus(status: LocalSyncStatus) {
        val h = mainHandler
        if (h == null || Looper.myLooper() == h.looper) {
            statusState.value = status
        } else {
            h.post { statusState.value = status }
        }
    }
}

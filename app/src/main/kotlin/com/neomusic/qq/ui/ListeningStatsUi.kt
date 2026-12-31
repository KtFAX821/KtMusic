package com.neomusic.qq.ui

import android.graphics.RuntimeShader
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.heightIn
import java.time.LocalDate
import java.time.YearMonth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlin.math.abs
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

@Composable
fun StatsLibraryRow(onOpenStats: () -> Unit) {
    LibraryRow(
        icon = Icons.Rounded.BarChart,
        title = ListeningStats.PAGE_TITLE,
        onClick = onOpenStats,
    )
}

@Composable
fun ListeningStatsScreen(
    viewModel: AppViewModel,
    onBack: () -> Unit,
) {
    val today = remember { LocalDate.now() }
    val currentMonth = remember(today) { YearMonth.from(today) }
    val currentYear = today.year
    var selectedRange by remember { mutableStateOf(StatsRange.TODAY) }
    var selectedDate by remember { mutableStateOf(today) }
    var selectedMonth by remember { mutableStateOf(currentMonth) }
    var selectedYear by remember { mutableStateOf(currentYear) }
    val revision = ListeningStats.revisionState.value
    val selectableDates = remember(revision) { ListeningStats.selectableDates(today) }
    val selectableMonths = remember(revision) { ListeningStats.selectableMonths(today) }
    val selectableYears = remember(revision) { ListeningStats.selectableYears(today) }
    val snapshot = remember(selectedRange, selectedDate, selectedMonth, selectedYear, revision) {
        ListeningStats.buildSnapshot(
            range = selectedRange,
            today = today,
            date = selectedDate,
            month = selectedMonth,
            year = selectedYear,
        )
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val syncStatus = ListeningStatsBackup.statusState.value
    val cloudStatus = CloudPlayReporter.statusState.value
    val cloudRecentStatus = CloudRecentSync.statusState.value
    val sessionRefreshStatus = SessionTokenRefresher.statusState.value
    var cloudVerifying by remember { mutableStateOf(false) }
    var cloudRecentEntries by remember { mutableStateOf<List<CloudRecentEntry>?>(null) }
    var cloudVerifyError by remember { mutableStateOf<String?>(null) }
    var showBackupDialog by remember { mutableStateOf(false) }
    var pendingImportPreview by remember { mutableStateOf<StatsBackupPreview?>(null) }
    var pendingImportTitle by remember { mutableStateOf("恢复听歌数据") }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                ListeningStatsBackup.exportToUri(context, uri)
            }
            Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                ListeningStatsBackup.readPreviewFromUri(context, uri)
            }
            res.onSuccess { preview ->
                pendingImportTitle = "从备份文件恢复"
                pendingImportPreview = preview
            }.onFailure { err ->
                Toast.makeText(
                    context,
                    err.message ?: "读取备份文件失败",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    val bindFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val (res, existingPreview) = withContext(Dispatchers.IO) {
                ListeningStatsBackup.bindSyncFolder(context, treeUri)
            }
            Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
            if (existingPreview != null) {
                showBackupDialog = false
                pendingImportTitle = "检测到目录已有备份"
                pendingImportPreview = existingPreview
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(bottom = ContentBottomInset),
    ) {
        // 顶部栏
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Text(
                    text = ListeningStats.PAGE_TITLE,
                    modifier = Modifier.weight(1f),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Surface(
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .clip(RoundedCornerShape(50))
                        .clickable { showBackupDialog = true },
                    shape = RoundedCornerShape(50),
                    color = if (syncStatus.isBound && syncStatus.lastError == null) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (syncStatus.isBound) Icons.Rounded.Sync else Icons.Rounded.Save,
                            contentDescription = "本地备份与同步",
                            tint = if (syncStatus.isBound && syncStatus.lastError == null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = if (syncStatus.isBound) "已同步" else "本地备份",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (syncStatus.isBound && syncStatus.lastError == null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                    }
                }
            }
        }

        // 时间维度分段切换：今日(可选日期) / 本月(可选月份) / 今年(可选年份) / 全部
        item {
            val dayTabLabel = when {
                selectedDate == today -> StatsRange.TODAY.label
                selectedDate == today.minusDays(1) -> "昨日"
                else -> "${selectedDate.monthValue}/${selectedDate.dayOfMonth}"
            }
            val monthTabLabel = when {
                selectedMonth == currentMonth -> StatsRange.MONTH.label
                selectedMonth.year == currentYear -> "${selectedMonth.monthValue}月"
                else -> "${selectedMonth.year % 100}/${selectedMonth.monthValue}"
            }
            val yearTabLabel = if (selectedYear == currentYear) StatsRange.YEAR.label else "${selectedYear}年"

            var lastPeriodRange by remember { mutableStateOf(StatsRange.YEAR) }
            if (selectedRange != StatsRange.ALL) {
                lastPeriodRange = selectedRange
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ScreenPadding, vertical = 6.dp),
            ) {
                RangeSelectorRow(
                    selected = selectedRange,
                    dayLabel = dayTabLabel,
                    monthLabel = monthTabLabel,
                    yearLabel = yearTabLabel,
                    onSelect = { selectedRange = it },
                )
                AnimatedVisibility(
                    visible = selectedRange != StatsRange.ALL,
                    modifier = Modifier.fillMaxWidth(),
                    enter = fadeIn(animationSpec = tween(200)) + expandVertically(
                        animationSpec = tween(220),
                        expandFrom = Alignment.Top,
                    ),
                    exit = fadeOut(animationSpec = tween(160)) + shrinkVertically(
                        animationSpec = tween(180),
                        shrinkTowards = Alignment.Top,
                    ),
                ) {
                    when (lastPeriodRange) {
                        StatsRange.TODAY -> {
                            val minDate = minOf(selectableDates.lastOrNull() ?: today, today.minusYears(5))
                            PeriodSelectorBar(
                                displayText = when {
                                    selectedDate == today -> "${selectedDate.year}年${selectedDate.monthValue}月${selectedDate.dayOfMonth}日 · 今日"
                                    selectedDate == today.minusDays(1) -> "${selectedDate.year}年${selectedDate.monthValue}月${selectedDate.dayOfMonth}日 · 昨日"
                                    else -> "${selectedDate.year}年${selectedDate.monthValue}月${selectedDate.dayOfMonth}日"
                                },
                                canPrev = selectedDate.isAfter(minDate),
                                canNext = selectedDate.isBefore(today),
                                onPrev = { selectedDate = selectedDate.minusDays(1) },
                                onNext = { selectedDate = selectedDate.plusDays(1) },
                                options = selectableDates.map { d ->
                                    val lbl = when {
                                        d == today -> "${d.year}年${d.monthValue}月${d.dayOfMonth}日（今日）"
                                        d == today.minusDays(1) -> "${d.year}年${d.monthValue}月${d.dayOfMonth}日（昨日）"
                                        else -> "${d.year}年${d.monthValue}月${d.dayOfMonth}日"
                                    }
                                    Triple(d == selectedDate, lbl, { selectedDate = d })
                                },
                                modifier = Modifier.padding(top = 10.dp),
                            )
                        }
                        StatsRange.MONTH -> {
                            val minYm = selectableMonths.lastOrNull() ?: currentMonth.minusMonths(23)
                            PeriodSelectorBar(
                                displayText = if (selectedMonth == currentMonth) {
                                    "${selectedMonth.year} 年 ${selectedMonth.monthValue} 月 · 本月"
                                } else {
                                    "${selectedMonth.year} 年 ${selectedMonth.monthValue} 月"
                                },
                                canPrev = selectedMonth.isAfter(minYm),
                                canNext = selectedMonth.isBefore(currentMonth),
                                onPrev = { selectedMonth = selectedMonth.minusMonths(1) },
                                onNext = { selectedMonth = selectedMonth.plusMonths(1) },
                                options = selectableMonths.map { ym ->
                                    val lbl = if (ym == currentMonth) {
                                        "${ym.year} 年 ${ym.monthValue} 月（本月）"
                                    } else {
                                        "${ym.year} 年 ${ym.monthValue} 月"
                                    }
                                    Triple(ym == selectedMonth, lbl, { selectedMonth = ym })
                                },
                                modifier = Modifier.padding(top = 10.dp),
                            )
                        }
                        StatsRange.YEAR -> {
                            val minYear = selectableYears.lastOrNull() ?: (currentYear - 5)
                            val maxYear = selectableYears.firstOrNull() ?: currentYear
                            PeriodSelectorBar(
                                displayText = if (selectedYear == currentYear) {
                                    "${selectedYear} 年 · 今年"
                                } else {
                                    "${selectedYear} 年"
                                },
                                canPrev = selectedYear > minYear,
                                canNext = selectedYear < maxYear,
                                onPrev = { selectedYear -= 1 },
                                onNext = { selectedYear += 1 },
                                options = selectableYears.map { yr ->
                                    val lbl = if (yr == currentYear) "${yr} 年（今年）" else "${yr} 年"
                                    Triple(yr == selectedYear, lbl, { selectedYear = yr })
                                },
                                modifier = Modifier.padding(top = 10.dp),
                            )
                        }
                        StatsRange.ALL -> Unit
                    }
                }
            }
        }

        // 核心听歌时长 + 相当于什么 + KPI 概览卡
        item {
            HeroStatsCard(
                snapshot = snapshot,
                modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 10.dp),
            )
        }


        if (snapshot.totalMs <= 0L) {
            item {
                StatsEmptyCard(
                    rangeLabel = snapshot.periodLabel,
                    modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 12.dp),
                )
            }
        } else {
            // 听歌趋势柱状图
            if (snapshot.chartBars.isNotEmpty()) {
                item {
                    TrendChartCard(
                        title = snapshot.chartTitle,
                        peakSummary = snapshot.peakSummary,
                        bars = snapshot.chartBars,
                        modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 8.dp),
                    )
                }
            }

            // 最常听的歌曲 TOP 10
            if (snapshot.topSongs.isNotEmpty()) {
                item {
                    StatsSectionTitle(
                        title = "最常听的歌曲",
                        subtitle = "TOP ${snapshot.topSongs.size}",
                        modifier = Modifier.padding(
                            start = ScreenPadding,
                            end = ScreenPadding,
                            top = 18.dp,
                            bottom = 8.dp,
                        ),
                    )
                }
                val playableSongs = snapshot.topSongs.map { it.song }
                itemsIndexed(snapshot.topSongs, key = { idx, item -> "song_${item.song.mid}_$idx" }) { idx, item ->
                    TopSongRow(
                        rank = idx + 1,
                        item = item,
                        onClick = { viewModel.play(playableSongs, idx) },
                    )
                }
            }

            // TOP 歌手 TOP 10
            if (snapshot.topArtists.isNotEmpty()) {
                item {
                    StatsSectionTitle(
                        title = "TOP 歌手",
                        subtitle = "TOP ${snapshot.topArtists.size}",
                        modifier = Modifier.padding(
                            start = ScreenPadding,
                            end = ScreenPadding,
                            top = 20.dp,
                            bottom = 8.dp,
                        ),
                    )
                }
                itemsIndexed(snapshot.topArtists, key = { idx, item -> "artist_${item.name}_$idx" }) { idx, item ->
                    TopArtistRow(
                        rank = idx + 1,
                        item = item,
                        onClick = {
                            if (!item.mid.isNullOrBlank()) {
                                viewModel.openArtist(item.mid, item.name)
                            }
                        },
                    )
                }
            }
        }

        // 本地存储与跨版本同步卡片（换包名/重装后空状态也直接可见）
        item {
            LocalBackupSummaryCard(
                status = syncStatus,
                onBindFolder = { bindFolderLauncher.launch(null) },
                onSyncNow = {
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            ListeningStatsBackup.syncNowToBoundFolder(context)
                        }
                        Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                    }
                },
                onRestoreFromFolder = {
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            ListeningStatsBackup.readPreviewFromBoundFolder(context)
                        }
                        res.onSuccess { preview ->
                            pendingImportTitle = "从同步目录恢复"
                            pendingImportPreview = preview
                        }.onFailure { err ->
                            Toast.makeText(
                                context,
                                err.message ?: "读取目录备份失败",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                },
                onExportFile = {
                    exportLauncher.launch(ListeningStatsBackup.suggestedExportFileName(today))
                },
                onImportFile = {
                    importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                },
                onManage = { showBackupDialog = true },
                modifier = Modifier.padding(
                    start = ScreenPadding,
                    end = ScreenPadding,
                    top = 20.dp,
                    bottom = 8.dp,
                ),
            )
        }

        // QQ音乐云端播放记录同步卡（冲官方年度听歌报告）
        item {
            CloudPlaySyncCard(
                status = cloudStatus,
                recentPullStatus = cloudRecentStatus,
                sessionStatus = sessionRefreshStatus,
                hasCredential = viewModel.credential != null,
                verifying = cloudVerifying,
                onToggle = { enabled -> CloudPlayReporter.setEnabled(enabled) },
                onToggleRecentPull = { enabled -> CloudRecentSync.setEnabled(enabled) },
                onPullCloudRecentNow = {
                    val cred = viewModel.credential
                    if (cred == null) {
                        Toast.makeText(context, "请先登录 QQ 音乐账号", Toast.LENGTH_SHORT).show()
                    } else {
                        CloudRecentSync.syncNowAsync(cred, forceManual = true) { res ->
                            res.onSuccess { count ->
                                val msg = if (count > 0) {
                                    "已同步 $count 首云端新播放到「最近播放」（不计入听歌数据）"
                                } else {
                                    "云端最近播放已是最新，暂无新增曲目"
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }.onFailure { err ->
                                Toast.makeText(context, "同步失败：${err.message ?: "网络异常"}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                },
                onVerifyCloud = {
                    if (cloudVerifying) return@CloudPlaySyncCard
                    val cred = viewModel.credential
                    if (cred == null) {
                        Toast.makeText(context, "请先登录 QQ 音乐账号", Toast.LENGTH_SHORT).show()
                        return@CloudPlaySyncCard
                    }
                    cloudVerifying = true
                    cloudVerifyError = null
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            CloudPlayReporter.fetchCloudRecentPlays(cred, limit = 8)
                        }
                        cloudVerifying = false
                        res.onSuccess { list ->
                            cloudRecentEntries = list
                        }.onFailure { err ->
                            cloudVerifyError = err.message ?: "读取失败"
                        }
                    }
                },
                modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 6.dp),
            )
        }
    }

    if (cloudRecentEntries != null || cloudVerifyError != null) {
        CloudRecentVerifyDialog(
            entries = cloudRecentEntries,
            errorText = cloudVerifyError,
            onDismiss = {
                cloudRecentEntries = null
                cloudVerifyError = null
            },
        )
    }

    if (showBackupDialog) {
        LocalBackupManageDialog(
            status = syncStatus,
            onDismiss = { showBackupDialog = false },
            onBindFolder = {
                showBackupDialog = false
                bindFolderLauncher.launch(null)
            },
            onUnbindFolder = {
                ListeningStatsBackup.unbindSyncFolder(context)
                Toast.makeText(context, "已解除本地同步目录绑定", Toast.LENGTH_SHORT).show()
            },
            onSyncNow = {
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        ListeningStatsBackup.syncNowToBoundFolder(context)
                    }
                    Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                }
            },
            onRestoreFromFolder = {
                showBackupDialog = false
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        ListeningStatsBackup.readPreviewFromBoundFolder(context)
                    }
                    res.onSuccess { preview ->
                        pendingImportTitle = "从同步目录恢复"
                        pendingImportPreview = preview
                    }.onFailure { err ->
                        Toast.makeText(
                            context,
                            err.message ?: "读取目录备份失败",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            },
            onExportFile = {
                showBackupDialog = false
                exportLauncher.launch(ListeningStatsBackup.suggestedExportFileName(today))
            },
            onImportFile = {
                showBackupDialog = false
                importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
            },
        )
    }

    val previewToConfirm = pendingImportPreview
    if (previewToConfirm != null) {
        ImportPreviewDialog(
            title = pendingImportTitle,
            preview = previewToConfirm,
            onDismiss = { pendingImportPreview = null },
            onConfirm = { mode ->
                pendingImportPreview = null
                scope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        ListeningStats.importFromJson(previewToConfirm.rawJson, mode)
                    }
                    val msg = if (ok) {
                        if (mode == StatsImportMode.SMART_MERGE) {
                            "已智能合并听歌数据"
                        } else {
                            "已覆盖恢复听歌数据"
                        }
                    } else {
                        "恢复失败：备份文件格式无效"
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            },
        )
    }
}

private object FluidCapsuleShader {
    private const val AGSL_SOURCE = """
        uniform float2 uSize;
        uniform float uFocusX;
        uniform float uPress;
        uniform float uDensity;
        half4 main(float2 p) {
          float h = max(uSize.y, 1.0);
          float w = max(uSize.x, h);
          float r = h * 0.5;
          float2 q = p - float2(w * 0.5, r);
          float hs = max(w * 0.5 - r, 0.0);
          float2 dv = float2(max(abs(q.x) - hs, 0.0), q.y);
          float dist = length(dv) - r;
          if (dist > 0.5) return half4(0.0);
          float ny = clamp(p.y / h, 0.0, 1.0);
          float ed = max(-dist, 0.0);
          float px = max(uDensity, 1.0);
          float rim = 1.0 - smoothstep(0.0, 1.35 * px, ed);
          float topW = pow(1.0 - ny, 1.65);
          float botW = pow(ny, 2.2) * 0.45;
          float rimA = rim * (0.07 + 0.30 * topW + 0.14 * botW);
          float topSheen = exp(-ny * 4.2) * 0.085;
          float inner = 1.0 - smoothstep(0.0, 5.5 * px, ed);
          float bevelA = inner * (0.045 * topW + 0.025 * botW);
          float2 fp = float2(uFocusX * w, h * 0.46);
          float2 fd = (p - fp) / float2(max(w * 0.17, r * 1.15), r * 1.08);
          float spot = exp(-dot(fd, fd) * 1.65);
          float spotA = spot * (0.065 + 0.115 * uPress);
          float a = clamp(rimA + topSheen + bevelA + spotA, 0.0, 0.65);
          half3 c = half3(0.95, 0.97, 1.0);
          return half4(c * a, a);
        }
    """

    @Volatile
    private var cachedShader: Any? = null

    fun draw(scope: DrawScope, focusX: Float, pressAmt: Float) {
        val w = scope.size.width
        val h = scope.size.height
        if (w <= 0f || h <= 0f) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                val shader = (cachedShader as? RuntimeShader)
                    ?: RuntimeShader(AGSL_SOURCE).also { cachedShader = it }
                shader.setFloatUniform("uSize", w, h)
                shader.setFloatUniform("uFocusX", focusX.coerceIn(0.05f, 0.95f))
                shader.setFloatUniform("uPress", pressAmt.coerceIn(0f, 1f))
                shader.setFloatUniform("uDensity", scope.density.coerceAtLeast(1f))
                scope.drawRect(brush = ShaderBrush(shader))
                return
            } catch (_: Throwable) {
                // Fall back to radial spotlight on unsupported renderers
            }
        }
        val cx = w * focusX.coerceIn(0.08f, 0.92f)
        val cy = h * 0.46f
        val radius = maxOf(w * 0.24f, h * 1.15f)
        scope.drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0xFFF2F7FF).copy(alpha = 0.09f + 0.11f * pressAmt),
                    Color.Transparent,
                ),
                center = Offset(cx, cy),
                radius = radius.coerceAtLeast(1f),
            ),
        )
    }
}

@Composable
private fun RangeSelectorRow(
    selected: StatsRange,
    dayLabel: String,
    monthLabel: String,
    yearLabel: String,
    onSelect: (StatsRange) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ranges = StatsRange.entries
    val count = ranges.size
    val haptic = LocalHapticFeedback.current

    var barWidthPx by remember { mutableStateOf(0f) }
    var barHeightPx by remember { mutableStateOf(160f) }
    var isTouching by remember { mutableStateOf(false) }
    var hoveredIdx by remember { mutableStateOf(selected.ordinal) }
    var fingerFocusX by remember { mutableStateOf((selected.ordinal + 0.5f) / count) }
    var rawDragX by remember { mutableStateOf(0f) }
    var rawDragY by remember { mutableStateOf(0f) }

    val activeIdx = if (isTouching) hoveredIdx else selected.ordinal
    val hRef = barHeightPx.coerceAtLeast(60f)

    val targetSX = if (isTouching) {
        1.018f + (abs(rawDragX) / hRef) * 0.24f - (abs(rawDragY) / hRef) * 0.15f
    } else {
        1f
    }
    val targetSY = if (isTouching) {
        1.032f + (abs(rawDragY) / hRef) * 0.40f - (abs(rawDragX) / hRef) * 0.08f
    } else {
        1f
    }

    val barScaleX by animateFloatAsState(
        targetValue = targetSX,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = 420f),
        label = "statsFluidSX",
    )
    val barScaleY by animateFloatAsState(
        targetValue = targetSY,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = 420f),
        label = "statsFluidSY",
    )
    val transX by animateFloatAsState(
        targetValue = if (isTouching) rawDragX else 0f,
        animationSpec = spring(dampingRatio = 0.48f, stiffness = 400f),
        label = "statsFluidTX",
    )
    val transY by animateFloatAsState(
        targetValue = if (isTouching) rawDragY else 0f,
        animationSpec = spring(dampingRatio = 0.48f, stiffness = 400f),
        label = "statsFluidTY",
    )
    val focusX by animateFloatAsState(
        targetValue = if (isTouching) fingerFocusX else (selected.ordinal + 0.5f) / count,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 460f),
        label = "statsFluidFocus",
    )
    val pressAmt by animateFloatAsState(
        targetValue = if (isTouching) 1f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "statsFluidPress",
    )

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val activeTextColor = if (isDark) Color.White else MaterialTheme.colorScheme.onSurface
    val inactiveTextColor = if (isDark) {
        Color.White.copy(alpha = 0.54f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
    }

    GlassPanel(
        backdrop = null,
        shape = CapsuleShape,
        tint = MaterialTheme.colorScheme.surface,
        alpha = glassAlpha(light = 0.72f, dark = 0.22f),
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .graphicsLayer {
                scaleX = barScaleX
                scaleY = barScaleY
                translationX = transX
                translationY = transY
            }
            .shadow(14.dp, CapsuleShape, clip = false)
            .onSizeChanged {
                barWidthPx = it.width.toFloat()
                if (it.height > 0) barHeightPx = it.height.toFloat()
            }
            .pointerInput(ranges, selected) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val w = barWidthPx.coerceAtLeast(1f)
                    val h = barHeightPx.coerceAtLeast(60f)
                    val downX = down.position.x
                    val downY = down.position.y

                    isTouching = true
                    rawDragX = 0f
                    rawDragY = 0f
                    var idx = ((downX / w).coerceIn(0f, 0.9999f) * count).toInt().coerceIn(0, count - 1)
                    hoveredIdx = idx
                    fingerFocusX = (downX / w).coerceIn(0.08f, 0.92f)

                    var cancelled = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        if (!change.pressed) break
                        if (change.isConsumed) {
                            cancelled = true
                            break
                        }
                        val x = change.position.x
                        val y = change.position.y
                        val dx = x - downX
                        val dy = y - downY
                        rawDragX = (0.16f * h * dx) / (abs(dx) + 1.8f * h)
                        rawDragY = if (dy < 0f) {
                            (0.26f * h * dy) / (abs(dy) + 1.4f * h)
                        } else {
                            (0.14f * h * dy) / (abs(dy) + 1.65f * h)
                        }
                        fingerFocusX = (x / w).coerceIn(0.08f, 0.92f)
                        val nextIdx = ((x / w).coerceIn(0f, 0.9999f) * count).toInt().coerceIn(0, count - 1)
                        if (nextIdx != idx) {
                            idx = nextIdx
                            hoveredIdx = idx
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }

                    isTouching = false
                    rawDragX = 0f
                    rawDragY = 0f
                    if (!cancelled) {
                        val chosen = ranges[hoveredIdx.coerceIn(0, count - 1)]
                        if (chosen != selected) {
                            onSelect(chosen)
                        }
                    }
                }
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    drawContent()
                    FluidCapsuleShader.draw(this, focusX, pressAmt)
                }
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ranges.forEachIndexed { idx, range ->
                val isActive = idx == activeIdx
                val itemScale by animateFloatAsState(
                    targetValue = if (isActive) 1.12f else 1f,
                    animationSpec = spring(dampingRatio = 0.38f, stiffness = 380f),
                    label = "statsTabScale",
                )
                val labelColor by animateColorAsState(
                    targetValue = if (isActive) activeTextColor else inactiveTextColor,
                    animationSpec = tween(durationMillis = 160),
                    label = "statsTabColor",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .graphicsLayer {
                            scaleX = itemScale
                            scaleY = itemScale
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = when (range) {
                            StatsRange.TODAY -> dayLabel
                            StatsRange.MONTH -> monthLabel
                            StatsRange.YEAR -> yearLabel
                            StatsRange.ALL -> range.label
                        },
                        fontSize = 14.sp,
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                        color = labelColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}


@Composable
private fun PeriodSelectorBar(
    displayText: String,
    canPrev: Boolean,
    canNext: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    options: List<Triple<Boolean, String, () -> Unit>>,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp),
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(
                onClick = {
                    if (canPrev) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onPrev()
                    }
                },
                enabled = canPrev,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ChevronLeft,
                    contentDescription = "上一项",
                    tint = if (canPrev) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f)
                    },
                )
            }

            Box(contentAlignment = Alignment.Center) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { menuExpanded = true }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = displayText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "选择时间",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }

                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    modifier = Modifier.heightIn(max = 320.dp),
                ) {
                    for ((isSelected, label, onPick) in options) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = label,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                if (!isSelected) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onPick()
                                }
                            },
                        )
                    }
                }
            }

            IconButton(
                onClick = {
                    if (canNext) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onNext()
                    }
                },
                enabled = canNext,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = "下一项",
                    tint = if (canNext) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f)
                    },
                )
            }
        }
    }
}

@Composable
private fun HeroStatsCard(
    snapshot: StatsSnapshot,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Headphones,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "${snapshot.periodLabel}累计听歌",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = ListeningStats.formatDurationHero(snapshot.totalMs),
                fontSize = 32.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(14.dp))

            // 播放次数 / 听过歌曲 / 听过歌手
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MetricPill(
                    value = "${snapshot.totalPlays}",
                    label = "有效播放",
                    modifier = Modifier.weight(1f),
                )
                MetricPill(
                    value = "${snapshot.uniqueSongs}",
                    label = "听过歌曲",
                    modifier = Modifier.weight(1f),
                )
                MetricPill(
                    value = "${snapshot.uniqueArtists}",
                    label = "听过歌手",
                    modifier = Modifier.weight(1f),
                )
            }

            if (snapshot.totalMs > 0L && snapshot.equivalents.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "相当于",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (eq in snapshot.equivalents) {
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = eq.valueText,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = eq.label,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricPill(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = value,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TrendChartCard(
    title: String,
    peakSummary: String,
    bars: List<ChartBar>,
    modifier: Modifier = Modifier,
) {
    val maxMs = bars.maxOfOrNull { it.ms }?.coerceAtLeast(1L) ?: 1L
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = peakSummary,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(104.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                for (bar in bars) {
                    val frac = if (bar.ms <= 0L) 0.04f else (bar.ms.toFloat() / maxMs.toFloat()).coerceIn(0.08f, 1f)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.75f)
                                .fillMaxHeight(frac)
                                .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))
                                .background(
                                    when {
                                        bar.isPeak -> MaterialTheme.colorScheme.primary
                                        bar.ms > 0L -> MaterialTheme.colorScheme.primary.copy(alpha = 0.42f)
                                        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                                    },
                                ),
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                for (bar in bars) {
                    Text(
                        text = bar.label,
                        modifier = Modifier.weight(1f),
                        fontSize = 9.sp,
                        color = if (bar.isPeak) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatsSectionTitle(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = subtitle,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TopSongRow(
    rank: Int,
    item: TopSongItem,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = ScreenPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "$rank",
            modifier = Modifier.width(26.dp),
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = if (rank <= 3) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (!item.song.artwork.isNullOrBlank()) {
                AsyncImage(
                    model = item.song.artwork,
                    contentDescription = item.song.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.song.title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = item.song.artist,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = "${item.plays} 次",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = ListeningStats.formatDurationCompact(item.ms),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TopArtistRow(
    rank: Int,
    item: TopArtistItem,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !item.mid.isNullOrBlank(), onClick = onClick)
            .padding(horizontal = ScreenPadding, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "$rank",
            modifier = Modifier.width(26.dp),
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = if (rank <= 3) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Person,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            if (!item.artwork.isNullOrBlank()) {
                AsyncImage(
                    model = item.artwork,
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.name,
                    modifier = Modifier.weight(1f),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${item.plays} 次 · ${ListeningStats.formatDurationCompact(item.ms)}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(item.ratio)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(3.dp))
                        .background(
                            if (rank <= 3) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                        ),
                )
            }
        }
    }
}

@Composable
private fun StatsEmptyCard(
    rangeLabel: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Rounded.BarChart,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(36.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "${rangeLabel}还没有听歌记录",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "播放歌曲满 15 秒后，这里会自动累计时长、次数、趣味换算与 TOP 榜单。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}


@Composable
private fun LocalBackupSummaryCard(
    status: LocalSyncStatus,
    onBindFolder: () -> Unit,
    onSyncNow: () -> Unit,
    onRestoreFromFolder: () -> Unit,
    onExportFile: () -> Unit,
    onImportFile: () -> Unit,
    onManage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "本地存储与跨版本同步",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = "管理",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onManage)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }

            Spacer(Modifier.height(6.dp))

            if (status.isBound) {
                Text(
                    text = "同步目录：${status.folderDisplayName ?: "已绑定"}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (!status.lastError.isNullOrBlank()) {
                        "状态异常：${status.lastError}"
                    } else {
                        "上次同步：${ListeningStatsBackup.formatSyncTimestamp(status.lastSyncAtMs)} · 卸载或更换包名/签名不丢失"
                    },
                    fontSize = 11.sp,
                    color = if (!status.lastError.isNullOrBlank()) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = onSyncNow,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Sync,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("立即同步", fontSize = 12.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onRestoreFromFolder,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("从目录恢复", fontSize = 12.sp, maxLines = 1)
                    }
                }
            } else {
                Text(
                    text = "绑定本地目录后会自动同步 ${ListeningStatsBackup.SYNC_FILE_NAME}，卸载软件或更换不同包名/签名的版本时可直接同步恢复。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 17.sp,
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = onBindFolder,
                        modifier = Modifier.weight(1.2f),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("绑定目录", fontSize = 12.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onImportFile,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("导入", fontSize = 12.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onExportFile,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Upload,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("导出", fontSize = 12.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalBackupManageDialog(
    status: LocalSyncStatus,
    onDismiss: () -> Unit,
    onBindFolder: () -> Unit,
    onUnbindFolder: () -> Unit,
    onSyncNow: () -> Unit,
    onRestoreFromFolder: () -> Unit,
    onExportFile: () -> Unit,
    onImportFile: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "听歌数据本地备份与同步",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "通过系统目录绑定或 JSON 备份文件保存在手机本地存储中，卸载应用、更换包名或更换签名后均可无损同步恢复。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 18.sp,
                )

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = if (status.isBound) {
                                "已绑定：${status.folderDisplayName ?: "本地目录"}"
                            } else {
                                "未绑定自动同步目录"
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = when {
                                !status.isBound -> "绑定后每次听歌数据保存时会自动同步写入 ${ListeningStatsBackup.SYNC_FILE_NAME}。"
                                !status.lastError.isNullOrBlank() -> "上次同步异常：${status.lastError}"
                                else -> "上次同步：${ListeningStatsBackup.formatSyncTimestamp(status.lastSyncAtMs)}"
                            },
                            fontSize = 11.sp,
                            color = if (!status.lastError.isNullOrBlank()) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }

                Button(
                    onClick = onBindFolder,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (status.isBound) "更换本地同步目录" else "绑定本地同步目录")
                }

                if (status.isBound) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalButton(
                            onClick = onSyncNow,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("立即同步", fontSize = 12.sp)
                        }
                        FilledTonalButton(
                            onClick = onRestoreFromFolder,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("目录恢复", fontSize = 12.sp)
                        }
                    }
                    OutlinedButton(
                        onClick = onUnbindFolder,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("解除目录绑定（不删除已备份文件）", fontSize = 12.sp)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onExportFile,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("导出文件", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onImportFile,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("导入文件", fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        },
    )
}

@Composable
private fun ImportPreviewDialog(
    title: String,
    preview: StatsBackupPreview,
    onDismiss: () -> Unit,
    onConfirm: (StatsImportMode) -> Unit,
) {
    val rangeText = when {
        preview.firstDay != null && preview.lastDay != null && preview.firstDay != preview.lastDay ->
            "${preview.firstDay} 至 ${preview.lastDay}"
        preview.firstDay != null -> preview.firstDay
        else -> "无活跃日期"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = title,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "累计时长：${ListeningStats.formatDurationHero(preview.totalMs)}",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "有效播放：${preview.totalPlays} 次 · 歌曲：${preview.songCount} 首 · 活跃天数：${preview.dayCount} 天",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "记录区间：$rangeText",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = "• 智能合并（推荐）：保留本地与备份的较高记录，重复同步不会叠加翻倍。\n• 完全覆盖：清空当前设备记录，完全替换为该备份。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 17.sp,
                )
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { onConfirm(StatsImportMode.REPLACE) }) {
                    Text("完全覆盖", fontSize = 12.sp)
                }
                Button(onClick = { onConfirm(StatsImportMode.SMART_MERGE) }) {
                    Text("智能合并", fontSize = 12.sp)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}


@Composable
private fun CloudPlaySyncCard(
    status: CloudPlaySyncStatus,
    recentPullStatus: CloudRecentSyncStatus,
    sessionStatus: SessionRefreshStatus,
    hasCredential: Boolean,
    verifying: Boolean,
    onToggle: (Boolean) -> Unit,
    onToggleRecentPull: (Boolean) -> Unit,
    onPullCloudRecentNow: () -> Unit,
    onVerifyCloud: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.52f),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "同步至 QQ 音乐云端",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "单曲有效播放满 15 秒自动上报至官方「最近播放」，用于累计年度听歌报告",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 16.sp,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Switch(
                    checked = status.enabled,
                    onCheckedChange = onToggle,
                )
            }

            val detailText = when {
                !status.enabled -> "已暂停上报（仅保留本地听歌统计）"
                !hasCredential -> "未检测到 QQ 音乐登录凭据，登录后将自动上报"
                status.syncedCount > 0 -> buildString {
                    append("累计已上报 ${status.syncedCount} 次")
                    if (!status.lastSongTitle.isNullOrBlank()) {
                        append(" · 最近：《${status.lastSongTitle}》")
                    }
                    if (!status.lastSyncTimeText.isNullOrBlank()) {
                        append(" (${status.lastSyncTimeText})")
                    }
                }
                else -> "已开启 · 播放满 15 秒后将自动写入 QQ 音乐云端"
            }

            Text(
                text = detailText,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            if (!status.lastError.isNullOrBlank() && status.enabled) {
                Text(
                    text = "最近异常：${status.lastError}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "云端「最近播放」同步到本地",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "发现云端新增曲目时自动写入本地「最近播放」，不累计听歌数据",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 16.sp,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Switch(
                    checked = recentPullStatus.enabled,
                    onCheckedChange = onToggleRecentPull,
                )
            }

            val pullDetailText = when {
                !recentPullStatus.enabled -> "已暂停自动拉取云端最近播放"
                !hasCredential -> "登录后将自动同步云端「最近播放」"
                recentPullStatus.syncing -> "正在检查云端「最近播放」..."
                recentPullStatus.totalPulledCount > 0 -> buildString {
                    append("累计同步 ${recentPullStatus.totalPulledCount} 首")
                    if (!recentPullStatus.lastSongTitle.isNullOrBlank()) {
                        append(" · 最新：《${recentPullStatus.lastSongTitle}》")
                    }
                    if (!recentPullStatus.lastSyncTimeText.isNullOrBlank()) {
                        append(" (${recentPullStatus.lastSyncTimeText})")
                    }
                }
                !recentPullStatus.lastSyncTimeText.isNullOrBlank() -> "上次检查 ${recentPullStatus.lastSyncTimeText} · 已是最新"
                else -> "已开启 · 仅同步到「最近播放」，不计入本地听歌统计"
            }
            Text(
                text = pullDetailText,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            val sessionText = when {
                !hasCredential -> "长效登录续期：未登录"
                sessionStatus.sessionExpired -> "长效登录续期：票据已过期，请重新扫码登录"
                sessionStatus.hasLongLivedToken -> buildString {
                    append("长效登录续期：已启用（纯 HTTP 自动保活")
                    if (sessionStatus.refreshCount > 0) {
                        append(" · 已续期 ${sessionStatus.refreshCount} 次")
                    }
                    append("）")
                }
                else -> "长效登录续期：重新扫码 / 一键登录后自动启用"
            }
            Text(
                text = sessionText,
                fontSize = 11.sp,
                color = if (sessionStatus.sessionExpired) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = onPullCloudRecentNow,
                    enabled = !recentPullStatus.syncing,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    if (recentPullStatus.syncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("同步中...", fontSize = 12.sp, maxLines = 1, softWrap = false)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Sync,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("同步最近播放", fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                }
                OutlinedButton(
                    onClick = onVerifyCloud,
                    enabled = !verifying,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    if (verifying) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("查询中...", fontSize = 12.sp, maxLines = 1, softWrap = false)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("验证云端记录", fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudRecentVerifyDialog(
    entries: List<CloudRecentEntry>?,
    errorText: String?,
    onDismiss: () -> Unit,
) {
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "QQ 音乐官方云端「最近播放」",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!errorText.isNullOrBlank()) {
                    Text(
                        text = "查询失败：$errorText\n（若提示登录失效，请重新登录 QQ 音乐账号）",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.error,
                        lineHeight = 18.sp,
                    )
                } else if (entries.isNullOrEmpty()) {
                    Text(
                        text = "官方云端「最近播放」暂时为空，请先听完一首歌满 15 秒后再验证。",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        text = "以下记录直接从 QQ 音乐官方服务器读取，若顶部出现你刚在 KtMusic 听的歌，说明已成功入库：",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 17.sp,
                    )
                    entries.forEachIndexed { idx, item ->
                        val timeText = if (item.lastTimeSec > 0L) {
                            fmt.format(Date(item.lastTimeSec * 1000L))
                        } else {
                            ""
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "${idx + 1}. ${item.title.ifBlank { item.songMid }}",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "${item.listenCnt}次 · $timeText",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("知道了")
            }
        },
    )
}

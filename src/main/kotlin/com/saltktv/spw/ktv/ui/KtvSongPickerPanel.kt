package com.saltktv.spw.ktv.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.saltktv.spw.ktv.KtvEngine
import com.saltktv.spw.ktv.OrderFeedback
import com.saltktv.spw.ktv.audio.PreseparationState
import com.saltktv.spw.ktv.audio.TrackAiStatus
import com.saltktv.spw.ktv.library.IndexedTrack
import com.saltktv.spw.ktv.library.LibraryState
import com.saltktv.spw.ktv.library.QueuedSong
import com.saltktv.spw.ktv.library.SungRecord
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private enum class PickerTab(val title: String) {
    LIBRARY("全部曲库"),
    FAVORITES("我的收藏"),
    QUEUE("已点歌单"),
    HISTORY("已唱记录")
}

@Composable
fun KtvSongPickerPanel(
    engine: KtvEngine,
    libraryState: LibraryState,
    queue: List<QueuedSong>,
    history: List<SungRecord>,
    activeTrackPath: String?,
    orderFeedback: OrderFeedback?,
    preseparationState: PreseparationState,
    onClose: () -> Unit,
    panelWidth: Dp = 430.dp,
    modifier: Modifier = Modifier
) {
    var activeTab by remember { mutableStateOf(PickerTab.LIBRARY) }
    var searchQuery by remember { mutableStateOf("") }

    // Pulse animation on the Queue tab whenever queue size increases
    var prevQueueSize by remember { mutableStateOf(queue.size) }
    var queuePulse by remember { mutableStateOf(false) }
    LaunchedEffect(queue.size) {
        if (queue.size > prevQueueSize) {
            queuePulse = true
            delay(360L)
            queuePulse = false
        }
        prevQueueSize = queue.size
    }
    val queueTabScale by animateFloatAsState(
        targetValue = if (queuePulse) 1.09f else 1.0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium)
    )

    val queuePositionByPath = remember(queue) {
        val map = HashMap<String, Int>()
        queue.forEachIndexed { idx, q ->
            map.putIfAbsent(q.item.path, idx + 1)
        }
        map
    }

    Box(
        modifier = modifier
            .width(panelWidth)
            .fillMaxHeight()
            .background(KtvColors.PanelSurface)
            .border(1.dp, KtvColors.CardBorder)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                KtvText(
                    text = "KTV 点歌台 (${libraryState.tracks.size} 首)",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KtvPillButton(label = "刷新", onClick = { engine.libraryIndex.refresh(force = true) })
                    KtvPillButton(label = "收起", onClick = onClose)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PickerTab.entries.forEach { tab ->
                    KtvPillButton(
                        label = tab.title,
                        active = activeTab == tab,
                        accent = if (tab == PickerTab.QUEUE) KtvColors.NeonPink else KtvColors.NeonCyan,
                        onClick = { activeTab = tab },
                        modifier = Modifier
                            .weight(1f)
                            .then(if (tab == PickerTab.QUEUE) Modifier.scale(queueTabScale) else Modifier)
                    )
                }
            }

            if (activeTab == PickerTab.LIBRARY || activeTab == PickerTab.FAVORITES) {
                Spacer(modifier = Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0x991E293B))
                        .border(1.dp, KtvColors.CardBorder, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                ) {
                    if (searchQuery.isEmpty()) {
                        KtvText(
                            text = "搜索歌名 / 歌手 / 拼音首字母（如 zjl / qhc）",
                            fontSize = 13.sp,
                            color = KtvColors.TextMuted
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(color = KtvColors.TextPrimary, fontSize = 13.sp),
                        cursorBrush = SolidColor(KtvColors.NeonCyan),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            when (activeTab) {
                PickerTab.LIBRARY, PickerTab.FAVORITES -> {
                    if (!libraryState.permissionGranted) {
                        EmptyHintCard(libraryState.errorMessage ?: "未授予读取曲库权限")
                    } else if (libraryState.loading && libraryState.tracks.isEmpty()) {
                        EmptyHintCard("正在索引 Salt Player 曲库...")
                    } else if (libraryState.errorMessage != null && libraryState.tracks.isEmpty()) {
                        EmptyHintCard(libraryState.errorMessage)
                    } else {
                        val filtered = remember(libraryState.tracks, searchQuery, activeTab) {
                            engine.libraryIndex.search(
                                query = searchQuery,
                                favoritesOnly = activeTab == PickerTab.FAVORITES,
                                limit = Int.MAX_VALUE
                            )
                        }
                        if (filtered.isEmpty()) {
                            EmptyHintCard("没有找到匹配的歌曲")
                        } else {
                            LazyColumn(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(filtered, key = { it.item.id.ifBlank { it.item.path } }) { entry ->
                                    LibraryTrackRow(
                                        entry = entry,
                                        isCurrentPlaying = activeTrackPath != null && entry.item.path == activeTrackPath,
                                        queueRank = queuePositionByPath[entry.item.path],
                                        onOrder = { engine.orderSong(entry.item, "本机点歌") },
                                        onInsertNext = { engine.insertNext(entry.item, "本机插播") },
                                        onPlayNow = { engine.playSongNow(entry.item, "立即演唱") }
                                    )
                                }
                            }
                        }
                    }
                }

                PickerTab.QUEUE -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val prepHint = when {
                            !preseparationState.enabled -> "共 ${queue.size} 首 · AI 预分离已关闭"
                            preseparationState.activeJobTitle != null ->
                                "共 ${queue.size} 首 · 正在预处理：${preseparationState.activeJobTitle} (${(preseparationState.activeProgress * 100).roundToInt()}%)"
                            queue.isNotEmpty() -> "共 ${queue.size} 首 · AI 预分离已就绪 ✓"
                            else -> "共 0 首 · AI 按序预分离已开启"
                        }
                        KtvText(
                            text = prepHint,
                            fontSize = 11.sp,
                            color = if (preseparationState.enabled) KtvColors.NeonCyan else KtvColors.TextMuted,
                            modifier = Modifier.weight(1f)
                        )
                        if (queue.isNotEmpty()) {
                            KtvPillButton(label = "清空歌单", onClick = { engine.queueManager.clearQueue() })
                        }
                    }
                    if (queue.isEmpty()) {
                        EmptyHintCard("已点歌单为空，去全部曲库点首歌吧")
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(queue, key = { _, q -> q.queueId }) { idx, queued ->
                                QueuedTrackRow(
                                    index = idx,
                                    song = queued,
                                    aiStatus = preseparationState.trackStates[queued.item.path],
                                    aiProgress = preseparationState.trackProgress[queued.item.path] ?: 0f,
                                    onTop = { engine.queueManager.moveToTop(queued.queueId) },
                                    onUp = { engine.queueManager.moveUp(queued.queueId) },
                                    onRemove = { engine.queueManager.remove(queued.queueId) }
                                )
                            }
                        }
                    }
                }

                PickerTab.HISTORY -> {
                    if (history.isEmpty()) {
                        EmptyHintCard("还没有完整的演唱记录，打开麦克风唱一首吧")
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(history) { rec ->
                                HistoryRow(
                                    record = rec,
                                    onReplay = { engine.orderSong(rec.item, "历史重唱") }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Animated confirmation toast overlay at bottom of Song Picker
        AnimatedVisibility(
            visible = orderFeedback != null,
            enter = fadeIn(tween(150)) + slideInVertically(initialOffsetY = { it / 2 }),
            exit = fadeOut(tween(220)) + slideOutVertically(targetOffsetY = { it / 2 }),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 18.dp, vertical = 16.dp)
        ) {
            if (orderFeedback != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color(0xEE0E7490), Color(0xEEBE185D))
                            )
                        )
                        .border(1.dp, Color(0x88FFFFFF), RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    KtvText(
                        text = orderFeedback.message,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryTrackRow(
    entry: IndexedTrack,
    isCurrentPlaying: Boolean,
    queueRank: Int?,
    onOrder: () -> Unit,
    onInsertNext: () -> Unit,
    onPlayNow: () -> Unit
) {
    val item = entry.item
    var orderedPulseTick by remember { mutableLongStateOf(0L) }
    var recentlyOrdered by remember { mutableStateOf(false) }

    LaunchedEffect(orderedPulseTick) {
        if (orderedPulseTick > 0L) {
            recentlyOrdered = true
            delay(1600L)
            recentlyOrdered = false
        }
    }

    val orderScale by animateFloatAsState(
        targetValue = if (recentlyOrdered) 1.07f else 1.0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)
    )
    val orderBgColor by animateColorAsState(
        targetValue = if (recentlyOrdered) KtvColors.Emerald else KtvColors.NeonPink,
        animationSpec = tween(220)
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (isCurrentPlaying) Color(0xCC1E1B4B) else Color(0x99161D31))
            .border(
                1.dp,
                if (isCurrentPlaying) KtvColors.NeonCyan.copy(alpha = 0.65f) else Color(0x1FFFFFFF),
                RoundedCornerShape(10.dp)
            )
            .clickable {
                onOrder()
                orderedPulseTick++
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (item.isFavorite) {
                    KtvText(text = "♥", fontSize = 12.sp, color = KtvColors.NeonPink)
                }
                KtvText(text = item.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false))
                if (queueRank != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(KtvColors.NeonCyan.copy(alpha = 0.2f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        KtvText(text = "已点#$queueRank", fontSize = 10.sp, color = KtvColors.NeonCyan, fontWeight = FontWeight.Bold)
                    }
                } else if (isCurrentPlaying) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(KtvColors.Emerald.copy(alpha = 0.22f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        KtvText(text = "当前曲目", fontSize = 10.sp, color = KtvColors.Emerald, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            KtvText(
                text = "${item.artist} · ${formatDurationMs(item.duration)}",
                fontSize = 12.sp,
                color = KtvColors.TextMuted
            )
        }
        KtvPillButton(
            label = "插播",
            onClick = {
                onInsertNext()
                orderedPulseTick++
            }
        )
        KtvPillButton(
            label = if (recentlyOrdered) "✓ 已点" else "点歌",
            active = true,
            accent = orderBgColor,
            onClick = {
                onOrder()
                orderedPulseTick++
            },
            modifier = Modifier.scale(orderScale)
        )
        KtvPillButton(
            label = "唱",
            onClick = {
                onPlayNow()
                orderedPulseTick++
            }
        )
    }
}

@Composable
private fun QueuedTrackRow(
    index: Int,
    song: QueuedSong,
    aiStatus: TrackAiStatus?,
    aiProgress: Float,
    onTop: () -> Unit,
    onUp: () -> Unit,
    onRemove: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0x99161D31))
            .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                KtvText(
                    text = "${index + 1}. ${song.item.title}",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f, fill = false)
                )
                val (badgeText, badgeColor) = when (aiStatus) {
                    TrackAiStatus.PAIRED -> "真伴奏 ✓" to KtvColors.Emerald
                    TrackAiStatus.CACHED -> "AI已就绪 ✓" to KtvColors.NeonCyan
                    TrackAiStatus.PROCESSING -> "分离 ${(aiProgress * 100).roundToInt()}%" to KtvColors.NeonPink
                    TrackAiStatus.QUEUED -> "队列待分离" to KtvColors.TextMuted
                    TrackAiStatus.ON_DEMAND -> "按需分离" to KtvColors.TextMuted
                    null -> "" to KtvColors.TextMuted
                }
                if (badgeText.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(badgeColor.copy(alpha = 0.16f))
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    ) {
                        KtvText(text = badgeText, fontSize = 10.sp, color = badgeColor, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            KtvText(
                text = "${song.item.artist} · ${song.requestedBy}",
                fontSize = 12.sp,
                color = KtvColors.TextMuted
            )
        }
        if (index > 0) {
            KtvPillButton(label = "顶歌", active = true, accent = KtvColors.NeonCyan, onClick = onTop)
            KtvPillButton(label = "↑", onClick = onUp)
        }
        KtvPillButton(label = "删", onClick = onRemove)
    }
}

@Composable
private fun HistoryRow(
    record: SungRecord,
    onReplay: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0x99161D31))
            .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            KtvText(text = record.item.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(2.dp))
            val scoreText = record.score?.let { " · 评分 ${it.finalScore} (${it.rank})" } ?: " · 已演唱"
            KtvText(
                text = "${record.item.artist}$scoreText",
                fontSize = 12.sp,
                color = if (record.score != null) KtvColors.Gold else KtvColors.TextMuted
            )
        }
        KtvPillButton(label = "再唱", active = true, accent = KtvColors.NeonCyan, onClick = onReplay)
    }
}

@Composable
private fun EmptyHintCard(message: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0x66161D31))
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        KtvText(text = message, fontSize = 13.sp, color = KtvColors.TextSecondary, maxLines = 4)
    }
}

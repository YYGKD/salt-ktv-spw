package com.saltktv.spw.ktv.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import com.saltktv.spw.ktv.ui.design.KtvActionButton
import com.saltktv.spw.ktv.ui.design.KtvIconButton
import com.saltktv.spw.ktv.ui.design.KtvIconType
import com.saltktv.spw.ktv.ui.design.KtvPalette
import com.saltktv.spw.ktv.ui.design.KtvRadius
import com.saltktv.spw.ktv.ui.design.KtvSectionCard
import com.saltktv.spw.ktv.ui.design.KtvSegmentedControl
import com.saltktv.spw.ktv.ui.design.KtvStatusPill
import com.saltktv.spw.ktv.ui.design.KtvText
import com.saltktv.spw.ktv.ui.design.KtvVectorIcon
import com.saltktv.spw.ktv.ui.design.formatDurationMs
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private enum class PickerTab {
    LIBRARY,
    FAVORITES,
    QUEUE,
    HISTORY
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
    modifier: Modifier = Modifier,
    onSearchFocusChanged: (Boolean) -> Unit = {}
) {
    var activeTab by remember { mutableStateOf(PickerTab.LIBRARY) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedArtist by remember { mutableStateOf<String?>(null) }

    // Gentle bounce scale animation whenever queue size increases
    var prevQueueSize by remember { mutableIntStateOf(queue.size) }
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
        targetValue = if (queuePulse) 1.035f else 1.0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        )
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
            .background(KtvPalette.DrawerSurface)
            .drawBehind {
                val strokePx = 1.dp.toPx()
                drawLine(
                    color = KtvPalette.BorderHairline,
                    start = Offset(strokePx / 2f, 0f),
                    end = Offset(strokePx / 2f, size.height),
                    strokeWidth = strokePx
                )
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(horizontal = 15.dp, vertical = 14.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    KtvText(
                        text = "点歌台",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = KtvPalette.TextPrimary
                    )
                    KtvText(
                        text = "${libraryState.tracks.size} 首",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = KtvPalette.TextMuted
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    KtvIconButton(
                        onClick = { engine.libraryIndex.refresh(force = true) },
                        icon = KtvIconType.Refresh,
                        height = 28.dp,
                        tooltip = "刷新本地曲库索引"
                    )
                    KtvIconButton(
                        onClick = onClose,
                        icon = KtvIconType.ChevronRight,
                        height = 28.dp,
                        tooltip = "收起点歌台"
                    )
                }
            }

            Spacer(modifier = Modifier.height(11.dp))

            // Segmented Tabs
            val tabItems = remember(queue.size) {
                listOf(
                    "曲库",
                    "收藏",
                    if (queue.isNotEmpty()) "已点 ${queue.size}" else "已点",
                    "历史"
                )
            }
            KtvSegmentedControl(
                items = tabItems,
                selectedIndex = activeTab.ordinal,
                onSelect = { idx -> activeTab = PickerTab.entries[idx] },
                equalWidth = true,
                accent = KtvPalette.Cyan,
                accentOverrides = mapOf(2 to KtvPalette.Rose),
                modifier = Modifier
                    .fillMaxWidth()
                    .scale(queueTabScale)
            )

            // Search Bar (Library & Favorites)
            if (activeTab == PickerTab.LIBRARY || activeTab == PickerTab.FAVORITES) {
                DisposableEffect(Unit) {
                    onDispose { onSearchFocusChanged(false) }
                }
                Spacer(modifier = Modifier.height(10.dp))
                val searchShape = RoundedCornerShape(KtvRadius.Md)
                val searchBorder by animateColorAsState(
                    targetValue = if (searchQuery.isNotEmpty()) {
                        KtvPalette.Cyan.copy(alpha = 0.42f)
                    } else {
                        KtvPalette.BorderHairline
                    },
                    animationSpec = tween(150)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(searchShape)
                        .background(KtvPalette.InputSurface)
                        .border(1.dp, searchBorder, searchShape)
                        .padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    KtvVectorIcon(
                        icon = KtvIconType.Search,
                        tint = if (searchQuery.isNotEmpty()) KtvPalette.Cyan else KtvPalette.TextMuted,
                        size = 14.dp
                    )
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (searchQuery.isEmpty()) {
                            KtvText(
                                text = "搜索歌名 / 歌手 / 拼音首字母",
                                fontSize = 12.5.sp,
                                color = KtvPalette.TextSubtle
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = KtvPalette.TextPrimary,
                                fontSize = 12.5.sp
                            ),
                            cursorBrush = SolidColor(KtvPalette.Cyan),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { onSearchFocusChanged(it.isFocused) }
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        val clearInteraction = remember { MutableInteractionSource() }
                        val clearHovered by clearInteraction.collectIsHoveredAsState()
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(if (clearHovered) KtvPalette.ControlSurfaceHover else KtvPalette.ControlSurface)
                                .hoverable(clearInteraction)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(
                                    interactionSource = clearInteraction,
                                    indication = null,
                                    onClick = { searchQuery = "" }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            KtvVectorIcon(
                                icon = KtvIconType.Close,
                                tint = if (clearHovered) KtvPalette.TextPrimary else KtvPalette.TextMuted,
                                size = 10.dp
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Tab Content
            when (activeTab) {
                PickerTab.LIBRARY, PickerTab.FAVORITES -> {
                    if (!libraryState.permissionGranted) {
                        EmptyHintCard(libraryState.errorMessage ?: "未授予读取曲库权限")
                    } else if (libraryState.loading && libraryState.tracks.isEmpty()) {
                        EmptyHintCard("正在索引 Salt Player 曲库...")
                    } else if (libraryState.errorMessage != null && libraryState.tracks.isEmpty()) {
                        EmptyHintCard(libraryState.errorMessage)
                    } else {
                        val topArtists = remember(libraryState.tracks) {
                            engine.libraryIndex.topArtists(limit = 30)
                        }
                        if (activeTab == PickerTab.LIBRARY && searchQuery.isBlank() && topArtists.size > 1) {
                            LazyRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                item(key = "__all_artists__") {
                                    KtvActionButton(
                                        label = "全部歌手",
                                        active = selectedArtist == null,
                                        accent = KtvPalette.Cyan,
                                        compact = true,
                                        onClick = { selectedArtist = null }
                                    )
                                }
                                items(topArtists, key = { it.first }) { (artist, count) ->
                                    KtvActionButton(
                                        label = "$artist ($count)",
                                        active = selectedArtist == artist,
                                        accent = KtvPalette.Cyan,
                                        compact = true,
                                        onClick = {
                                            selectedArtist = if (selectedArtist == artist) null else artist
                                        }
                                    )
                                }
                            }
                        }

                        val filtered = remember(libraryState.tracks, searchQuery, activeTab, selectedArtist) {
                            val base = engine.libraryIndex.search(
                                query = searchQuery,
                                favoritesOnly = activeTab == PickerTab.FAVORITES,
                                limit = Int.MAX_VALUE
                            )
                            val artistFilter = if (activeTab == PickerTab.LIBRARY && searchQuery.isBlank()) selectedArtist else null
                            if (artistFilter != null) {
                                base.filter { it.item.artist.equals(artistFilter, ignoreCase = true) }
                            } else {
                                base
                            }
                        }
                        if (filtered.isEmpty()) {
                            EmptyHintCard(
                                if (activeTab == PickerTab.FAVORITES && searchQuery.isEmpty()) {
                                    "暂无收藏歌曲，可在 Salt Player 中红心收藏"
                                } else {
                                    "没有找到匹配的歌曲"
                                }
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                itemsIndexed(
                                    filtered,
                                    key = { idx, entry -> "${entry.item.id}|${entry.item.path}|$idx" }
                                ) { _, entry ->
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val prepHint = when {
                            !preseparationState.enabled -> "共 ${queue.size} 首 · AI 预分离已关闭"
                            preseparationState.activeJobTitle != null ->
                                "共 ${queue.size} 首 · 预处理 ${preseparationState.activeJobTitle} ${(preseparationState.activeProgress * 100).roundToInt()}%"
                            queue.isNotEmpty() -> "共 ${queue.size} 首 · AI 预分离已就绪 ✓"
                            else -> "共 0 首 · AI 按序预分离已开启"
                        }
                        KtvText(
                            text = prepHint,
                            fontSize = 11.sp,
                            color = if (preseparationState.enabled) KtvPalette.CyanSoft else KtvPalette.TextMuted,
                            modifier = Modifier.weight(1f)
                        )
                        if (queue.isNotEmpty()) {
                            Spacer(modifier = Modifier.width(8.dp))
                            KtvActionButton(
                                label = "清空",
                                icon = KtvIconType.Trash,
                                compact = true,
                                accent = KtvPalette.Danger,
                                onClick = { engine.queueManager.clearQueue() }
                            )
                        }
                    }
                    if (queue.isEmpty()) {
                        EmptyHintCard("已点歌单为空，去曲库点一首歌吧")
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(queue, key = { _, q -> q.queueId }) { idx, queued ->
                                QueuedTrackRow(
                                    index = idx,
                                    song = queued,
                                    aiStatus = preseparationState.trackStates[queued.item.path],
                                    aiProgress = preseparationState.trackProgress[queued.item.path] ?: 0f,
                                    onPlayNow = { engine.playQueuedSongNow(queued.queueId) },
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
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(
                                history,
                                key = { idx, rec -> "${rec.finishedAtMs}-${rec.item.path}-$idx" }
                            ) { _, rec ->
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

        // Refined elevated Mint/Cyan glass confirmation toast pill
        AnimatedVisibility(
            visible = orderFeedback != null,
            enter = fadeIn(tween(150)) + slideInVertically(initialOffsetY = { it / 2 }),
            exit = fadeOut(tween(200)) + slideOutVertically(targetOffsetY = { it / 2 }),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 18.dp, vertical = 16.dp)
        ) {
            if (orderFeedback != null) {
                val toastShape = RoundedCornerShape(KtvRadius.Pill)
                Row(
                    modifier = Modifier
                        .clip(toastShape)
                        .background(KtvPalette.GlassSurfaceElevated)
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    KtvPalette.Mint.copy(alpha = 0.20f),
                                    KtvPalette.Cyan.copy(alpha = 0.18f)
                                )
                            )
                        )
                        .border(1.dp, KtvPalette.Mint.copy(alpha = 0.45f), toastShape)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    KtvVectorIcon(
                        icon = KtvIconType.Check,
                        tint = KtvPalette.Mint,
                        size = 13.dp
                    )
                    KtvText(
                        text = orderFeedback.message,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = KtvPalette.TextPrimary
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
    val rowInteraction = remember { MutableInteractionSource() }
    val hovered by rowInteraction.collectIsHoveredAsState()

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
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        )
    )
    val orderAccent by animateColorAsState(
        targetValue = if (recentlyOrdered) KtvPalette.Mint else KtvPalette.Rose,
        animationSpec = tween(200)
    )

    val rowShape = RoundedCornerShape(KtvRadius.Md)
    val rowBg by animateColorAsState(
        targetValue = when {
            isCurrentPlaying -> KtvPalette.Cyan.copy(alpha = 0.12f)
            hovered -> Color(0x16FFFFFF)
            else -> Color(0x0BFFFFFF)
        },
        animationSpec = tween(130)
    )
    val rowBorder by animateColorAsState(
        targetValue = when {
            isCurrentPlaying -> KtvPalette.Cyan.copy(alpha = 0.36f)
            hovered -> KtvPalette.BorderSubtle
            else -> KtvPalette.BorderHairline
        },
        animationSpec = tween(130)
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(rowBg)
            .border(1.dp, rowBorder, rowShape)
            .hoverable(rowInteraction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = rowInteraction,
                indication = null
            ) {
                onOrder()
                orderedPulseTick++
            }
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (item.isFavorite) {
                    KtvVectorIcon(
                        icon = KtvIconType.HeartFilled,
                        tint = KtvPalette.Rose,
                        size = 11.dp
                    )
                }
                KtvText(
                    text = item.title,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isCurrentPlaying) KtvPalette.CyanSoft else KtvPalette.TextPrimary,
                    modifier = Modifier.weight(1f, fill = false)
                )
                when {
                    isCurrentPlaying -> KtvStatusPill(text = "演唱中", accent = KtvPalette.Mint)
                    queueRank != null -> KtvStatusPill(text = "#$queueRank", accent = KtvPalette.Cyan)
                }
            }
            KtvText(
                text = "${item.artist} · ${formatDurationMs(item.duration)}",
                fontSize = 11.5.sp,
                color = KtvPalette.TextMuted
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            AnimatedVisibility(
                visible = hovered,
                enter = fadeIn(tween(120)) + expandHorizontally(expandFrom = Alignment.End, animationSpec = tween(140)),
                exit = fadeOut(tween(90)) + shrinkHorizontally(shrinkTowards = Alignment.End, animationSpec = tween(110))
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    KtvActionButton(
                        label = "插播",
                        compact = true,
                        accent = KtvPalette.Cyan,
                        onClick = {
                            onInsertNext()
                            orderedPulseTick++
                        }
                    )
                    KtvActionButton(
                        label = "唱",
                        compact = true,
                        accent = KtvPalette.Cyan,
                        onClick = {
                            onPlayNow()
                            orderedPulseTick++
                        }
                    )
                }
            }

            KtvActionButton(
                label = if (recentlyOrdered) "✓ 已点" else "点歌",
                primary = true,
                compact = true,
                accent = orderAccent,
                onClick = {
                    onOrder()
                    orderedPulseTick++
                },
                modifier = Modifier.scale(orderScale)
            )
        }
    }
}

@Composable
private fun QueuedTrackRow(
    index: Int,
    song: QueuedSong,
    aiStatus: TrackAiStatus?,
    aiProgress: Float,
    onPlayNow: () -> Unit,
    onTop: () -> Unit,
    onUp: () -> Unit,
    onRemove: () -> Unit
) {
    val rowInteraction = remember { MutableInteractionSource() }
    val hovered by rowInteraction.collectIsHoveredAsState()
    val rowShape = RoundedCornerShape(KtvRadius.Md)

    val rowBg by animateColorAsState(
        targetValue = if (hovered) Color(0x16FFFFFF) else Color(0x0BFFFFFF),
        animationSpec = tween(130)
    )
    val rowBorder by animateColorAsState(
        targetValue = if (hovered) KtvPalette.BorderSubtle else KtvPalette.BorderHairline,
        animationSpec = tween(130)
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(rowBg)
            .border(1.dp, rowBorder, rowShape)
            .hoverable(rowInteraction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = rowInteraction, indication = null, onClick = onPlayNow)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 11.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Number badge
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(RoundedCornerShape(KtvRadius.Xs))
                    .background(
                        if (index == 0) KtvPalette.Rose.copy(alpha = 0.18f)
                        else KtvPalette.ControlSurface
                    ),
                contentAlignment = Alignment.Center
            ) {
                KtvText(
                    text = "${index + 1}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (index == 0) KtvPalette.RoseLight else KtvPalette.TextMuted
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    KtvText(
                        text = song.item.title,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = KtvPalette.TextPrimary,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    val statusBadge: Pair<String, Color>? = when (aiStatus) {
                        TrackAiStatus.PAIRED -> "真伴奏 ✓" to KtvPalette.Mint
                        TrackAiStatus.CACHED -> "AI就绪 ✓" to KtvPalette.Cyan
                        TrackAiStatus.PROCESSING -> "分离 ${(aiProgress * 100).roundToInt()}%" to KtvPalette.Rose
                        TrackAiStatus.QUEUED -> "待分离" to KtvPalette.TextMuted
                        TrackAiStatus.ON_DEMAND -> "按需分离" to KtvPalette.TextMuted
                        null -> null
                    }
                    if (statusBadge != null) {
                        KtvStatusPill(
                            text = statusBadge.first,
                            accent = statusBadge.second
                        )
                    }
                }
                KtvText(
                    text = "${song.item.artist} · ${song.requestedBy}",
                    fontSize = 11.5.sp,
                    color = KtvPalette.TextMuted
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (index > 0) {
                    KtvIconButton(
                        onClick = onTop,
                        icon = KtvIconType.PinTop,
                        accent = KtvPalette.Cyan,
                        height = 26.dp,
                        tooltip = "顶歌到第一位"
                    )
                    KtvIconButton(
                        onClick = onUp,
                        icon = KtvIconType.ArrowUp,
                        height = 26.dp,
                        tooltip = "上移一位"
                    )
                }
                KtvIconButton(
                    onClick = onRemove,
                    icon = KtvIconType.Trash,
                    accent = KtvPalette.Danger,
                    height = 26.dp,
                    tooltip = "从已点歌单移除"
                )
            }
        }

        // Sleek 2.dp gradient progress bar flush along the bottom edge of the clipped row
        if (aiStatus == TrackAiStatus.PROCESSING) {
            val clampedProgress = aiProgress.coerceIn(0.03f, 1f)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(Color(0x14FFFFFF))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(clampedProgress)
                        .height(2.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(KtvPalette.Cyan, KtvPalette.Rose)
                            )
                        )
                )
            }
        }
    }
}

@Composable
private fun HistoryRow(
    record: SungRecord,
    onReplay: () -> Unit
) {
    val rowInteraction = remember { MutableInteractionSource() }
    val hovered by rowInteraction.collectIsHoveredAsState()
    val rowShape = RoundedCornerShape(KtvRadius.Md)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(if (hovered) Color(0x16FFFFFF) else Color(0x0BFFFFFF))
            .border(
                1.dp,
                if (hovered) KtvPalette.BorderSubtle else KtvPalette.BorderHairline,
                rowShape
            )
            .hoverable(rowInteraction)
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                KtvText(
                    text = record.item.title,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = KtvPalette.TextPrimary,
                    modifier = Modifier.weight(1f, fill = false)
                )
                val score = record.score
                if (score != null) {
                    KtvStatusPill(
                        text = "${score.rank} · ${score.finalScore}分",
                        accent = KtvPalette.Gold
                    )
                }
            }
            val subInfo = record.score?.let {
                "${record.item.artist} · 音准 ${it.pitchAccuracyPercent}% · 连击 x${it.bestCombo}"
            } ?: "${record.item.artist} · 已演唱"
            KtvText(
                text = subInfo,
                fontSize = 11.5.sp,
                color = KtvPalette.TextMuted
            )
        }
        KtvActionButton(
            label = "再唱",
            icon = KtvIconType.Replay,
            compact = true,
            active = true,
            accent = KtvPalette.Cyan,
            onClick = onReplay
        )
    }
}

@Composable
private fun EmptyHintCard(message: String) {
    KtvSectionCard(
        paddingHorizontal = 16.dp,
        paddingVertical = 22.dp
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            KtvText(
                text = message,
                fontSize = 12.5.sp,
                color = KtvPalette.TextMuted,
                maxLines = 4,
                textAlign = TextAlign.Center
            )
        }
    }
}

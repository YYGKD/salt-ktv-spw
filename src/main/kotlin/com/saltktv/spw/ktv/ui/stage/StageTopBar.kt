package com.saltktv.spw.ktv.ui.stage

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.saltktv.spw.ktv.KtvEngineMode
import com.saltktv.spw.ktv.KtvUiState
import com.saltktv.spw.ktv.ui.design.KtvIconButton
import com.saltktv.spw.ktv.ui.design.KtvIconType
import com.saltktv.spw.ktv.ui.design.KtvPalette
import com.saltktv.spw.ktv.ui.design.KtvRadius
import com.saltktv.spw.ktv.ui.design.KtvStatusPill
import com.saltktv.spw.ktv.ui.design.KtvText
import kotlin.math.roundToInt

/**
 * Unobtrusive transparent top drag strip preserving SPW's native 40dp PlatformCaptionBarHitTest
 * window-drag and double-click-maximize region when KTV is embedded inside the host window.
 */
@Composable
fun EmbeddedTopDragStrip(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(40.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(width = 36.dp, height = 3.dp)
                .clip(RoundedCornerShape(KtvRadius.Pill))
                .background(Color(0x3DFFFFFF))
        )
    }
}

/**
 * Slim glass header bar for the KTV stage with album cover, AI separation status pill,
 * and a crisp icon-first toolbar.
 */
@Composable
fun StageTopBar(
    uiState: KtvUiState,
    coverBitmap: ImageBitmap?,
    nextQueuedTitle: String?,
    queueCount: Int,
    isFullscreen: Boolean,
    isEmbeddedInHost: Boolean,
    centeredLyrics: Boolean,
    showTranslation: Boolean,
    showPicker: Boolean,
    lanRunning: Boolean,
    onToggleFullscreen: () -> Unit,
    onToggleCentered: () -> Unit,
    onToggleTranslation: () -> Unit,
    onTogglePicker: () -> Unit,
    onOpenQr: () -> Unit,
    onPopOutStandalone: (() -> Unit)?,
    onDockEmbedded: (() -> Unit)?,
    onCloseEmbedded: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(KtvPalette.GlassSurface)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val compactHeader = maxWidth < 620.dp
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = if (compactHeader) 12.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compactHeader) 8.dp else 12.dp)
            ) {
                // Left: Optional SPW back button + album cover + track title & AI status
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (compactHeader) 8.dp else 10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    if (isEmbeddedInHost && onCloseEmbedded != null) {
                        KtvIconButton(
                            onClick = onCloseEmbedded,
                            icon = KtvIconType.ChevronLeft,
                            label = if (compactHeader) null else "SPW",
                            height = 30.dp,
                            tooltip = "返回 Salt Player 主界面 (Esc)"
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(if (compactHeader) 36.dp else 40.dp)
                            .clip(RoundedCornerShape(KtvRadius.Sm))
                            .background(KtvPalette.GlassSurfaceSubtle)
                            .border(1.dp, KtvPalette.BorderSubtle, RoundedCornerShape(KtvRadius.Sm)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (coverBitmap != null) {
                            Image(
                                bitmap = coverBitmap,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            KtvText(
                                text = "KTV",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = KtvPalette.Rose
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        val track = uiState.activeTrack
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            KtvText(
                                text = track?.title ?: "等待播放歌曲",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = KtvPalette.TextPrimary,
                                modifier = Modifier.weight(1f, fill = false)
                            )

                            val sep = uiState.separationStatus
                            when {
                                sep.usingPairedFile -> KtvStatusPill(text = "真伴奏 ✓", accent = KtvPalette.Mint)
                                sep.fromCache -> KtvStatusPill(text = "AI双轨", accent = KtvPalette.Cyan)
                                sep.isDone -> KtvStatusPill(text = "AI双轨", accent = KtvPalette.Cyan)
                                sep.active -> KtvStatusPill(
                                    text = "AI ${(sep.progress * 100).roundToInt()}%",
                                    accent = KtvPalette.Gold
                                )
                            }
                        }

                        val subtitle = if (track != null) {
                            val modeLabel = if (uiState.mode == KtvEngineMode.STAGE_ENGINE) "舞台模式" else "待机"
                            val nextLabel = nextQueuedTitle?.let { " · 下一首：$it" } ?: ""
                            "${track.artist} · $modeLabel$nextLabel"
                        } else {
                            "在右侧点歌台点歌，或在 SPW 中播放歌曲"
                        }
                        KtvText(
                            text = subtitle,
                            fontSize = 11.5.sp,
                            color = KtvPalette.TextMuted
                        )
                    }
                }

                // Right: Crisp toolbar buttons
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (compactHeader) 4.dp else 6.dp)
                ) {
                    KtvIconButton(
                        onClick = onToggleCentered,
                        icon = if (centeredLyrics) KtvIconType.LyricsCenter else KtvIconType.LyricsDual,
                        label = if (compactHeader) null else if (centeredLyrics) "居中" else "双行",
                        active = centeredLyrics,
                        accent = KtvPalette.Cyan,
                        tooltip = if (centeredLyrics) "切换为双行 KTV 歌词" else "切换为居中多行歌词"
                    )

                    val hasSubLyrics = uiState.lyrics.lines.any {
                        !it.subText.isNullOrBlank() || !it.romanText.isNullOrBlank()
                    }
                    KtvIconButton(
                        onClick = onToggleTranslation,
                        label = "译",
                        active = hasSubLyrics && showTranslation,
                        enabled = hasSubLyrics,
                        accent = KtvPalette.Cyan,
                        tooltip = when {
                            !hasSubLyrics -> "当前曲目暂无翻译或注音"
                            showTranslation -> "隐藏翻译与注音"
                            else -> "显示翻译与注音"
                        }
                    )

                    KtvIconButton(
                        onClick = onOpenQr,
                        icon = KtvIconType.QrCode,
                        active = lanRunning,
                        accent = KtvPalette.Cyan,
                        tooltip = if (lanRunning) "手机扫码点歌（局域网服务运行中）" else "开启手机扫码点歌 / 遥控"
                    )

                    if (isEmbeddedInHost && onPopOutStandalone != null) {
                        KtvIconButton(
                            onClick = onPopOutStandalone,
                            icon = KtvIconType.PopOut,
                            accent = KtvPalette.Cyan,
                            tooltip = "弹出独立 KTV 窗口"
                        )
                    } else if (!isEmbeddedInHost && onDockEmbedded != null) {
                        KtvIconButton(
                            onClick = onDockEmbedded,
                            icon = KtvIconType.DockIn,
                            accent = KtvPalette.Cyan,
                            tooltip = "嵌入 SPW 主窗口"
                        )
                    }

                    KtvIconButton(
                        onClick = onToggleFullscreen,
                        icon = if (isFullscreen) KtvIconType.FullscreenExit else KtvIconType.FullscreenEnter,
                        active = isFullscreen,
                        accent = KtvPalette.Cyan,
                        tooltip = when {
                            isEmbeddedInHost && isFullscreen -> "还原窗口 (F11)"
                            isEmbeddedInHost -> "最大化窗口 (F11)"
                            isFullscreen -> "退出全屏 (F11)"
                            else -> "全屏显示 (F11)"
                        }
                    )

                    KtvIconButton(
                        onClick = onTogglePicker,
                        icon = KtvIconType.QueueMusic,
                        badgeCount = queueCount.takeIf { it > 0 },
                        active = showPicker,
                        accent = KtvPalette.Rose,
                        tooltip = if (showPicker) "收起点歌台" else "展开点歌台"
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(KtvPalette.BorderHairline)
        )
    }
}

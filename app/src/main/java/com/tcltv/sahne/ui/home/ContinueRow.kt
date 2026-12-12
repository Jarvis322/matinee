package com.tcltv.sahne.ui.home

import androidx.compose.foundation.Image
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import com.tcltv.sahne.ui.LocalReduceMotion
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tcltv.sahne.ContinueItem
import com.tcltv.sahne.LauncherViewModel
import com.tcltv.sahne.R
import com.tcltv.sahne.data.LaunchableApp
import com.tcltv.sahne.data.LastPlayed
import com.tcltv.sahne.ui.GlassStyle
import com.tcltv.sahne.ui.Palette
import com.tcltv.sahne.ui.glass
import com.tcltv.sahne.ui.appCardFocus
import com.tcltv.sahne.ui.interStyle
import com.tcltv.sahne.ui.rememberFocusSheen

/**
 * What each app last played, newest first. The selected item opens into a wide card with its picture, title, progress
 * and a Continue button; the others wait beside it as round covers ringed by their progress. Selecting a card opens
 * the item, or the app, which in most cases picks up where it stopped.
 */
@Composable
internal fun ContinueRow(
    items: List<ContinueItem>,
    viewModel: LauncherViewModel,
    onOpen: (LaunchableApp) -> Unit,
    modifier: Modifier = Modifier,
    side: Dp = ROW_SIDE.dp,
) {
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = items.indexOfFirst { it.entry.packageName == selectedKey }.takeIf { it >= 0 } ?: 0
    Column(modifier) {
        ContinueHeader(side, stringResource(R.string.continue_counter, selected + 1, items.size))
        SmoothScrolling {
            LazyRow(
                contentPadding = PaddingValues(start = side, end = side, top = 12.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(ITEM_GAP.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                itemsIndexed(items, key = { _, item -> item.entry.packageName }) { index, item ->
                    ContinueItemView(
                        item = item,
                        expanded = index == selected,
                        viewModel = viewModel,
                        onFocused = { selectedKey = item.entry.packageName },
                        // Items from Watch Next open at the item itself, which the app's launcher screen wouldn't.
                        onOpen = { if (item.entry.intentUri != null) viewModel.openContinue(item) else onOpen(item.app) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ContinueHeader(side: Dp, counter: String?) {
    Row(Modifier.padding(start = side), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(20.dp).clip(CircleShape).background(HEART_PINK), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(11.dp)) { drawPath(heartPath(size), Color.White) }
        }
        Spacer(Modifier.width(9.dp))
        BasicText(stringResource(R.string.section_continue_watching), style = interStyle(15.sp, 800, Palette.TextPrimary))
        if (counter != null) {
            Spacer(Modifier.width(10.dp))
            BasicText(
                counter,
                style = interStyle(9.5.sp, 600, Color.White.copy(alpha = 0.72f)),
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

/**
 * One focus target per item whatever its shape, so focus stays put while the selected item grows into the wide card.
 * Once grown it asks the row to bring it fully into view, since the row only scrolls for the size it had on focus.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueItemView(
    item: ContinueItem,
    expanded: Boolean,
    viewModel: LauncherViewModel,
    onFocused: () -> Unit,
    onOpen: () -> Unit,
) {
    val entry = item.entry
    val app = item.app
    var focused by remember { mutableStateOf(false) }
    val origin = LocalLaunchOrigin.current
    val bringIntoView = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val width by animateDpAsState(
        if (expanded) EXPANDED_WIDTH.dp else ORB_ITEM_WIDTH.dp,
        animationSpec = if (LocalReduceMotion.current) snap() else spring(dampingRatio = 0.85f, stiffness = 420f),
        label = "continueWidth",
        finishedListener = { if (expanded && focused) scope.launch { bringIntoView.bringIntoView() } },
    )
    Box(
        Modifier
            .width(width)
            .height(ITEM_HEIGHT.dp)
            .bringIntoViewRequester(bringIntoView)
            .onGloballyPositioned { if (focused) origin.bounds = it.boundsInRoot() }
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .semantics { contentDescription = listOfNotNull(entry.title, entry.subtitle, app.label).joinToString(", ") }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onOpen),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (expanded) ExpandedCard(item, focused, viewModel) else Orb(item, viewModel)
    }
}

@Composable
private fun ExpandedCard(item: ContinueItem, focused: Boolean, viewModel: LauncherViewModel) {
    val entry = item.entry
    val app = item.app
    val accent = Color(app.accent)
    val shape = RoundedCornerShape(22.dp)
    Row(
        Modifier
            .requiredWidth(EXPANDED_WIDTH.dp)
            .fillMaxHeight()
            .shadow(if (focused) 24.dp else 8.dp, shape)
            .clip(shape)
            .background(Brush.linearGradient(listOf(lerp(accent, Color.Black, 0.62f), lerp(accent, Color.Black, 0.86f))))
            .border(if (focused) 2.dp else 1.dp, Color.White.copy(alpha = if (focused) 0.92f else 0.14f), shape)
            .padding(12.dp),
    ) {
        Box(
            Modifier
                .width(EXPANDED_PICTURE_WIDTH.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(16.dp))
                .background(lerp(accent, Color.Black, 0.5f)),
        ) {
            CardPicture(entry, app, viewModel)
        }
        Column(Modifier.weight(1f).fillMaxHeight().padding(start = 16.dp, end = 4.dp, top = 2.dp)) {
            Row(
                Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.1f))
                    .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                    .padding(start = 4.dp, end = 10.dp, top = 3.dp, bottom = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(15.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                    PlayTriangle(lerp(accent, Color.White, 0.1f), Modifier.size(6.dp).offset(x = 0.5.dp))
                }
                Spacer(Modifier.width(6.dp))
                BasicText(stringResource(R.string.continue_resume), maxLines = 1, style = interStyle(10.sp, 600, Palette.TextPrimary))
            }
            BasicText(
                entry.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = interStyle(17.sp, 800, Palette.TextPrimary).copy(lineHeight = 21.sp),
                modifier = Modifier.padding(top = 9.dp),
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                app.glyph?.let {
                    Image(it, contentDescription = null, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(6.dp))
                }
                BasicText(
                    listOfNotNull(entry.subtitle, app.label).joinToString(" · "),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = interStyle(10.5.sp, 500, Palette.TextSecondary),
                )
            }
            Spacer(Modifier.weight(1f))
            entry.progress?.let { progress ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 12.dp)) {
                    ProgressSlider(progress, accent, Modifier.weight(1f))
                    remainingMinutes(entry)?.let {
                        BasicText(
                            stringResource(R.string.minutes_left, it),
                            maxLines = 1,
                            style = interStyle(10.5.sp, 700, Palette.TextPrimary),
                            modifier = Modifier.padding(start = 10.dp),
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier
                        .clip(CircleShape)
                        .background(Color.White)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlayTriangle(Color.Black, Modifier.size(9.dp))
                    Spacer(Modifier.width(8.dp))
                    BasicText(stringResource(R.string.continue_play), maxLines = 1, style = interStyle(12.sp, 800, Color.Black))
                }
                BasicText(
                    stringResource(R.string.continue_open_hint, app.label),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = interStyle(9.5.sp, 500, Palette.TextSecondary),
                    modifier = Modifier.padding(start = 10.dp),
                )
            }
        }
    }
}

/** A slim track with the watched part in the app's colour and a white knob where the item stopped. */
@Composable
private fun ProgressSlider(progress: Float, accent: Color, modifier: Modifier) {
    val fill = Brush.horizontalGradient(listOf(lerp(accent, Color.White, 0.45f), lerp(accent, Color.White, 0.08f)))
    Canvas(modifier.height(14.dp)) {
        val track = 4.dp.toPx()
        val y = size.height / 2
        val knob = 6.5.dp.toPx()
        val x = knob + (size.width - 2 * knob) * progress
        drawRoundRect(Color.White.copy(alpha = 0.16f), Offset(0f, y - track / 2), Size(size.width, track), CornerRadius(track / 2))
        drawRoundRect(fill, Offset(0f, y - track / 2), Size(x, track), CornerRadius(track / 2))
        drawCircle(Color.Black.copy(alpha = 0.3f), knob + 1.5.dp.toPx(), Offset(x, y + 1.dp.toPx()))
        drawCircle(Color.White, knob, Offset(x, y))
    }
}

/** A waiting item: its picture in a circle ringed by how much has been watched, the app's badge, title and time left. */
@Composable
private fun Orb(item: ContinueItem, viewModel: LauncherViewModel) {
    val entry = item.entry
    val app = item.app
    val accent = Color(app.accent)
    Column(Modifier.requiredWidth(ORB_ITEM_WIDTH.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(ORB_SIZE.dp)) {
            val ring = lerp(accent, Color.White, 0.12f)
            Canvas(Modifier.fillMaxSize()) {
                val stroke = 3.5.dp.toPx()
                val inset = stroke / 2
                val arcSize = Size(size.width - stroke, size.height - stroke)
                drawArc(Color.White.copy(alpha = 0.12f), 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
                entry.progress?.let {
                    drawArc(ring, -90f, 360f * it, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                }
            }
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size((ORB_SIZE - 14).dp)
                    .clip(CircleShape)
                    .background(lerp(accent, Color.Black, 0.5f)),
            ) {
                CardPicture(entry, app, viewModel, preferCover = true)
            }
            (app.glyph ?: app.icon)?.let {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 2.dp, y = (-4).dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Palette.Background)
                        .border(2.dp, Color.White, CircleShape)
                        .padding(5.dp),
                ) {
                    Image(it, contentDescription = null, modifier = Modifier.fillMaxSize())
                }
            }
        }
        BasicText(
            entry.title,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = interStyle(10.5.sp, 600, Palette.TextPrimary).copy(lineHeight = 13.sp, textAlign = TextAlign.Center),
            modifier = Modifier.padding(top = 8.dp),
        )
        remainingMinutes(entry)?.let { minutes ->
            val almostDone = minutes <= ALMOST_DONE_MINUTES
            BasicText(
                if (almostDone) stringResource(R.string.continue_almost_done, minutes) else stringResource(R.string.minutes_left, minutes),
                maxLines = 1,
                style = interStyle(9.5.sp, 700, if (almostDone) ALMOST_DONE_TEXT else Palette.TextPrimary),
                modifier = Modifier
                    .padding(top = 6.dp)
                    .clip(CircleShape)
                    .background(if (almostDone) ALMOST_DONE_AMBER else Color.White.copy(alpha = 0.08f))
                    .border(1.dp, if (almostDone) Color.Transparent else Color.White.copy(alpha = 0.14f), CircleShape)
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
private fun PlayTriangle(color: Color, modifier: Modifier) {
    Canvas(modifier) {
        drawPath(
            Path().apply {
                moveTo(0f, 0f)
                lineTo(size.width, size.height / 2)
                lineTo(0f, size.height)
                close()
            },
            color,
        )
    }
}

private fun heartPath(size: Size): Path = Path().apply {
    val w = size.width
    val h = size.height
    moveTo(w / 2, h * 0.92f)
    cubicTo(w * 0.1f, h * 0.62f, -w * 0.02f, h * 0.3f, w * 0.22f, h * 0.12f)
    cubicTo(w * 0.36f, h * 0.02f, w * 0.48f, h * 0.12f, w / 2, h * 0.24f)
    cubicTo(w * 0.52f, h * 0.12f, w * 0.64f, h * 0.02f, w * 0.78f, h * 0.12f)
    cubicTo(w * 1.02f, h * 0.3f, w * 0.9f, h * 0.62f, w / 2, h * 0.92f)
    close()
}

/**
 * Stands in for Continue watching while Matinee has no notification access, which is what fills it; without this the
 * row simply never appears and nothing says why. Selecting it grants access (over Automatic ADB) or opens the screen.
 */
@Composable
internal fun ContinueAccessHint(viewModel: LauncherViewModel, modifier: Modifier = Modifier, side: Dp = ROW_SIDE.dp) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    val sheen = rememberFocusSheen(focused)
    val title = stringResource(R.string.continue_hint_title)
    val body = stringResource(R.string.continue_hint_body)
    Column(modifier) {
        ContinueHeader(side, counter = null)
        Box(
            Modifier
                .padding(start = side, top = 12.dp, bottom = 16.dp)
                .size(HINT_WIDTH.dp, CARD_HEIGHT.dp)
                .scaleBy(focusScale(focused, 1.04f))
                .glass(shape, if (focused) GlassStyle.Lit else GlassStyle.Pill)
                .appCardFocus(sheen, shape, lightCard = false)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = "$title. $body" }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { viewModel.requestNotificationAccess() },
        ) {
            Column(Modifier.align(Alignment.CenterStart).padding(horizontal = 18.dp)) {
                BasicText(title, style = interStyle(14.sp, 700, Palette.TextPrimary))
                BasicText(body, style = interStyle(10.5.sp, 500, Palette.TextSecondary).copy(lineHeight = 15.sp), modifier = Modifier.padding(top = 5.dp))
            }
        }
    }
}

/** TMDB's wide picture first, then the app's own cover, then the app's banner on its accent colour. */
@Composable
private fun CardPicture(entry: LastPlayed, app: LaunchableApp, viewModel: LauncherViewModel, preferCover: Boolean = false) {
    var backdrop by remember(entry.title, entry.subtitle) { mutableStateOf<ImageBitmap?>(null) }
    var cover by remember(entry.artworkPath, entry.updatedAt) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(entry.title, entry.subtitle) { backdrop = viewModel.loadBackdrop(entry) }
    LaunchedEffect(entry.artworkPath, entry.updatedAt) { cover = viewModel.loadArtwork(entry) }
    // A round frame shows the middle of the picture, where the app's own cover is more telling than a wide backdrop.
    val wide = if (preferCover && cover != null) null else backdrop
    val own = cover
    when {
        wide != null -> Image(wide, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        own != null -> Image(
            own,
            contentDescription = null,
            // Square covers (music) are shown whole instead of cropped into the wide frame.
            contentScale = if (entry.artworkIsSquare && !preferCover) ContentScale.Fit else ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        else -> app.banner?.let {
            Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(24.dp), alpha = 0.5f)
        }
    }
}

private fun remainingMinutes(entry: LastPlayed): Int? {
    if (entry.durationMs <= 0 || entry.positionMs < 0) return null
    return ((entry.durationMs - entry.positionMs) / 60_000).toInt().takeIf { it >= 1 }
}

private const val ROW_SIDE = 48
private const val ITEM_GAP = 14
private const val ITEM_HEIGHT = 196
private const val EXPANDED_WIDTH = 500
private const val EXPANDED_PICTURE_WIDTH = 236
private const val ORB_ITEM_WIDTH = 104
private const val ORB_SIZE = 94
private const val ALMOST_DONE_MINUTES = 5
private val HEART_PINK = Color(0xFFF2557A)
private val ALMOST_DONE_AMBER = Color(0xFFF7C04A)
private val ALMOST_DONE_TEXT = Color(0xFF2A1A00)
private const val CARD_HEIGHT = 120
private const val HINT_WIDTH = 444

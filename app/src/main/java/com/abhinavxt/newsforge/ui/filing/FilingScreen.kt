package com.abhinavxt.newsforge.ui.filing

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.filing.PageSize
import com.abhinavxt.newsforge.data.PdfPages
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.TonalButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_ZOOM = 4f
private const val DOUBLE_TAP_ZOOM = 2.5f

/**
 * One PDF, page by page.
 *
 * @param figures what the app already holds about these results, if they are results.
 * @param closer outlives the screen, for closing the file behind a page still being drawn.
 */
@Composable
fun FilingScreen(
    vm: FilingViewModel,
    title: String?,
    subtitle: String,
    figures: String?,
    closer: CoroutineScope,
    onBack: () -> Unit,
    onShare: (FilingState.Ready) -> Unit,
    onOpenInBrowser: () -> Unit,
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.load() }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader(title = title?.takeIf { it.isNotBlank() } ?: "Document", subtitle = subtitle, onBack = onBack) {
                (state as? FilingState.Ready)?.let { ready ->
                    IconCircleButton(R.drawable.ic_share, "Share", onClick = { onShare(ready) })
                }
                IconCircleButton(R.drawable.ic_open, "Open in browser", onClick = onOpenInBrowser, modifier = Modifier.padding(start = 8.dp))
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            figures?.let {
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
                    Text("Read the figures", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }
            when (val now = state) {
                FilingState.Loading -> Column(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator()
                    Text("Getting the file…", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
                }
                is FilingState.Failed -> Failure(now.message, onRetry = { vm.load(retry = true) }, onOpenInBrowser)
                is FilingState.Ready -> Document(now, closer, onOpenInBrowser)
            }
        }
    }
}

@Composable
private fun Failure(message: String, onRetry: () -> Unit, onOpenInBrowser: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = ScreenGutter),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(message, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        TonalButton("Try again", onClick = onRetry, icon = R.drawable.ic_refresh, modifier = Modifier.fillMaxWidth().padding(top = 16.dp))
        TonalButton("Open in browser", onClick = onOpenInBrowser, icon = R.drawable.ic_open, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
    }
}

@Composable
private fun Document(ready: FilingState.Ready, closer: CoroutineScope, onOpenInBrowser: () -> Unit) {
    var pages by remember(ready.file) { mutableStateOf<PdfPages?>(null) }
    var broken by remember(ready.file) { mutableStateOf(false) }
    var attempt by remember(ready.file) { mutableIntStateOf(0) }
    DisposableEffect(ready.file, attempt) {
        var left = false
        val job = closer.launch(Dispatchers.Main) {
            val opened = withContext(Dispatchers.IO) { runCatching { PdfPages.open(ready.file) }.getOrNull() }
            when {
                opened == null -> broken = true
                left -> opened.close(closer)
                else -> pages = opened
            }
        }
        onDispose {
            left = true
            if (job.isCompleted) pages?.close(closer)
        }
    }
    val open = pages
    when {
        open != null -> Pages(open)
        broken -> Failure("This PDF could not be opened.", onRetry = { broken = false; attempt++ }, onOpenInBrowser)
        else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
}

@Composable
private fun Pages(pdf: PdfPages) {
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    // Kept as a page and how far down it, which survive a change of width; pixels would not.
    var savedPage by rememberSaveable { mutableIntStateOf(0) }
    var savedDown by rememberSaveable { mutableFloatStateOf(0f) }
    val list = rememberLazyListState()
    val across = rememberScrollState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant)) {
        val viewport = constraints.maxWidth
        val pageWidth = (viewport * zoom).toInt()
        val widthDp = with(density) { pageWidth.toDp() }
        var restored by remember { mutableStateOf(false) }
        // Drawn again at the new size once the fingers have stopped; stretched until then.
        var drawWidth by remember { mutableIntStateOf(pageWidth) }
        LaunchedEffect(pageWidth) {
            delay(250)
            drawWidth = pageWidth
        }
        LaunchedEffect(viewport) {
            restored = false
            val (w, h) = pdf.sizes[savedPage.coerceIn(0, pdf.sizes.lastIndex)]
            list.scrollToItem(savedPage.coerceIn(0, pdf.sizes.lastIndex), (savedDown * pageWidth * PageSize.aspect(w, h)).toInt())
            restored = true
        }
        LaunchedEffect(restored) {
            if (!restored) return@LaunchedEffect
            snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }.collect { (index, offset) ->
                val height = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.size ?: return@collect
                savedPage = index
                savedDown = offset.toFloat() / height
            }
        }

        fun zoomTo(target: Float, at: Offset) {
            val next = target.coerceIn(1f, MAX_ZOOM)
            val ratio = next / zoom
            if (ratio == 1f) return
            zoom = next
            // What was under the fingers stays there.
            val x = (across.value + at.x) * ratio - at.x
            val down = (list.firstVisibleItemScrollOffset + at.y) * (ratio - 1)
            scope.launch {
                withFrameNanos { }
                across.scrollTo(x.toInt())
                list.scrollBy(down)
            }
        }

        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { zoomTo(if (zoom > 1.05f) 1f else DOUBLE_TAP_ZOOM, it) }) }
                // Seen before the list, so two fingers do not scroll it.
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } >= 2) {
                                val by = event.calculateZoom()
                                if (by != 1f) zoomTo(zoom * by, event.calculateCentroid())
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                .horizontalScroll(across),
        ) {
            LazyColumn(Modifier.width(widthDp).fillMaxHeight(), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(pdf.sizes.size) { i -> Page(pdf, i, pageWidth, drawWidth) }
            }
        }
        PageNumber(list, pdf.sizes.size, Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp))
    }
}

@Composable
private fun Page(pdf: PdfPages, index: Int, width: Int, drawWidth: Int) {
    val (w, h) = pdf.sizes[index]
    val density = LocalDensity.current
    // Held only while the page is on or near the screen.
    var image by remember(pdf, index) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    var failed by remember(pdf, index) { mutableStateOf(false) }
    var attempt by remember(pdf, index) { mutableIntStateOf(0) }
    LaunchedEffect(pdf, index, drawWidth, attempt) {
        val drawn = pdf.render(index, drawWidth)
        if (drawn != null) image = drawn.asImageBitmap()
        failed = drawn == null
    }
    val size = with(density) { Modifier.width(width.toDp()).height((width * PageSize.aspect(w, h)).toDp()) }
    val said = "Page ${index + 1} of ${pdf.sizes.size}"
    Box(size.background(Color.White).semantics { contentDescription = said }) {
        val held = image
        if (held != null) {
            // Kept, stretched, when only drawing it again at another size failed.
            androidx.compose.foundation.Image(held, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        } else if (failed) {
            Column(
                Modifier.align(Alignment.Center).padding(horizontal = ScreenGutter),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // The page is white in either theme.
                Text("This page could not be drawn.", style = MaterialTheme.typography.bodyMedium, color = Color.Black)
                TonalButton("Try again", onClick = { failed = false; attempt++ }, icon = R.drawable.ic_refresh, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

/** The page across the middle of the screen. */
@Composable
private fun PageNumber(list: LazyListState, count: Int, modifier: Modifier) {
    val page by remember(list) {
        derivedStateOf {
            val info = list.layoutInfo
            val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2
            info.visibleItemsInfo.lastOrNull { it.offset <= middle }?.index ?: list.firstVisibleItemIndex
        }
    }
    Text(
        "${page + 1} of $count",
        style = MaterialTheme.typography.labelMedium,
        color = Color.White,
        modifier = modifier.clip(RoundedCornerShape(50)).background(Color(0xCC000000)).padding(horizontal = 12.dp, vertical = 4.dp),
    )
}

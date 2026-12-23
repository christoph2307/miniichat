package com.miniichat.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.miniichat.R
import com.miniichat.documents.Block
import com.miniichat.documents.DocKind
import com.miniichat.documents.Document
import com.miniichat.documents.ExcelReader
import com.miniichat.documents.Run
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.roundToInt

/** What the reader shows. [document] is null while reading and when [problem] is set. */
data class OpenDocument(
    val name: String,
    /** the original, for other apps */
    val file: File?,
    val kind: DocKind,
    val document: Document? = null,
    val problem: Problem? = null,
    /** PDF whose pages can be drawn: [file], or its copy without password */
    val pages: File? = null,
    /** opened from a chat, where it is already attached */
    val inChat: Boolean = false
) {
    enum class Problem { GONE, UNREADABLE, PASSWORD, WRONG_PASSWORD, LOCKED_OFFICE }
}

/** Reader for Word, Excel, PowerPoint and PDF files. Everything happens on the phone. */
@Composable
fun DocumentScreen(doc: OpenDocument, onClose: () -> Unit, onAskAi: () -> Unit, onPassword: (String) -> Unit) {
    val ctx = LocalContext.current
    var asText by rememberSaveable(doc.file?.path) { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            AppTopBar(doc.name, onBack = onClose) {
                Row {
                    if (doc.pages != null) IconButton(onClick = { asText = !asText }) {
                        if (asText) Icon(Icons.Default.PictureAsPdf, stringResource(R.string.doc_show_pages))
                        else Icon(Icons.Default.TextFields, stringResource(R.string.doc_show_text))
                    }
                    if (!doc.inChat && doc.document != null) IconButton(onClick = onAskAi) {
                        Icon(Icons.Default.AutoAwesome, stringResource(R.string.doc_ask_ai))
                    }
                    if (doc.file != null) IconButton(onClick = { openElsewhere(ctx, doc.file, doc.kind.mimeType) }) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, stringResource(R.string.doc_open_with))
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
            val content = doc.document
            when {
                doc.problem != null -> ProblemView(doc.problem, onPassword)
                doc.pages != null && !asText -> PdfPages(doc.pages)
                content == null -> Centered { CircularProgressIndicator() }
                !content.hasText && content.sections.none { it.blocks.isNotEmpty() } ->
                    Centered { Message(stringResource(if (doc.kind == DocKind.PDF) R.string.doc_no_text else R.string.doc_empty)) }
                doc.kind == DocKind.EXCEL -> Workbook(content)
                else -> Flow(content, doc.file)
            }
        }
    }
}

private fun openElsewhere(ctx: Context, file: File, mime: String) {
    try {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", file)
        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
            .apply { clipData = ClipData.newRawUri(null, uri) }
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    } catch (_: ActivityNotFoundException) {
    } catch (e: IllegalArgumentException) { com.miniichat.util.AppLog.e("openElsewhere", e) }
}

@Composable
private fun Centered(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) { content() }

@Composable
private fun Message(text: String) =
    Text(text, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun ProblemView(p: OpenDocument.Problem, onPassword: (String) -> Unit) = Centered {
    when (p) {
        OpenDocument.Problem.GONE -> Message(stringResource(R.string.doc_gone))
        OpenDocument.Problem.UNREADABLE -> Message(stringResource(R.string.doc_unreadable))
        OpenDocument.Problem.LOCKED_OFFICE -> Message(stringResource(R.string.doc_locked_office))
        else -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            var pw by remember { mutableStateOf("") }
            Message(stringResource(R.string.doc_password))
            OutlinedTextField(pw, { pw = it }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                isError = p == OpenDocument.Problem.WRONG_PASSWORD,
                supportingText = if (p == OpenDocument.Problem.WRONG_PASSWORD) ({ Text(stringResource(R.string.doc_password_wrong)) }) else null)
            Button(onClick = { onPassword(pw) }, enabled = pw.isNotEmpty()) { Text(stringResource(R.string.doc_unlock)) }
        }
    }
}

// ── PDF pages ─────────────────────────────────────────────────────────────────────────────────

/** PdfRenderer draws one page at a time and must not be closed while it does. */
private class PdfPainter(file: File) {
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = try { PdfRenderer(fd) } catch (e: Throwable) { fd.close(); throw e }
    private val lock = Mutex()
    private var closed = false

    /** height : width of each page */
    val ratios: List<Float> = (0 until renderer.pageCount).map { i ->
        runCatching { renderer.openPage(i).use { it.height.toFloat() / it.width.coerceAtLeast(1) } }.getOrDefault(1.414f).coerceIn(0.05f, 20f)
    }

    suspend fun draw(page: Int, width: Int): ImageBitmap? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (closed) return@withLock null
            runCatching {
                // at most 12 megapixels (48 MB) a page
                val w = minOf(width.toDouble(), Math.sqrt(12_000_000.0 / ratios[page])).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, (w * ratios[page]).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                renderer.openPage(page).use { it.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
                bmp.asImageBitmap()
            }.onFailure { com.miniichat.util.AppLog.e("PDF page $page", it) }.getOrNull()
        }
    }

    suspend fun close() = lock.withLock { if (!closed) { closed = true; runCatching { renderer.close() }; runCatching { fd.close() } } }
}

@Composable
private fun PdfPages(file: File) {
    var failed by remember(file) { mutableStateOf(false) }
    val painter by produceState<PdfPainter?>(null, file) {
        var p: PdfPainter? = null
        try {
            // finishes even if the screen closes meanwhile, so that the file is closed again
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                p = runCatching { PdfPainter(file) }.onFailure { com.miniichat.util.AppLog.e("PDF", it) }.getOrNull()
            }
            value = p
            failed = p == null
            kotlinx.coroutines.awaitCancellation()
        } finally { withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { p?.close() } }
    }
    val pdf = painter
    if (failed) return Centered { Message(stringResource(R.string.doc_unreadable)) }
    if (pdf == null) return Centered { CircularProgressIndicator() }

    val list = rememberLazyListState()
    val across = rememberScrollState()
    var zoom by rememberSaveable(file.path) { mutableFloatStateOf(1f) }
    // while two fingers are down the drawn pages are only stretched; they are drawn again afterwards
    var pinch by remember { mutableFloatStateOf(1f) }
    var center by remember { mutableStateOf(Offset.Zero) }
    var settle by remember { mutableStateOf<Pair<Float, Offset>?>(null) }
    LaunchedEffect(settle) {
        val (f, c) = settle ?: return@LaunchedEffect
        withFrameNanos { }                      // the new size must be laid out first
        across.scrollTo(((across.value + c.x) * f - c.x).roundToInt().coerceAtLeast(0))
        list.scrollBy((list.firstVisibleItemScrollOffset + c.y) * (f - 1f))
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant)
        .pointerInput(file) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var pinching = false
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    if (e.changes.none { it.pressed }) break
                    if (e.changes.count { it.pressed } >= 2) {
                        if (!pinching) { pinching = true; center = e.calculateCentroid() }
                        pinch = (pinch * e.calculateZoom()).coerceIn(1f / zoom, 4f / zoom)
                    }
                    if (pinching) e.changes.forEach { it.consume() }
                }
                if (pinching) {
                    val f = pinch
                    pinch = 1f
                    if (f != 1f) { zoom *= f; settle = f to center }
                }
            }
        }) {
        val view = maxWidth
        val px = with(LocalDensity.current) { (view * zoom).toPx() }.roundToInt()
        Box(Modifier.fillMaxSize().graphicsLayer {
            scaleX = pinch; scaleY = pinch
            transformOrigin = TransformOrigin(center.x / size.width.coerceAtLeast(1f), center.y / size.height.coerceAtLeast(1f))
        }.horizontalScroll(across)) {
            LazyColumn(state = list, modifier = Modifier.width(view * zoom).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(pdf.ratios) { i, ratio ->
                    var bmp by remember(pdf) { mutableStateOf<ImageBitmap?>(null) }
                    LaunchedEffect(pdf, px) { pdf.draw(i, px)?.let { bmp = it } }
                    Box(Modifier.fillMaxWidth().height(view * zoom * ratio).background(Color.White)) {
                        bmp?.let { Image(it, contentDescription = stringResource(R.string.doc_page, i + 1), Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
                    }
                }
            }
        }
        val current by remember { derivedStateOf { list.firstVisibleItemIndex + 1 } }
        Surface(Modifier.align(Alignment.BottomCenter).padding(12.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.75f)) {
            Text("$current / ${pdf.ratios.size}", Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                color = MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.labelMedium)
        }
    }
}


// ── Word, PowerPoint, text of a PDF ───────────────────────────────────────────────────────────

private sealed interface Item {
    data class Title(val index: Int, val text: String) : Item
    data class Content(val block: Block) : Item
}

@Composable
private fun Flow(doc: Document, file: File?) {
    val items = remember(doc) {
        doc.sections.flatMapIndexed { i, s -> (if (s.title.isEmpty()) emptyList() else listOf(Item.Title(i, s.title))) + s.blocks.map { Item.Content(it) } }
    }
    SelectionContainer {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)) {
            items(items) { item ->
                when (item) {
                    is Item.Title -> Column(Modifier.padding(top = if (item.index == 0) 0.dp else 24.dp, bottom = 6.dp)) {
                        Text(
                            when (doc.kind) {
                                DocKind.POWERPOINT -> stringResource(R.string.doc_slide, item.index + 1)
                                DocKind.PDF -> stringResource(R.string.doc_page, item.index + 1)
                                else -> stringResource(if (item.text == "Footnotes") R.string.doc_footnotes else R.string.doc_header_footer)
                            },
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    is Item.Content -> when (val b = item.block) {
                        is Block.Paragraph -> ParagraphView(b)
                        is Block.Table -> TableView(b)
                        is Block.Picture -> if (file != null) PictureView(file, b.entry)
                        is Block.Sheet -> {}
                    }
                }
            }
            if (doc.truncated) item { Text(stringResource(R.string.doc_truncated), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

private fun styled(runs: List<Run>) = buildAnnotatedString {
    runs.forEach { r ->
        withStyle(SpanStyle(fontWeight = if (r.bold) FontWeight.Bold else null, fontStyle = if (r.italic) FontStyle.Italic else null)) { append(r.text) }
    }
}

@Composable
private fun ParagraphView(p: Block.Paragraph) {
    val t = MaterialTheme.typography
    val style = when (p.heading) {
        0 -> t.bodyLarge
        1 -> t.headlineSmall.copy(fontWeight = FontWeight.SemiBold)
        2 -> t.titleLarge.copy(fontWeight = FontWeight.SemiBold)
        else -> t.titleMedium.copy(fontWeight = FontWeight.SemiBold)
    }
    Row(Modifier.padding(start = (p.indent * 18).dp, top = if (p.heading > 0) 14.dp else 3.dp, bottom = 3.dp)) {
        p.marker?.let { Text(it, style = style, modifier = Modifier.widthIn(min = 20.dp).padding(end = 6.dp)) }
        Text(remember(p) { styled(p.runs) }, style = style, color = MaterialTheme.colorScheme.onBackground)
    }
}

@Composable
private fun TableView(b: Block.Table) {
    val columns = b.rows.maxOf { it.size }
    val widths = remember(b) { (0 until columns).map { c -> widthFor(b.rows.maxOf { r -> longestLine(r.getOrElse(c) { "" }) }, 220) } }
    Column(Modifier.padding(vertical = 8.dp).horizontalScroll(rememberScrollState())) {
        b.rows.forEach { row ->
            Row(Modifier.height(IntrinsicSize.Min)) {
                widths.forEachIndexed { c, w ->
                    Text(row.getOrElse(c) { "" }, Modifier.width(w).fillMaxHeight().border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                        .padding(horizontal = 6.dp, vertical = 5.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

private fun longestLine(s: String) = s.lineSequence().maxOf { it.length }
private fun widthFor(chars: Int, max: Int): Dp = (chars * 8 + 18).coerceIn(44, max).dp

@Composable
private fun PictureView(file: File, entry: String) {
    val bmp by produceState<ImageBitmap?>(null, file, entry) { value = withContext(Dispatchers.IO) { picture(file, entry) } }
    // nothing for formats Android can't draw (EMF, WMF)
    bmp?.let { Image(it, null, Modifier.fillMaxWidth().heightIn(max = 420.dp).padding(vertical = 8.dp), contentScale = ContentScale.Inside) }
}

private fun picture(file: File, entry: String): ImageBitmap? = runCatching {
    ZipFile(file).use { zip ->
        val e = zip.getEntry(entry) ?: return null
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        zip.getInputStream(e).use { BitmapFactory.decodeStream(it, null, size) }
        if (size.outWidth <= 0) return null
        var sample = 1
        while (maxOf(size.outWidth, size.outHeight) / (sample * 2) >= 1280) sample *= 2
        zip.getInputStream(e).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }?.asImageBitmap()
    }
}.getOrNull()

// ── Excel ─────────────────────────────────────────────────────────────────────────────────────

@Composable
private fun Workbook(doc: Document) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val selected = tab.coerceIn(0, doc.sections.lastIndex)
    Column {
        if (doc.sections.size > 1) ScrollableTabRow(selected, edgePadding = 8.dp) {
            doc.sections.forEachIndexed { i, s -> Tab(i == selected, { tab = i }, text = { Text(s.title, maxLines = 1) }) }
        }
        val sheet = doc.sections[selected].blocks.firstOrNull() as? Block.Sheet
        if (doc.truncated) Text(stringResource(R.string.doc_truncated), Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall)
        if (sheet == null || sheet.rows.isEmpty()) Centered { Message(stringResource(R.string.doc_empty)) }
        else key(selected) { SheetView(sheet) }
    }
}

private val NUMBER = Regex("[-+(]?[\\d.,'\\s\u00A0\u202F]*\\d[\\d.,'\\s\u00A0\u202F]*[)%€$£]?.{0,4}")

@Composable
private fun SheetView(sheet: Block.Sheet) {
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val widths = remember(sheet) {
        val chars = IntArray(sheet.columns) { 3 }
        sheet.rows.take(300).forEach { r -> r.cells.forEachIndexed { c, t -> chars[c] = maxOf(chars[c], longestLine(t)) } }
        chars.map { widthFor(it, 260) }
    }
    val starts = remember(widths) { widths.runningFold(0.dp) { a, w -> a + w } }
    val total = starts.last()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val view = maxWidth
        // only the columns on the screen exist: wide sheets stay fast
        val visible by remember(sheet, view, density) {
            derivedStateOf {
                val from = with(density) { scroll.value.toDp() }
                val first = (starts.indexOfLast { it <= from }).coerceIn(0, widths.lastIndex)
                val last = starts.indexOfFirst { it >= from + view }.let { if (it < 0) widths.lastIndex else it.coerceAtMost(widths.lastIndex) }
                first..last
            }
        }
        val line = MaterialTheme.colorScheme.outlineVariant
        val headBg = MaterialTheme.colorScheme.surfaceVariant

        @Composable
        fun cells(row: List<String>, header: Boolean) {
            Box(Modifier.width(view - HEAD_WIDTH).horizontalScroll(scroll)) {
                Row(Modifier.width(total).height(IntrinsicSize.Min)) {
                    Spacer(Modifier.width(starts[visible.first]))
                    for (c in visible) {
                        val t = if (header) ExcelReader.columnName(c) else row.getOrElse(c) { "" }
                        Text(t, Modifier.width(widths[c]).fillMaxHeight().heightIn(min = 30.dp).border(0.25.dp, line).padding(horizontal = 6.dp, vertical = 5.dp),
                            fontSize = 13.sp, lineHeight = 17.sp, maxLines = if (header) 1 else 8, overflow = TextOverflow.Ellipsis,
                            textAlign = if (header) TextAlign.Center else if (t.length < 24 && NUMBER.matches(t)) TextAlign.End else TextAlign.Start,
                            color = if (header) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground)
                    }
                }
            }
        }

        Column {
            Row(Modifier.background(headBg)) { Spacer(Modifier.width(HEAD_WIDTH)); cells(emptyList(), true) }
            LazyColumn(Modifier.fillMaxSize()) {
                items(sheet.rows) { r ->
                    Row(Modifier.height(IntrinsicSize.Min)) {
                        Box(Modifier.width(HEAD_WIDTH).fillMaxHeight().background(headBg), Alignment.Center) {
                            Text("${r.number}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        cells(r.cells, false)
                    }
                }
            }
        }
    }
}

private val HEAD_WIDTH = 44.dp

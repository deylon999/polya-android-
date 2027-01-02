package com.polya.app.ui.screens

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.polya.app.R
import com.polya.app.data.Position
import com.polya.app.data.ReadingSegment
import com.polya.app.ui.*
import com.polya.app.ui.theme.*
import java.io.File
import kotlinx.coroutines.*

@Composable
fun PdfReader(s: AppState, vm: PolyaViewModel) {
    val book = s.selectedBook
    val colors = readerPalette(s.local.reader.theme)
    var settings by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf<ReaderPanel?>(null) }
    val paused = settings || panel != null
    val bookmarked =
        s.local.readerMarks.any {
            it.bookId == book.id && it.chapter == s.chapter && it.quote.isBlank()
        }
    var image by remember(s.pdfPath, s.chapter) { mutableStateOf<Bitmap?>(null) }
    var error by remember(s.pdfPath, s.chapter) { mutableStateOf(false) }
    var scale by remember(s.chapter) { mutableFloatStateOf(1f) }
    var pan by remember(s.chapter) { mutableStateOf(Offset.Zero) }
    val transform = rememberTransformableState { zoom, offset, _ ->
        scale = (scale * zoom).coerceIn(1f, 4f)
        pan = if (scale == 1f) Offset.Zero else pan + offset
    }
    LaunchedEffect(s.pdfPath, s.chapter) {
        try {
            image =
                withContext(Dispatchers.IO) {
                    val fd =
                        ParcelFileDescriptor.open(
                            File(s.pdfPath),
                            ParcelFileDescriptor.MODE_READ_ONLY,
                        )
                    val renderer =
                        try {
                            PdfRenderer(fd)
                        } catch (e: Exception) {
                            fd.close()
                            throw e
                        }
                    renderer.use { r ->
                        r.openPage(s.chapter).use { page ->
                            val factor = minOf(2f, 1800f / page.width, 2400f / page.height)
                            Bitmap.createBitmap(
                                    (page.width * factor).toInt().coerceAtLeast(1),
                                    (page.height * factor).toInt().coerceAtLeast(1),
                                    Bitmap.Config.ARGB_8888,
                                )
                                .apply {
                                    eraseColor(android.graphics.Color.WHITE)
                                    page.render(
                                        this,
                                        null,
                                        null,
                                        PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY,
                                    )
                                }
                        }
                    }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = true
        }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(book.id) {
        vm.startReadingSession(book.id)
        onDispose { vm.stopReadingSession() }
    }
    val pageReady by rememberUpdatedState(image != null)
    LaunchedEffect(owner, book.id, paused) {
        if (!paused)
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    delay(5_000)
                    if (pageReady) vm.tickReading(5)
                }
            }
    }
    LaunchedEffect(owner, s.chapter, image != null, paused) {
        if (image != null && !paused)
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    delay(10_000)
                    vm.tickReading(0, listOf(ReadingSegment("${book.id}:pdf:${s.chapter}", 250)))
                }
            }
    }
    Column(Modifier.fillMaxSize().background(colors.bg)) {
        Header(
            book.title,
            vm::back,
            R.drawable.ic_more,
            "Оформление",
            { settings = true },
            colors.light,
        )
        BoxWithConstraints(
            Modifier.weight(1f).fillMaxWidth().clipToBounds(),
            contentAlignment = Alignment.Center,
        ) {
            val limitX = constraints.maxWidth * (scale - 1) / 2
            val limitY = constraints.maxHeight * (scale - 1) / 2
            val bitmap = image
            if (bitmap != null)
                Image(
                    bitmap.asImageBitmap(),
                    "Страница ${s.chapter+1}",
                    Modifier.fillMaxSize().transformable(transform).graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = pan.x.coerceIn(-limitX, limitX)
                        translationY = pan.y.coerceIn(-limitY, limitY)
                    },
                    contentScale = ContentScale.Fit,
                    colorFilter =
                        if (s.local.reader.invertPdf)
                            ColorFilter.colorMatrix(
                                ColorMatrix(
                                    floatArrayOf(
                                        -1f,
                                        0f,
                                        0f,
                                        0f,
                                        255f,
                                        0f,
                                        -1f,
                                        0f,
                                        0f,
                                        255f,
                                        0f,
                                        0f,
                                        -1f,
                                        0f,
                                        255f,
                                        0f,
                                        0f,
                                        0f,
                                        1f,
                                        0f,
                                    )
                                )
                            )
                        else null,
                )
            else
                T(if (error) "Не удалось открыть страницу." else "Загрузка…", 15, false, colors.ink)
        }
        Rule(colors.line)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            IconAction(
                R.drawable.ic_minus,
                "Уменьшить страницу",
                {
                    scale = (scale - .25f).coerceAtLeast(1f)
                    if (scale == 1f) pan = Offset.Zero
                },
                colors.ink,
            )
            T("${(scale*100).toInt()}%", 13, true, colors.ink)
            IconAction(
                R.drawable.ic_plus,
                "Увеличить страницу",
                { scale = (scale + .25f).coerceAtMost(4f) },
                colors.ink,
            )
            ReaderTool(
                if (bookmarked) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark,
                "Закладка",
                colors,
            ) {
                vm.toggleReaderBookmark(Position(s.chapter))
            }
            ReaderTool(R.drawable.ic_book, "Сохранённые", colors) { panel = ReaderPanel.MARKS }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PButton(
                "Назад",
                { vm.pdfPage(-1) },
                Modifier.weight(1f),
                enabled = s.chapter > 0,
                paper = colors.light,
            )
            PButton(
                "${s.chapter+1} / ${book.chapterCount}",
                { panel = ReaderPanel.CONTENTS },
                height = 43,
                secondary = true,
                paper = colors.light,
            )
            PButton(
                if (s.chapter == book.chapterCount - 1) "Прочитано" else "Далее",
                { if (s.chapter == book.chapterCount - 1) vm.finish(book) else vm.pdfPage(1) },
                Modifier.weight(1f),
                paper = colors.light,
            )
        }
    }
    panel?.let { ReaderNavigator(s, vm, it) { panel = null } }
    if (settings) ReaderSettingsDialog(s, vm, false) { settings = false }
}

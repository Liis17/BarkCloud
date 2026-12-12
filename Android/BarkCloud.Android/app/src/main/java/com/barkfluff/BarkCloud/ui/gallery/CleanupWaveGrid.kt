package com.barkfluff.BarkCloud.ui.gallery

import android.animation.ValueAnimator
import android.content.ContentResolver
import android.media.ThumbnailUtils
import android.util.Size
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.barkfluff.BarkCloud.data.gallery.DeviceMedia
import com.barkfluff.BarkCloud.ui.components.MediaThumb
import com.barkfluff.BarkCloud.ui.components.localPreviewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Разлёт 9 частиц плитки (dp), как p1..p9 в макете «C · Волна».
private val particleDx = floatArrayOf(-26f, 8f, 34f, -40f, 12f, 44f, -18f, -6f, 22f)
private val particleDy = floatArrayOf(-260f, -300f, -230f, -290f, -250f, -310f, -220f, -280f, -240f)
private val cssEaseOut = CubicBezierEasing(0f, 0f, 0.58f, 1f)

// После ответа MediaStore оригиналы уже недоступны. На всю волну отводим около 16 МиБ ARGB.
internal suspend fun cleanupPreviews(
    resolver: ContentResolver,
    candidates: List<DeviceMedia>,
): List<ImageBitmap?> = withContext(Dispatchers.IO) {
    if (!ValueAnimator.areAnimatorsEnabled() || candidates.isEmpty()) return@withContext emptyList()
    val side = sqrt(4_194_304.0 / candidates.size).toInt().coerceIn(1, 256)
    val size = Size(side, side)
    candidates.map { item ->
        ensureActive()
        try {
            val thumbnail = resolver.loadThumbnail(item.uri, size, null)
            ThumbnailUtils.extractThumbnail(thumbnail, side, side, ThumbnailUtils.OPTIONS_RECYCLE_INPUT).asImageBitmap()
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}

@Composable
internal fun CleanupGrid(items: List<DeviceMedia>, bottomInset: Dp, modifier: Modifier) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = modifier.testTag("cleanup-grid"),
        contentPadding = PaddingValues(start = 2.dp, end = 2.dp, bottom = bottomInset),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items(items, key = { it.mediaKey }) { item ->
            MediaThumb(
                model = item.localPreviewModel(512),
                isVideo = item.isVideo,
                contentDescription = item.name,
                modifier = Modifier.aspectRatio(1f).clip(RoundedCornerShape(4.dp)),
            )
        }
    }
}

@Composable
internal fun CleanupWaveGrid(
    previews: List<ImageBitmap?>,
    elapsed: Animatable<Float, AnimationVector1D>,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val finished by rememberUpdatedState(onFinished)
    val rows = (previews.size + 2) / 3
    LaunchedEffect(rows) {
        if (rows > 0 && ValueAnimator.areAnimatorsEnabled()) {
            val total = CleanupWave.totalSeconds(rows)
            elapsed.animateTo(total, tween((total * 1000).roundToInt(), easing = LinearEasing))
        }
        finished()
    }
    val placeholder = MaterialTheme.colorScheme.surfaceVariant
    Canvas(modifier.clipToBounds()) {
        val gap = 2.dp.toPx()
        val side = (size.width - 4 * gap) / 3
        if (side <= 0f) return@Canvas
        val pitch = side + gap
        val seconds = elapsed.value
        val offset = CleanupWave.position(seconds, rows) * rows
        // Рисуем только видимые ряды и те, у которых ещё не закончился полёт частиц.
        val first = (CleanupWave.position(seconds - 0.32f, rows) * rows).toInt().minus(1).coerceAtLeast(0)
        val end = ceil(offset + size.height / pitch).toInt().coerceAtMost(rows)
        val tileSize = IntSize(side.roundToInt(), side.roundToInt())
        for (row in first until end) {
            val progress = (seconds - CleanupWave.rowStart(row, rows)) / CleanupWave.rowFlight(row, rows)
            if (progress >= 1f) continue
            val y = (row - offset).coerceAtLeast(0f) * pitch
            for (column in 0..2) {
                val index = row * 3 + column
                if (index >= previews.size) break
                val bitmap = previews[index]
                val x = gap + column * pitch
                inset(x, y, size.width - x - side, size.height - y - side) {
                    when {
                        bitmap == null -> drawRect(placeholder, alpha = 1f - progress.coerceAtLeast(0f))
                        progress < 0f -> drawImage(bitmap, dstSize = tileSize)
                        else -> drawParticles(bitmap, progress)
                    }
                }
            }
        }
    }
}

/** Плитка исчезает, а 9 фрагментов (30% со смещением 35%) улетают вверх, уменьшаясь и затухая. */
private fun DrawScope.drawParticles(bitmap: ImageBitmap, progress: Float) {
    val move = cssEaseOut.transform(progress)
    val alpha = if (progress < 0.7f) 1f else 1f - cssEaseOut.transform((progress - 0.7f) / 0.3f)
    val scale = 1f - 0.6f * move
    val partWidth = size.width * 0.3f
    val partHeight = size.height * 0.3f
    val dstSize = IntSize(
        (partWidth * scale).roundToInt().coerceAtLeast(1),
        (partHeight * scale).roundToInt().coerceAtLeast(1),
    )
    for (particle in 0 until 9) {
        val col = particle % 3
        val row = particle / 3
        val srcX = (col * 0.35f * bitmap.width).roundToInt()
        val srcY = (row * 0.35f * bitmap.height).roundToInt()
        val srcSize = IntSize(
            (bitmap.width * 0.3f).roundToInt().coerceIn(1, (bitmap.width - srcX).coerceAtLeast(1)),
            (bitmap.height * 0.3f).roundToInt().coerceIn(1, (bitmap.height - srcY).coerceAtLeast(1)),
        )
        // Масштаб — относительно центра частицы, как transform-origin в CSS.
        val left = col * 0.35f * size.width + particleDx[particle].dp.toPx() * move + partWidth * (1f - scale) / 2f
        val top = row * 0.35f * size.height + particleDy[particle].dp.toPx() * move + partHeight * (1f - scale) / 2f
        drawImage(
            image = bitmap,
            srcOffset = IntOffset(srcX, srcY),
            srcSize = srcSize,
            dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
            dstSize = dstSize,
            alpha = alpha,
        )
    }
}

package com.barkfluff.BarkCloud.ui.components

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Пак иконок папок `FolderIcons/` (копируется в assets `folder-icons/` при сборке). Штриховые SVG
 * 24×24 на `currentColor` разбираются в [ImageVector]; цвет задаёт `Icon(tint)`.
 */
internal object FolderIconPack {
    private val keyFormat = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
    private val cache = ConcurrentHashMap<String, ImageVector>()
    private val missing = ConcurrentHashMap.newKeySet<String>()

    fun cached(key: String): ImageVector? = cache[key]

    /** Иконка по ключу или null для неизвестного ключа (клиент показывает обычную папку). */
    fun load(context: Context, key: String): ImageVector? {
        cache[key]?.let { return it }
        if (key.length > 64 || !keyFormat.matches(key) || key in missing) return null
        val svg = runCatching { context.assets.open("folder-icons/$key.svg").use { it.readBytes().decodeToString() } }.getOrNull()
        val vector = svg?.let { runCatching { parseFolderIconSvg(key, it) }.getOrNull() }
        if (vector == null) missing += key else cache[key] = vector
        return vector
    }
}

private val elementRegex = Regex("<(path|circle|ellipse|rect|line|polyline|polygon)\\b([^>]*?)/?>")
private val attrRegex = Regex("([a-zA-Z][a-zA-Z0-9-]*)\\s*=\\s*\"([^\"]*)\"")

/** Разбор подмножества SVG пака: path, circle, ellipse, rect, line, polyline, polygon. */
internal fun folderIconPathData(svg: String): List<Pair<String, Boolean>> =
    elementRegex.findAll(svg).mapNotNull { match ->
        val attrs = attrRegex.findAll(match.groupValues[2]).associate { it.groupValues[1] to it.groupValues[2] }
        fun num(name: String, default: Float = 0f) = attrs[name]?.toFloatOrNull() ?: default
        val d = when (match.groupValues[1]) {
            "path" -> attrs["d"]
            "circle" -> ellipsePath(num("cx"), num("cy"), num("r"), num("r"))
            "ellipse" -> ellipsePath(num("cx"), num("cy"), num("rx"), num("ry"))
            "rect" -> {
                val rx = attrs["rx"]?.toFloatOrNull() ?: attrs["ry"]?.toFloatOrNull() ?: 0f
                val ry = attrs["ry"]?.toFloatOrNull() ?: rx
                rectPath(num("x"), num("y"), num("width"), num("height"), rx, ry)
            }
            "line" -> "M${num("x1")} ${num("y1")}L${num("x2")} ${num("y2")}"
            else -> attrs["points"]?.let { points ->
                val values = points.trim().split(Regex("[\\s,]+")).mapNotNull { it.toFloatOrNull() }
                if (values.size < 4) null else buildString {
                    values.chunked(2).forEachIndexed { index, (x, y) -> append(if (index == 0) "M" else "L").append(x).append(' ').append(y) }
                    if (match.groupValues[1] == "polygon") append('Z')
                }
            }
        } ?: return@mapNotNull null
        d to (attrs["fill"] == "currentColor")
    }.toList()

private fun parseFolderIconSvg(key: String, svg: String): ImageVector? {
    val paths = folderIconPathData(svg)
    if (paths.isEmpty()) return null
    val builder = ImageVector.Builder(
        name = "folder-icon-$key",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    )
    paths.forEach { (d, filled) ->
        builder.addPath(
            pathData = PathParser().parsePathString(d).toNodes(),
            fill = if (filled) SolidColor(Color.Black) else null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }
    return builder.build()
}

private fun ellipsePath(cx: Float, cy: Float, rx: Float, ry: Float): String =
    "M${cx - rx} ${cy}a$rx $ry 0 1 0 ${2 * rx} 0a$rx $ry 0 1 0 ${-2 * rx} 0Z"

private fun rectPath(x: Float, y: Float, w: Float, h: Float, rxIn: Float, ryIn: Float): String {
    val rx = rxIn.coerceIn(0f, w / 2)
    val ry = ryIn.coerceIn(0f, h / 2)
    if (rx == 0f || ry == 0f) return "M$x ${y}H${x + w}V${y + h}H${x}Z"
    return "M${x + rx} ${y}H${x + w - rx}A$rx $ry 0 0 1 ${x + w} ${y + ry}V${y + h - ry}" +
        "A$rx $ry 0 0 1 ${x + w - rx} ${y + h}H${x + rx}A$rx $ry 0 0 1 $x ${y + h - ry}" +
        "V${y + ry}A$rx $ry 0 0 1 ${x + rx} ${y}Z"
}

/** Цвет подложки `#RRGGBB` или null. */
internal fun parseFolderColor(hex: String?): Color? {
    val value = hex?.trim()?.removePrefix("#") ?: return null
    if (value.length != 6) return null
    return value.toLongOrNull(16)?.let { Color(0xFF000000 or it) }
}

/** Цвет глифа поверх подложки по контрасту, как в вебе (`foregroundFor`). */
internal fun folderIconForeground(background: Color): Color {
    val luminance = background.luminance()
    return if ((luminance + 0.05f) / 0.05f >= 1.05f / (luminance + 0.05f)) Color(0xFF1A1110) else Color.White
}

/** Иконка пака по ключу; пока грузится или ключ неизвестен — null. */
@Composable
internal fun rememberFolderIcon(iconKey: String?): ImageVector? {
    val context = LocalContext.current
    val key = iconKey?.takeIf { it.isNotBlank() }
    val icon by produceState(key?.let(FolderIconPack::cached), key) {
        if (key != null && value == null) value = withContext(Dispatchers.IO) { FolderIconPack.load(context, key) }
    }
    return icon
}

/** Цвет глифа и текста на плитке папки с подложкой [iconColor]. */
@Composable
internal fun folderTileContentColor(iconColor: String?): Color =
    parseFolderColor(iconColor)?.let(::folderIconForeground) ?: MaterialTheme.colorScheme.onPrimaryContainer

/**
 * Плитка папки: иконка из пака на выбранной в вебе подложке или стандартная папка в цветах темы.
 * Неизвестный ключ показывает [fallback]. [glyphOffset] сдвигает глиф по вертикали (место под подпись).
 */
@Composable
internal fun FolderTile(
    iconKey: String?,
    iconColor: String?,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    glyphSize: Dp = 22.dp,
    fallback: ImageVector = Icons.Outlined.Folder,
    glyphOffset: Dp = 0.dp,
) {
    val icon = rememberFolderIcon(iconKey)
    val container = parseFolderColor(iconColor) ?: MaterialTheme.colorScheme.primaryContainer
    Box(
        modifier.size(size).clip(MaterialTheme.shapes.medium).background(container),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon ?: fallback,
            contentDescription = null,
            tint = folderTileContentColor(iconColor),
            modifier = Modifier.offset(y = glyphOffset).size(glyphSize),
        )
    }
}

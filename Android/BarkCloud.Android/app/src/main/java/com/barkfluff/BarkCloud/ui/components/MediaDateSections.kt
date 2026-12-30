package com.barkfluff.BarkCloud.ui.components

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class MediaDateSection<T>(val title: String, val items: List<T>)

fun <T> mediaDateSections(
    items: List<T>,
    zone: ZoneId = ZoneId.systemDefault(),
    descending: Boolean = true,
    timestampMillis: (T) -> Long,
): List<MediaDateSection<T>> {
    val today = LocalDate.now()
    val formatter = DateTimeFormatter.ofPattern("d MMMM", Locale.getDefault())
    val otherYearFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.getDefault())
    return items.groupBy { item ->
        Instant.ofEpochMilli(timestampMillis(item)).atZone(zone).toLocalDate()
    }.toSortedMap(if (descending) compareByDescending { it } else compareBy { it }).map { (date, grouped) ->
        val title = when (date) {
            today -> "Сегодня"
            today.minusDays(1) -> "Вчера"
            else -> date.format(if (date.year == today.year) formatter else otherYearFormatter)
        }
        MediaDateSection(title, grouped)
    }
}

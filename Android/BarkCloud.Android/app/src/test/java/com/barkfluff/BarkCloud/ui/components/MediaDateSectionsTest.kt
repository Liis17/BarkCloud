package com.barkfluff.BarkCloud.ui.components

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaDateSectionsTest {
    private val items = listOf("2023-02-03T12:00:00Z", "2020-05-06T00:10:00Z", "2020-05-06T23:30:00Z")
        .map { Instant.parse(it).toEpochMilli() }

    @Test fun `days follow the sort direction and keep the shooting day`() {
        val ascending = mediaDateSections(items, ZoneOffset.UTC, descending = false) { it }
        assertEquals(listOf(2, 1), ascending.map { it.items.size })
        assertTrue(ascending.first().title.contains("2020"))
        assertEquals(listOf(1, 2), mediaDateSections(items, ZoneOffset.UTC) { it }.map { it.items.size })
    }
}

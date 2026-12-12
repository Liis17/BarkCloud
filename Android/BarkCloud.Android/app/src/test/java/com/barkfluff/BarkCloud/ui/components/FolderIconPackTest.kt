package com.barkfluff.BarkCloud.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FolderIconPackTest {
    @Test
    fun shapesBecomePaths() {
        val svg = """<svg viewBox="0 0 24 24"><circle cx="12" cy="16" r="1"/><rect x="3" y="10" width="18" height="12" rx="2"/>""" +
            """<line x1="1" y1="2" x2="3" y2="4"/><polyline points="1 2 3 4"/><circle cx="7.5" cy="7.5" r=".5" fill="currentColor" /></svg>"""

        val paths = folderIconPathData(svg)

        assertEquals(5, paths.size)
        assertEquals("M11.0 16.0a1.0 1.0 0 1 0 2.0 0a1.0 1.0 0 1 0 -2.0 0Z", paths[0].first)
        assertTrue(paths[1].first.startsWith("M5.0 10.0H19.0A2.0 2.0 0 0 1 21.0 12.0"))
        assertEquals("M1.0 2.0L3.0 4.0", paths[2].first)
        assertEquals("M1.0 2.0L3.0 4.0", paths[3].first)
        assertEquals(listOf(false, false, false, false, true), paths.map { it.second })
    }

    /** Каждая иконка пака должна давать столько контуров, сколько в ней фигур: иначе часть рисунка пропадёт. */
    @Test
    fun everyPackIconIsFullyParsed() {
        val dir = File("../../../FolderIcons/svg")
        val files = dir.listFiles { file -> file.extension == "svg" }.orEmpty()
        assertTrue("pack not found at ${dir.absolutePath}", files.isNotEmpty())
        val shape = Regex("<(path|circle|ellipse|rect|line|polyline|polygon)\\b")
        val anyElement = Regex("<([a-z]+)\\b")
        files.forEach { file ->
            val svg = file.readText()
            val elements = anyElement.findAll(svg).map { it.groupValues[1] }.filter { it != "svg" }.toList()
            assertEquals("unsupported element in ${file.name}: $elements", elements.size, shape.findAll(svg).count())
            assertEquals(file.name, elements.size, folderIconPathData(svg).size)
        }
    }

    @Test
    fun foregroundFollowsContrast() {
        assertEquals(androidx.compose.ui.graphics.Color.White, folderIconForeground(parseFolderColor("#202020")!!))
        assertEquals(androidx.compose.ui.graphics.Color(0xFF1A1110), folderIconForeground(parseFolderColor("#FFE0B2")!!))
        assertEquals(null, parseFolderColor("red"))
    }
}

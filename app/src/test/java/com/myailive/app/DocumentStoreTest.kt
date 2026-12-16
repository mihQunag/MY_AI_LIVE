package com.myailive.app

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentStoreTest {

    @Test
    fun extractDocxText_readsVietnameseParagraphsTabsAndBreaks() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p>
                  <w:r><w:t>Câu 1:</w:t><w:tab/><w:t>Thủ đô Việt Nam là Hà Nội</w:t></w:r>
                </w:p>
                <w:p>
                  <w:r><w:t>Dòng 1</w:t><w:br/><w:t>Dòng 2</w:t></w:r>
                </w:p>
              </w:body>
            </w:document>
        """.trimIndent()

        val zipOut = ByteArrayOutputStream()
        ZipOutputStream(zipOut).use { zos ->
            zos.putNextEntry(ZipEntry("word/document.xml"))
            zos.write(xml.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val extracted = DocumentStore.extractDocxText(ByteArrayInputStream(zipOut.toByteArray()))
        assertEquals("Câu 1:\tThủ đô Việt Nam là Hà Nội\nDòng 1\nDòng 2", extracted)
    }

    @Test
    fun formatSize_formatsBytesKbAndMb() {
        assertEquals("512 B", DocumentStore.formatSize(512))
        assertEquals("24 KB", DocumentStore.formatSize(24 * 1024))
        assertEquals("1.5 MB", DocumentStore.formatSize((1.5 * 1024 * 1024).toLong()))
    }
}

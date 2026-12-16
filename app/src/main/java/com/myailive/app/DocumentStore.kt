package com.myailive.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

class DocumentStore(private val context: Context) {

    data class RefDoc(
        val id: String,
        val name: String,
        val mimeType: String,
        val sizeBytes: Long,
        val isText: Boolean
    )

    private val docsDir: File by lazy {
        File(context.applicationContext.filesDir, "ref_docs").apply { mkdirs() }
    }
    private val indexFile: File by lazy { File(docsDir, "index.json") }

    fun listDocs(): List<RefDoc> {
        if (!indexFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(indexFile.readText(Charsets.UTF_8))
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val doc = RefDoc(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        mimeType = o.getString("mimeType"),
                        sizeBytes = o.getLong("sizeBytes"),
                        isText = o.getBoolean("isText")
                    )
                    if (docFile(doc.id).exists()) add(doc)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun importUri(uri: Uri): Result<RefDoc> {
        val resolver = context.applicationContext.contentResolver
        val name = queryDisplayName(uri) ?: "tai_lieu_${System.currentTimeMillis()}"
        val rawMime = resolver.getType(uri).orEmpty()
        val lowerName = name.lowercase()

        val isDocx = rawMime == MIME_DOCX || lowerName.endsWith(".docx")
        val isTextFile = rawMime.startsWith("text/") ||
            rawMime == "application/json" ||
            lowerName.endsWith(".txt") ||
            lowerName.endsWith(".md") ||
            lowerName.endsWith(".csv") ||
            lowerName.endsWith(".json")
        val isPdf = rawMime == "application/pdf" || lowerName.endsWith(".pdf")
        val isImage = rawMime in SUPPORTED_IMAGE_MIMES ||
            lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") ||
            lowerName.endsWith(".png") || lowerName.endsWith(".webp")

        if (!isDocx && !isTextFile && !isPdf && !isImage) {
            return Result.failure(IllegalArgumentException("Chỉ hỗ trợ PDF, DOCX, TXT/MD/CSV và ảnh JPG/PNG"))
        }

        val currentDocs = listDocs().toMutableList()
        val existingBytes = currentDocs.sumOf { it.sizeBytes }
        val id = UUID.randomUUID().toString()
        val targetFile = docFile(id)

        return try {
            val doc: RefDoc = when {
                isDocx -> {
                    val extracted = resolver.openInputStream(uri)?.use { extractDocxText(it) }
                        ?: return Result.failure(IllegalArgumentException("Không đọc được file Word"))
                    if (extracted.isBlank()) {
                        return Result.failure(IllegalArgumentException("File Word không có nội dung chữ"))
                    }
                    val trimmed = extracted.take(MAX_TEXT_CHARS)
                    val bytes = trimmed.toByteArray(Charsets.UTF_8)
                    ensureWithinLimit(existingBytes, bytes.size.toLong())
                    targetFile.writeBytes(bytes)
                    RefDoc(id, name, "text/plain", bytes.size.toLong(), isText = true)
                }

                isTextFile -> {
                    val text = resolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                        val buf = CharArray(MAX_TEXT_CHARS)
                        val count = reader.read(buf)
                        if (count > 0) String(buf, 0, count) else ""
                    } ?: return Result.failure(IllegalArgumentException("Không đọc được file văn bản"))
                    if (text.isBlank()) {
                        return Result.failure(IllegalArgumentException("File văn bản đang trống"))
                    }
                    val bytes = text.toByteArray(Charsets.UTF_8)
                    ensureWithinLimit(existingBytes, bytes.size.toLong())
                    targetFile.writeBytes(bytes)
                    RefDoc(id, name, "text/plain", bytes.size.toLong(), isText = true)
                }

                else -> {
                    // shortcut: sends PDF/image inline (capped at 10MB total) instead of Gemini Files API; upgrade if >10MB PDFs are needed
                    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: return Result.failure(IllegalArgumentException("Không đọc được file"))
                    if (bytes.isEmpty()) {
                        return Result.failure(IllegalArgumentException("File đang trống"))
                    }
                    ensureWithinLimit(existingBytes, bytes.size.toLong())
                    val finalMime = when {
                        isPdf -> "application/pdf"
                        rawMime in SUPPORTED_IMAGE_MIMES -> rawMime
                        lowerName.endsWith(".png") -> "image/png"
                        lowerName.endsWith(".webp") -> "image/webp"
                        else -> "image/jpeg"
                    }
                    targetFile.writeBytes(bytes)
                    RefDoc(id, name, finalMime, bytes.size.toLong(), isText = false)
                }
            }

            currentDocs.add(doc)
            saveIndex(currentDocs)
            Result.success(doc)
        } catch (e: Exception) {
            targetFile.delete()
            Result.failure(e)
        }
    }

    fun removeDoc(id: String) {
        docFile(id).delete()
        val updated = listDocs().filterNot { it.id == id }
        saveIndex(updated)
    }

    fun clearAll() {
        listDocs().forEach { docFile(it.id).delete() }
        saveIndex(emptyList())
    }

    fun loadAttachments(referenceNotes: String): List<GeminiClient.Attachment> {
        val result = mutableListOf<GeminiClient.Attachment>()
        if (referenceNotes.isNotBlank()) {
            result.add(GeminiClient.Attachment.Text("Ghi chú tham khảo", referenceNotes.take(MAX_TEXT_CHARS)))
        }
        for (doc in listDocs()) {
            val file = docFile(doc.id)
            if (!file.exists()) continue
            if (doc.isText) {
                val content = file.readText(Charsets.UTF_8)
                if (content.isNotBlank()) {
                    result.add(GeminiClient.Attachment.Text(doc.name, content))
                }
            } else {
                val base64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                result.add(GeminiClient.Attachment.InlineFile(doc.name, doc.mimeType, base64))
            }
        }
        return result
    }

    private fun ensureWithinLimit(existingBytes: Long, newBytes: Long) {
        if (existingBytes + newBytes > MAX_TOTAL_BYTES) {
            throw IllegalArgumentException("Tổng dung lượng tài liệu vượt giới hạn 10 MB")
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.applicationContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun docFile(id: String): File = File(docsDir, "$id.dat")

    private fun saveIndex(docs: List<RefDoc>) {
        val arr = JSONArray()
        for (d in docs) {
            arr.put(
                JSONObject()
                    .put("id", d.id)
                    .put("name", d.name)
                    .put("mimeType", d.mimeType)
                    .put("sizeBytes", d.sizeBytes)
                    .put("isText", d.isText)
            )
        }
        indexFile.writeText(arr.toString(), Charsets.UTF_8)
    }

    companion object {
        private const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        private val SUPPORTED_IMAGE_MIMES = setOf("image/jpeg", "image/png", "image/webp")
        private const val MAX_TOTAL_BYTES = 10L * 1024L * 1024L
        private const val MAX_TEXT_CHARS = 120_000

        internal fun extractDocxText(docxStream: InputStream): String {
            ZipInputStream(docxStream).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (entry.name == "word/document.xml") {
                        return parseWordDocumentXml(zip)
                    }
                    entry = zip.nextEntry
                }
            }
            return ""
        }

        internal fun parseWordDocumentXml(xmlStream: InputStream): String {
            val sb = StringBuilder()
            val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
            factory.newSAXParser().parse(
                xmlStream,
                object : DefaultHandler() {
                    private var inText = false

                    override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                        val name = localName?.ifEmpty { qName } ?: qName
                        when (name) {
                            "t" -> inText = true
                            "tab" -> sb.append('\t')
                            "br" -> sb.append('\n')
                        }
                    }

                    override fun characters(ch: CharArray, start: Int, length: Int) {
                        if (inText) sb.append(ch, start, length)
                    }

                    override fun endElement(uri: String?, localName: String?, qName: String?) {
                        val name = localName?.ifEmpty { qName } ?: qName
                        when (name) {
                            "t" -> inText = false
                            "p" -> if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
                        }
                    }
                }
            )
            return sb.toString().trim()
        }

        fun formatSize(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }
}

package com.abhinavxt.newsforge.core.export

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Just enough of Excel's file format to write a table and to read a fund house's holdings sheet. */
object Xlsx {

    private const val MAX_BYTES = 40 * 1024 * 1024

    /** One sheet; numbers stay numbers, everything else is text. */
    fun write(sheet: String, rows: List<List<Any?>>): ByteArray {
        val body = rows.mapIndexed { r, row ->
            "<row r=\"${r + 1}\">" + row.mapIndexed { c, v ->
                val ref = "${column(c)}${r + 1}"
                when (v) {
                    null -> ""
                    is Number -> "<c r=\"$ref\"><v>$v</v></c>"
                    // Inline text, so a cell that starts with "=" is shown and never run.
                    else -> "<c r=\"$ref\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${escape(v.toString())}</t></is></c>"
                }
            }.joinToString("") + "</row>"
        }.joinToString("")
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>$xml".toByteArray())
                zip.closeEntry()
            }
            val types = "application/vnd.openxmlformats-officedocument.spreadsheetml"
            val rels = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
            put("[Content_Types].xml", "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"$types.sheet.main+xml\"/><Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"$types.worksheet+xml\"/></Types>")
            put("_rels/.rels", "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"$rels/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>")
            put("xl/workbook.xml", "<workbook xmlns=\"$MAIN\" xmlns:r=\"$rels\"><sheets><sheet name=\"${escape(sheet.take(31))}\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>")
            put("xl/_rels/workbook.xml.rels", "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"$rels/worksheet\" Target=\"worksheets/sheet1.xml\"/></Relationships>")
            put("xl/worksheets/sheet1.xml", "<worksheet xmlns=\"$MAIN\"><sheetData>$body</sheetData></worksheet>")
        }
        return out.toByteArray()
    }

    /** Every sheet by name, as rows of cell text. Null when it is not an .xlsx. */
    fun read(bytes: ByteArray): Map<String, List<List<String>>>? {
        if (bytes.size < 4 || bytes[0] != 'P'.code.toByte() || bytes[1] != 'K'.code.toByte()) return null
        val parts = HashMap<String, Document>()
        var room = MAX_BYTES
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.name.startsWith("xl/") || !(entry.name.endsWith(".xml") || entry.name.endsWith(".rels")) || "theme" in entry.name || "styles" in entry.name) continue
                // Read with a ceiling: a small zip can unpack to more than the phone's memory.
                val data = zip.readAtMost(room + 1)
                room -= data.size
                if (room < 0) return null
                parts[entry.name] = Jsoup.parse(data.toString(Charsets.UTF_8), "", Parser.xmlParser())
            }
        }
        val shared = parts["xl/sharedStrings.xml"]?.getElementsByTag("si")?.map { si -> si.getElementsByTag("t").joinToString("") { it.wholeText() } }.orEmpty()
        val targets = parts["xl/_rels/workbook.xml.rels"]?.getElementsByTag("Relationship")?.associate { it.attr("Id") to it.attr("Target").removePrefix("/xl/") }.orEmpty()
        return parts["xl/workbook.xml"]?.getElementsByTag("sheet")?.mapNotNull { s ->
            val sheet = parts["xl/${targets[s.attr("r:id")] ?: return@mapNotNull null}"] ?: return@mapNotNull null
            s.attr("name") to sheet.getElementsByTag("row").map { row ->
                val cells = ArrayList<String>()
                for (c in row.getElementsByTag("c")) {
                    val at = index(c.attr("r")) ?: cells.size
                    if (at > 200) continue
                    while (cells.size <= at) cells += ""
                    val v = c.getElementsByTag("v").firstOrNull()?.text().orEmpty()
                    cells[at] = when (c.attr("t")) {
                        "s" -> v.toIntOrNull()?.let(shared::getOrNull).orEmpty()
                        "inlineStr" -> c.getElementsByTag("t").joinToString("") { it.wholeText() }
                        else -> v
                    }
                }
                cells
            }
        }?.toMap()
    }

    private const val MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"

    private fun column(i: Int): String = if (i < 26) ('A' + i).toString() else column(i / 26 - 1) + ('A' + i % 26)

    private fun index(ref: String): Int? = ref.takeWhile { it in 'A'..'Z' }.takeIf { it.isNotEmpty() }?.fold(0) { n, ch -> n * 26 + (ch - 'A' + 1) }?.minus(1)

    // Control characters are not allowed in XML at all, and Excel refuses the whole file.
    private fun escape(s: String) = s.filter { it >= ' ' || it == '\n' || it == '\t' }.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}

/** InputStream.readNBytes, which Android has only from 13. */
fun java.io.InputStream.readAtMost(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (out.size() < limit) {
        val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

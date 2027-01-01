package com.abhinavxt.newsforge.data

import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaRequestDocumentBlock
import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.Base64

/** A request with a file's base64 between two halves, encoded as it is sent, so it is never whole in memory. */
internal class FileInJson(
    private val before: String,
    private val file: File,
    private val after: String,
    private val type: MediaType,
) : RequestBody() {
    override fun contentType() = type

    override fun contentLength(): Long =
        before.toByteArray().size + (file.length() + 2) / 3 * 4 + after.toByteArray().size

    override fun writeTo(sink: BufferedSink) {
        sink.writeUtf8(before)
        // Closing the encoder writes the last characters; the sink must stay open.
        val open = object : FilterOutputStream(sink.outputStream()) {
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun close() = flush()
        }
        Base64.getEncoder().wrap(open).use { encoder -> file.inputStream().use { it.copyTo(encoder) } }
        sink.writeUtf8(after)
    }
}

/**
 * [file] as base64, for the SDK, which takes a document only as a string. It is encoded as it is read, so that the
 * encoded bytes and the string are the only two copies.
 */
internal fun base64Of(file: File): String {
    val encoded = ByteArray(Math.toIntExact((file.length() + 2) / 3 * 4))
    var at = 0
    val into = object : OutputStream() {
        override fun write(b: Int) {
            encoded[at++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            b.copyInto(encoded, at, off, off + len)
            at += len
        }
    }
    Base64.getEncoder().wrap(into).use { encoder -> file.inputStream().use { it.copyTo(encoder) } }
    return String(encoded, 0, at, Charsets.ISO_8859_1)
}

/** The first question for Claude: the PDF, kept cached for the follow-ups, then the words. */
internal fun claudeDocumentQuestion(base64: String, question: String): List<BetaContentBlockParam> = listOf(
    BetaContentBlockParam.ofDocument(
        BetaRequestDocumentBlock.builder().base64Source(base64).cacheControl(BetaCacheControlEphemeral.builder().build()).build(),
    ),
    BetaContentBlockParam.ofText(question),
)

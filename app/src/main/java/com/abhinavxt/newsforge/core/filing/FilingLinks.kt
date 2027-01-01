package com.abhinavxt.newsforge.core.filing

/** What a link leads to, judged by its address alone, which is free. */
enum class LinkKind {
    /** A PDF the app draws itself. */
    PDF,

    /** Some other file, for the browser. */
    FILE,

    /** Anything else: taken to be a page. */
    PAGE,
}

object FilingLinks {

    /** Links that hide their type behind a script address are caught later by what the server answers. */
    fun kind(url: String): LinkKind {
        val extension = path(url).substringAfterLast('/').substringAfterLast('.', "").lowercase()
        return when {
            extension == "pdf" && isSecure(url) -> LinkKind.PDF
            extension in FILE_EXTENSIONS -> LinkKind.FILE
            else -> LinkKind.PAGE
        }
    }

    fun isWeb(url: String): Boolean = url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)

    /** The app allows no cleartext, so only these can be fetched by it; http is the browser's. */
    fun isSecure(url: String): Boolean = url.startsWith("https://", ignoreCase = true)

    /** Whether BSE serves [url]. */
    fun isBse(url: String): Boolean = under(url, "bseindia.com")

    private fun under(url: String, domain: String): Boolean = host(url).let { it == domain || it.endsWith(".$domain") }

    /** Whether the exchange serves [url], which then wants its session. */
    fun isNse(url: String): Boolean = NSE_DOMAINS.any { under(url, it) }

    fun host(url: String): String =
        url.substringAfter("://", "").takeWhile { it !in "/?#\\" }.substringAfterLast('@').substringBefore(':').lowercase()

    private fun path(url: String): String {
        val bare = url.substringBefore('#').substringBefore('?')
        // The host is not part of the path: "https://example.zip" is a site.
        return if ("://" in bare) bare.substringAfter("://").substringAfter('/', "") else bare
    }

    private val NSE_DOMAINS = listOf("nseindia.com", "nseindia.in")

    private val FILE_EXTENSIONS = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "csv", "ppt", "pptx", "odt", "ods", "odp",
        "rtf", "txt", "xml", "json", "zip", "rar", "7z", "gz",
        "jpg", "jpeg", "png", "gif", "webp", "svg",
        "mp3", "m4a", "wav", "mp4", "m4v", "mov", "webm",
    )
}

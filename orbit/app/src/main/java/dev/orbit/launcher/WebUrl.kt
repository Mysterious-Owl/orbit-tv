package dev.orbit.launcher

/** Which addresses Orbit Browser may load. No Android code. */
object WebUrl {
    private val WEB = Regex("https?://[^/\\\\?#\\s]+([/?#].*)?", RegexOption.IGNORE_CASE)

    /** Only web pages: no javascript:, file:, content:, data: or app links, whoever asks. */
    fun ok(url: String?): Boolean = url != null && url.none { it.isISOControl() } && WEB.matches(url)

    /** youtube.com and the sites under it, not "notyoutube.com". */
    fun isYouTube(host: String?): Boolean = host != null && host.lowercase().let { it == "youtube.com" || it.endsWith(".youtube.com") }

    /** Where an app link ("intent:") in a page may take the browser instead: a web page, and only for the page itself, not a frame in it. */
    fun fallback(mainFrame: Boolean, url: String?): String? = url?.takeIf { mainFrame && ok(it) }
}

package ch.dri56.vault.ui.share

/** 共有された文字の見せ方。[link] なら題と URL、違えば文の頭と続き */
internal data class SharedText(val link: Boolean, val title: String, val detail: String?)

private val URL = Regex("""https?://\S+""")

/** ブラウザの共有（題と URL が1つ）なら、題と、https:// を除いた URL に分ける。ほかは文のまま、1行目と続きに分ける */
internal fun sharedText(text: String): SharedText {
    val urls = URL.findAll(text).toList()
    val rest = URL.replace(text, "").trim()
    if (urls.size == 1 && rest.lines().size == 1 && rest.length <= 120) {
        val url = urls.single().value.substringAfter("://").removeSuffix("/")
        return if (rest.isEmpty()) SharedText(true, url.substringBefore('/'), url) else SharedText(true, rest, url)
    }
    val lines = text.trim().lines().filter { it.isNotBlank() }
    // 後ろのほうは画面に出ないので、長い文は切っておく
    return SharedText(false, lines.firstOrNull().orEmpty().take(200), lines.drop(1).joinToString("\n").take(400).ifBlank { null })
}

/** ファイルの種類の名前 */
internal fun kindLabel(name: String, mime: String): String = when {
    mime.startsWith("image/") -> "画像"
    mime.startsWith("audio/") -> "音声"
    mime.startsWith("video/") -> "動画"
    mime == "application/pdf" || name.endsWith(".pdf", ignoreCase = true) -> "PDF"
    else -> "ファイル"
}

/** Obsidian Sync Standard の1ファイルの上限（https://obsidian.md/help/sync/plans） */
internal const val SYNC_FILE_LIMIT = 5 * 1024 * 1024

/** 資料として置く前に確かめるか: PDF 以外で Sync の1ファイルの上限を超えるもの（PDF は Sync にも Vault の git にも乗らない） */
internal fun needsSizeWarning(name: String, mime: String, size: Int): Boolean =
    size > SYNC_FILE_LIMIT && mime != "application/pdf" && !name.lowercase().endsWith(".pdf")

internal fun sizeLabel(bytes: Int): String = when {
    bytes >= 1024 * 1024 -> (bytes.toLong() * 10 / 1024 / 1024).let { "${it / 10}.${it % 10}MB" }
    bytes >= 1024 -> "${bytes / 1024}KB"
    else -> "${bytes}B"
}

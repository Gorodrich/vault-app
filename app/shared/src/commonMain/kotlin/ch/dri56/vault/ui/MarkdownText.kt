package ch.dri56.vault.ui

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.dri56.vault.ui.theme.accentText
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownTable
import com.mikepenz.markdown.compose.elements.MarkdownTableHeader
import com.mikepenz.markdown.compose.elements.MarkdownTableRow
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.markdownDimens
import com.mikepenz.markdown.model.rememberMarkdownState

/**
 * Claude が書いた文を Markdown として出す（太字・見出し・箇条書き・コード・表）。相談の返事と、朝の要約の「## 自動」欄で使う。
 * 読み直しで文が変わっても、前の表示を残したまま読み直す（retainState）。選んで写せるように SelectionContainer で包む。
 *
 * スマホの幅に合わせて既定を変える（multiplatform-markdown-renderer 0.46.0）:
 * - 見出しは既定の display 系だと大きすぎるので title 系にする
 * - 表の幅は「列数 × tableCellWidth」が画面より広いと横スクロール、狭ければ画面幅を等分する。
 *   80dp にして4列までは画面に収め、セルは1行で「…」にせず折り返す。余白も 16dp から 8dp に詰める
 */
@Composable
fun MarkdownText(text: String) {
    // immediate: その場で解析する。後から高さが変わると、会話を開いたときに末尾へ動かせない
    val state = rememberMarkdownState(text, retainState = true, immediate = true)
    val t = MaterialTheme.typography
    val typography = markdownTypography(
        h1 = t.titleLarge,
        h2 = t.titleMedium,
        h3 = t.titleMedium,
        h4 = t.titleMedium,
        h5 = t.titleMedium,
        h6 = t.titleMedium,
        text = t.bodyLarge,
        paragraph = t.bodyLarge,
        ordered = t.bodyLarge,
        bullet = t.bodyLarge,
        list = t.bodyLarge,
        table = t.bodyMedium,
        // 既定は bodyLarge の太字で、リンクだけ字が大きくなる。大きさは周りの文に合わせる
        textLink = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.accentText, textDecoration = TextDecoration.Underline)),
    )
    val dimens = markdownDimens(tableCellWidth = 80.dp, tableCellPadding = 8.dp)
    val components = markdownComponents(
        table = { m ->
            MarkdownTable(
                content = m.content,
                node = m.node,
                style = m.typography.table,
                headerBlock = { content, header, tableWidth, style ->
                    MarkdownTableHeader(content, header, tableWidth, style, maxLines = Int.MAX_VALUE, overflow = TextOverflow.Clip)
                },
                rowBlock = { content, row, tableWidth, style ->
                    MarkdownTableRow(content, row, tableWidth, style, maxLines = Int.MAX_VALUE, overflow = TextOverflow.Clip)
                },
            )
        },
    )
    SelectionContainer {
        Markdown(state, typography = typography, dimens = dimens, components = components)
    }
}

private val htmlComment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)

/** 日次ノートの欄から、テンプレートの説明のコメント（<!-- … -->）を除いた本文。コメントだけの欄は空になる */
internal fun noteBody(section: String): String = section.replace(htmlComment, "").trim()

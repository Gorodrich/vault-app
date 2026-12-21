package ch.dri56.vault.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.api.ChatView
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownTable
import com.mikepenz.markdown.compose.elements.MarkdownTableHeader
import com.mikepenz.markdown.compose.elements.MarkdownTableRow
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.markdownDimens
import com.mikepenz.markdown.model.rememberMarkdownState

/** 相談タブ: 会話の一覧（要件 2節の相談タブ）。右下の＋でタスクなしの会話を始める */
@Composable
fun ChatListScreen(container: AppContainer, onOpenChat: (String) -> Unit, onNewChat: () -> Unit) {
    val vm = viewModel { ChatListViewModel(container.api) }
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        onPauseOrDispose { }
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("相談", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = vm::refresh) { Text("再読み込み") }
            }
            vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val chats = vm.chats
            when {
                chats == null -> if (vm.error == null) Text("読み込み中…")
                chats.isEmpty() -> Text("まだ会話がない。右下の＋で始める", color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(chats, key = { it.id }) { c ->
                        ChatRow(c, onClick = { onOpenChat(c.id) })
                        HorizontalDivider()
                    }
                }
            }
        }
        FloatingActionButton(onClick = onNewChat, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
            Text("＋", style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable
private fun ChatRow(c: ChatView, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp)) {
        Text(c.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val marks = buildList {
            add(shortTime(c.updatedAt))
            c.taskId?.let { add("🆔 $it") }
            c.project?.let { add("📁 $it") }
            when {
                c.running -> add("返事を作っています…")
                c.status == "error" -> add("⚠ 失敗")
                c.status == "interrupted" -> add("⚠ 途中で終わった")
                c.status == "stopped" -> add("止めた")
            }
        }
        Text(marks.joinToString("  "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** チャット（1つの会話）。chatId が null なら新しい会話（taskId があればタスクから始めた相談） */
@Composable
fun ChatScreen(container: AppContainer, chatId: String?, taskId: String?, fromShare: Boolean, onBack: () -> Unit) {
    val vm = viewModel {
        // 共有から来たときは、受け取ったものをここで引き取る（共有の受け口には残さない）
        val share = if (fromShare) container.pendingShare.value.also { container.pendingShare.value = null } else null
        ChatViewModel(container.api, chatId, taskId, share)
    }
    val pick = container.filePicker.rememberLauncher { file, err ->
        if (file != null) vm.attach(file) else if (err != null) vm.reportError(err)
    }
    LifecycleResumeEffect(Unit) {
        vm.resume()
        onPauseOrDispose { }
    }
    val items = remember(vm.events.size) { chatItems(vm.events.toList()) }
    val listState = rememberLazyListState()
    val running = vm.running
    LaunchedEffect(items.size, running) {
        val last = items.size + (if (running) 1 else 0) - 1
        if (last >= 0) listState.animateScrollToItem(last)
    }
    val uri = LocalUriHandler.current
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← 戻る") }
            Text(
                vm.chat?.title ?: if (vm.taskMode) "タスクの相談" else "新しい相談",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (running) TextButton(onClick = vm::stop) { Text("止める", color = MaterialTheme.colorScheme.error) }
            if (vm.canContinueInClaude) TextButton(onClick = { vm.continueInClaude(uri::openUri) }) { Text("Claude で続ける") }
        }
        vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(items, key = { it.key }) { ChatItemView(it) }
            if (running) item(key = "running") {
                Text("返事を作っています…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        RemoteBar(vm.remoteUrl, vm.remoteBusy, onOpen = uri::openUri, onBack = vm::backToApp)
        if (vm.attachments.isNotEmpty() || vm.uploading) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                vm.attachments.forEach { a ->
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(8.dp)) {
                        Text(
                            "📎 ${a.name}  ✕",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable { vm.removeAttachment(a) }.padding(horizontal = 8.dp, vertical = 4.dp).widthIn(max = 200.dp),
                        )
                    }
                }
                if (vm.uploading) Text("添付を置いています…", style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Bottom) {
            TextButton(onClick = pick, enabled = !vm.uploading) { Text("📎") }
            OutlinedTextField(
                value = vm.input,
                onValueChange = { vm.input = it },
                placeholder = {
                    Text(
                        when {
                            vm.remoteUrl != null -> "Claude アプリで続けている間は送れない"
                            running -> "返事が終わってから送れる"
                            else -> "相談すること"
                        },
                    )
                },
                maxLines = 6,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = vm::send,
                enabled = vm.canSend,
                modifier = Modifier.padding(start = 8.dp),
            ) { Text(if (vm.sending) "送信中" else "送る") }
        }
    }
}

/**
 * Claude アプリで続けている間の帯: 開き直す・アプリに戻す。続けている間はここから送れない。
 * 最後の動きから1時間で常時稼働機が自分で終える（そのときは、画面に戻ったときに帯が消える）
 */
@Composable
private fun RemoteBar(url: String?, busy: Boolean, onOpen: (String) -> Unit, onBack: () -> Unit) {
    if (url == null && !busy) return
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    ) {
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    url == null -> "常時稼働機で用意しています…"
                    else -> "Claude アプリで続けています"
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            if (url != null) {
                TextButton(onClick = { onOpen(url) }, enabled = !busy) { Text("開く") }
                TextButton(onClick = onBack, enabled = !busy) { Text("アプリに戻す") }
            }
        }
    }
}

@Composable
private fun ChatItemView(item: ChatItem) {
    when (item) {
        is ChatItem.Mine -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.widthIn(max = 320.dp),
            ) {
                SelectionContainer { Text(item.text, modifier = Modifier.padding(10.dp)) }
            }
        }
        is ChatItem.Reply -> ReplyView(item.text)
        is ChatItem.Tool -> ToolView(item)
        is ChatItem.Note -> Text(
            item.text,
            style = MaterialTheme.typography.labelMedium,
            color = if (item.warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Claude の本文を Markdown として出す（太字・見出し・箇条書き・コード・表）。
 * 読み直しで文が変わっても、前の表示を残したまま読み直す（retainState）。選んで写せるように SelectionContainer で包む。
 *
 * スマホの幅に合わせて既定を変える（multiplatform-markdown-renderer 0.46.0）:
 * - 見出しは既定の display 系だと大きすぎるので title 系にする
 * - 表の幅は「列数 × tableCellWidth」が画面より広いと横スクロール、狭ければ画面幅を等分する。
 *   80dp にして4列までは画面に収め、セルは1行で「…」にせず折り返す。余白も 16dp から 8dp に詰める
 */
@Composable
private fun ReplyView(text: String) {
    val state = rememberMarkdownState(text, retainState = true)
    val t = MaterialTheme.typography
    val typography = markdownTypography(
        h1 = t.titleLarge,
        h2 = t.titleMedium,
        h3 = t.titleSmall,
        h4 = t.titleSmall,
        h5 = t.titleSmall,
        h6 = t.titleSmall,
        text = t.bodyMedium,
        paragraph = t.bodyMedium,
        ordered = t.bodyMedium,
        bullet = t.bodyMedium,
        list = t.bodyMedium,
        table = t.bodySmall,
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

/** 結果を開いたときに出す文字数の上限（API は2万字まで保存している） */
private const val RESULT_SHOWN = 3_000

/** ツールの呼び出し: 1行に畳み、タップで中身を開く。Edit・Write は差分を最初から開いて見せる（2節） */
@Composable
private fun ToolView(t: ChatItem.Tool) {
    var open by remember(t.key) { mutableStateOf(t.diff != null) }
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
    Column(Modifier.fillMaxWidth()) {
        Text(
            (if (open) "▾ " else "▸ ") + t.label,
            style = MaterialTheme.typography.bodySmall,
            color = if (t.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (open) 3 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 2.dp),
        )
        if (!open) return@Column
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
        ) {
            SelectionContainer {
                Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (t.detail.isNotBlank()) Text(t.detail, style = mono)
                    t.diff?.forEach { DiffRow(it, mono) }
                    // 書き換えは差分で足りるので、結果（「書き換えた」の知らせ）は失敗したときだけ出す
                    val result = t.result?.takeIf { it.isNotBlank() && (t.diff == null || t.failed) }
                    if (result != null) {
                        Text("結果", style = MaterialTheme.typography.labelSmall)
                        Text(
                            if (result.length > RESULT_SHOWN) result.take(RESULT_SHOWN) + "\n…（${result.length - RESULT_SHOWN}字を省いた）" else result,
                            style = mono,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiffRow(l: DiffLine, style: TextStyle) {
    val (mark, bg) = when (l.kind) {
        DiffKind.Removed -> "- " to Color(0x33E53935)
        DiffKind.Added -> "+ " to Color(0x3343A047)
        DiffKind.Same -> "  " to Color.Transparent
        DiffKind.Gap -> "" to Color.Transparent
    }
    Text(mark + l.text, style = style, modifier = Modifier.fillMaxWidth().background(bg))
}

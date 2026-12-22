package ch.dri56.vault.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.JST
import ch.dri56.vault.data.api.ChatView
import ch.dri56.vault.platform.textClip
import ch.dri56.vault.ui.share.sizeLabel
import ch.dri56.vault.ui.theme.AppIcons
import ch.dri56.vault.ui.theme.added
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownTable
import com.mikepenz.markdown.compose.elements.MarkdownTableHeader
import com.mikepenz.markdown.compose.elements.MarkdownTableRow
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.markdownDimens
import com.mikepenz.markdown.model.rememberMarkdownState
import kotlin.time.Clock
import kotlinx.coroutines.launch
import kotlinx.datetime.toLocalDateTime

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
                IconButton(onClick = vm::refresh) { Icon(AppIcons.Refresh, contentDescription = "再読み込み") }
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
            Icon(AppIcons.Add, contentDescription = "新しい相談")
        }
    }
}

@Composable
private fun ChatRow(c: ChatView, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp)) {
        Text(c.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val marks = buildList {
            add(shortTime(c.updatedAt))
            when {
                c.running -> add("返事を作っています…")
                c.status == "error" -> add("失敗")
                c.status == "interrupted" -> add("途中で終わった")
                c.status == "stopped" -> add("止めた")
            }
        }
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                marks.joinToString("  "),
                style = MaterialTheme.typography.bodySmall,
                color = if (!c.running && c.status in setOf("error", "interrupted")) MaterialTheme.colorScheme.error else muted,
            )
            c.taskId?.let { SmallMark(AppIcons.TaskAlt, it) }
            c.project?.let { SmallMark(AppIcons.Folder, it) }
        }
    }
}

/** 一覧の行に添える小さな印（タスク・プロジェクト） */
@Composable
private fun SmallMark(icon: ImageVector, text: String) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = muted, modifier = Modifier.size(14.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 3.dp),
        )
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
    val items = remember(vm.events.size) { groupTools(chatItems(vm.events.toList())) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val running = vm.running
    val outgoing = vm.outgoing?.let { mineItem("outgoing", it) }
    val busy = when {
        vm.sending -> "送っています…"
        vm.stopping -> "止めています…"
        running -> "返事を作っています…"
        else -> null
    }
    // 末尾の余白を除いた行の数
    val count = items.size + (if (outgoing != null) 1 else 0) + (if (busy != null) 1 else 0)
    // 新しい行に合わせて下へ動かすか。本人が引っ張ったらやめ、一番下まで戻ったら（か「最新へ」・送るで）また動かす
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        launch {
            listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) follow = false }
        }
        snapshotFlow { listState.isScrollInProgress to listState.canScrollForward }
            .collect { (moving, more) -> if (!moving && !more) follow = true }
    }
    var wasBusy by remember { mutableStateOf(false) }
    LaunchedEffect(vm.events.size, outgoing != null, busy != null) {
        val last = count - 1
        // 前の会話を開いたときは、上から流さずに末尾を出す
        val animate = busy != null || wasBusy
        wasBusy = busy != null
        if (last < 0 || !follow) return@LaunchedEffect
        if (animate) listState.animateScrollToItem(last) else listState.scrollToItem(last)
    }
    val uri = LocalUriHandler.current
    Column(Modifier.fillMaxSize().imePadding()) {
        ChatTopBar(
            title = vm.chat?.title ?: if (vm.taskMode) "タスクの相談" else "新しい相談",
            onBack = onBack,
            // まだ会話がないうちは、することがないので ⋮ を出さない
            menu = vm.chat != null,
            canContinueInClaude = vm.canContinueInClaude,
            onContinueInClaude = { vm.continueInClaude(uri::openUri) },
        )
        vm.error?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(state = listState, contentPadding = PaddingValues(horizontal = 16.dp), modifier = Modifier.fillMaxSize()) {
                itemsIndexed(items, key = { _, item -> item.key }) { i, item ->
                    Box(Modifier.padding(top = gapBefore(items.getOrNull(i - 1), item))) { ChatItemView(item) }
                }
                outgoing?.let { sent ->
                    item(key = "outgoing") {
                        Box(Modifier.padding(top = gapBefore(items.lastOrNull(), sent)).alpha(if (vm.sending) 0.6f else 1f)) { ChatItemView(sent) }
                    }
                }
                if (busy != null) item(key = "busy") {
                    Text(
                        busy,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                item(key = "tail") { Spacer(Modifier.height(8.dp)) }
            }
            if (!follow && listState.canScrollForward) {
                Surface(
                    onClick = {
                        follow = true
                        scope.launch { listState.animateScrollToItem(count) }   // 末尾の余白
                    },
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(20.dp),
                    shadowElevation = 3.dp,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                ) {
                    Row(Modifier.padding(start = 12.dp, end = 16.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(AppIcons.ArrowDownward, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("最新へ", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 6.dp))
                    }
                }
            }
        }
        RemoteBar(vm.remoteUrl, vm.remoteBusy, onOpen = uri::openUri, onBack = vm::backToApp)
        if (vm.attachments.isNotEmpty() || vm.uploading) {
            // 数が増えても入力欄を押し下げないよう、横に流す
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                vm.attachments.forEach { a ->
                    AttachmentCard(a.file.name, sizeLabel(a.file.size), a.thumb, onRemove = { vm.removeAttachment(a) })
                }
                vm.uploadingFile?.let { AttachmentCard(it.name, "置いています…", it.thumb, onRemove = null) }
            }
        }
        InputBar(vm, onPick = pick, onSend = {
            follow = true
            vm.send()
        })
    }
}

/** 上の段: 戻る・題・⋮（たまに使う操作はここに入れ、題の幅を空ける） */
@Composable
private fun ChatTopBar(title: String, onBack: () -> Unit, menu: Boolean, canContinueInClaude: Boolean, onContinueInClaude: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(AppIcons.ArrowBack, contentDescription = "戻る") }
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
        )
        if (menu) Box {
            IconButton(onClick = { open = true }) { Icon(AppIcons.MoreVert, contentDescription = "その他の操作") }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(
                    text = { Text("Claude アプリで続ける") },
                    leadingIcon = { Icon(AppIcons.OpenInNew, contentDescription = null) },
                    enabled = canContinueInClaude,
                    onClick = {
                        open = false
                        onContinueInClaude()
                    },
                )
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/** 入力欄: 丸い1つの枠に、添付・文・送る。返事を作っている間は、送るが「止める」に変わる */
@Composable
private fun InputBar(vm: ChatViewModel, onPick: () -> Unit, onSend: () -> Unit) {
    val clear = Color.Transparent
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = RoundedCornerShape(28.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            IconButton(onClick = onPick, enabled = !vm.uploading, modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 4.dp)) {
                Icon(AppIcons.AttachFile, contentDescription = "添付")
            }
            TextField(
                value = vm.input,
                onValueChange = { vm.input = it },
                placeholder = {
                    Text(
                        when {
                            vm.remoteUrl != null -> "Claude アプリで続けている間は送れない"
                            vm.running -> "返事が終わってから送れる"
                            else -> "相談すること"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                maxLines = 6,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = clear,
                    unfocusedContainerColor = clear,
                    focusedIndicatorColor = clear,
                    unfocusedIndicatorColor = clear,
                ),
                modifier = Modifier.weight(1f),
            )
            if (vm.running) FilledIconButton(
                onClick = vm::stop,
                enabled = !vm.stopping,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary,
                ),
                modifier = Modifier.padding(6.dp).size(44.dp),
            ) { Icon(AppIcons.Stop, contentDescription = "返事を止める") }
            else FilledIconButton(onClick = onSend, enabled = vm.canSend, modifier = Modifier.padding(6.dp).size(44.dp)) {
                Icon(AppIcons.Send, contentDescription = "送る", modifier = Modifier.size(22.dp))
            }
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
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp),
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

/** 前の行との間。やりとりの区切り（本人の発言の前）は広く、続いた作業の行は詰める */
private fun gapBefore(prev: ChatItem?, item: ChatItem): Dp = when {
    prev == null -> 4.dp
    item is ChatItem.Mine -> 28.dp
    prev is ChatItem.Mine -> 14.dp
    item.isWork && prev.isWork -> 6.dp
    else -> 10.dp
}

private val ChatItem.isWork: Boolean get() = this is ChatItem.Tool || this is ChatItem.Tools

/** 送る前の添付1つ: 画像なら小さな絵、ほかは種類のアイコン。外すのは ✕ だけ（onRemove が null なら置いている途中） */
@Composable
private fun AttachmentCard(name: String, note: String, thumb: ImageBitmap?, onRemove: (() -> Unit)?) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
        Row(Modifier.padding(start = 6.dp, end = if (onRemove == null) 12.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.padding(vertical = 6.dp).size(48.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center,
            ) {
                if (thumb != null) Image(thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else FileIcon(name)
            }
            Column(Modifier.padding(start = 8.dp).widthIn(max = 150.dp)) {
                Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (onRemove != null) Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(onClickLabel = "添付を外す", onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) { Icon(AppIcons.Close, contentDescription = null, modifier = Modifier.size(20.dp)) }
        }
    }
}

@Composable
private fun FileIcon(name: String) {
    Icon(
        if (isImageName(name)) AppIcons.Image else AppIcons.Description,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.secondary,
        modifier = Modifier.size(24.dp),
    )
}

/** 送った後の添付（吹き出しの中）。常時稼働機のパスは出さず、名前だけにする */
@Composable
private fun SentFile(name: String) {
    Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(8.dp)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            FileIcon(name)
            Text(
                name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

@Composable
private fun ChatItemView(item: ChatItem) {
    when (item) {
        is ChatItem.Mine -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp),
                modifier = Modifier.widthIn(max = 320.dp),
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (item.text.isNotEmpty()) SelectionContainer { Text(item.text) }
                    item.files.forEach { SentFile(it) }
                }
            }
            item.at?.let { TimeText(it, Modifier.padding(top = 4.dp)) }
        }
        is ChatItem.Reply -> Column {
            ReplyView(item.text)
            item.at?.let { ReplyFooter(it, item.text) }
        }
        is ChatItem.Tool -> WorkFrame { ToolView(item) }
        is ChatItem.Tools -> WorkFrame { ToolsView(item) }
        is ChatItem.Note -> {
            val color = if (item.kind == NoteKind.Warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            Row {
                Icon(item.kind.icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
                Text(item.text, style = MaterialTheme.typography.labelMedium, color = color, modifier = Modifier.padding(start = 6.dp))
            }
        }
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
    // immediate: その場で解析する。後から高さが変わると、会話を開いたときに末尾へ動かせない
    val state = rememberMarkdownState(text, retainState = true, immediate = true)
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
        // 既定は bodyLarge の太字で、リンクだけ字が大きくなる。大きさは周りの文に合わせる
        textLink = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline)),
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

/** 会話の中の時刻（小さく薄く） */
@Composable
private fun TimeText(at: String, modifier: Modifier = Modifier) {
    val today = Clock.System.now().toLocalDateTime(JST).date.toString()
    Text(chatTime(at, today), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

/** 返事の終わり: 時刻と、本文を Markdown のまま写すボタン（写したことは Android が画面の下に出す） */
@Composable
private fun ReplyFooter(at: String, text: String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Row(verticalAlignment = Alignment.CenterVertically) {
        TimeText(at)
        IconButton(onClick = { scope.launch { clipboard.setClipEntry(textClip(text)) } }) {
            Icon(
                AppIcons.ContentCopy,
                contentDescription = "返事をコピー",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** 結果を開いたときに出す文字数の上限（API は2万字まで保存している） */
private const val RESULT_SHOWN = 3_000

private val NoteKind.icon: ImageVector get() = when (this) {
    NoteKind.Retry -> AppIcons.Sync
    NoteKind.Stopped -> AppIcons.Stop
    NoteKind.Warning -> AppIcons.Warning
    NoteKind.ToClaude -> AppIcons.OpenInNew
    NoteKind.FromClaude -> AppIcons.Undo
}

private val ToolKind.icon: ImageVector get() = when (this) {
    ToolKind.Read -> AppIcons.MenuBook
    ToolKind.Edit -> AppIcons.Edit
    ToolKind.Search -> AppIcons.Search
    ToolKind.Command -> AppIcons.Terminal
    ToolKind.Skill -> AppIcons.Extension
    ToolKind.Agent -> AppIcons.SmartToy
    ToolKind.Web -> AppIcons.Language
    ToolKind.Todo -> AppIcons.Checklist
    ToolKind.Other -> AppIcons.Build
}

/** 作業の枠。会話の本文と見分けられるように囲む */
@Composable
private fun WorkFrame(content: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) { Column { content() } }
}

/** 作業の1行（ツール1件・まとめ）: 左に種類、右に差分の行数と開閉の印 */
@Composable
private fun WorkRow(
    icon: ImageVector,
    label: String,
    open: Boolean,
    color: Color,
    maxLines: Int,
    counts: Pair<Int, Int>? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "閉じる" else "開く", onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        counts?.let { (added, removed) ->
            val style = MaterialTheme.typography.labelMedium
            if (added > 0) Text("+$added", style = style, color = MaterialTheme.colorScheme.added, modifier = Modifier.padding(end = 6.dp))
            if (removed > 0) Text("-$removed", style = style, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(end = 6.dp))
        }
        Icon(if (open) AppIcons.ExpandMore else AppIcons.ChevronRight, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
    }
}

/** 続いたツールの呼び出しのまとめ: タップで1件ずつの行を開く */
@Composable
private fun ToolsView(g: ChatItem.Tools) {
    var open by rememberSaveable(g.key) { mutableStateOf(false) }
    // 途中の失敗は Claude が立て直すことが多いので赤くしない（件数は出る。中の行は赤い）
    WorkRow(AppIcons.Build, g.label, open, MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) { open = !open }
    if (open) g.tools.forEach { t ->
        key(t.key) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ToolView(t)
        }
    }
}

/** ツールの呼び出し: 1行に畳み、タップで中身を開く。Edit・Write は差分の初めの10行ほどを最初から見せる（2節） */
@Composable
private fun ToolView(t: ChatItem.Tool) {
    // 画面の外に出ても開いたままにする（LazyColumn は外に出た行の remember を忘れる）
    var open by rememberSaveable(t.key) { mutableStateOf(t.diff != null) }
    var wholeDiff by rememberSaveable(t.key) { mutableStateOf(false) }
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
    val color = if (t.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    val counts = remember(t.diff) { t.diff?.let(::diffCounts) }
    WorkRow(t.kind.icon, t.label, open, color, maxLines = if (open) 3 else 1, counts = counts) { open = !open }
    if (open) SelectionContainer {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (t.detail.isNotBlank()) Text(t.detail, style = mono)
            t.diff?.let { diff ->
                val shown = if (wholeDiff) diff else diffHead(diff)
                Column { shown.forEach { DiffRow(it, mono) } }
                if (shown.size < diff.size) DisableSelection {
                    Text(
                        "残り ${diff.size - shown.size} 行を開く",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.fillMaxWidth().clickable { wholeDiff = true }.padding(vertical = 10.dp),
                    )
                }
            }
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

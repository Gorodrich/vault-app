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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.JST
import ch.dri56.vault.platform.PickedFile
import ch.dri56.vault.platform.ScrollBar
import ch.dri56.vault.platform.isDesktop
import ch.dri56.vault.platform.textClip
import ch.dri56.vault.ui.MarkdownText
import ch.dri56.vault.ui.parts.LocalRefresh
import ch.dri56.vault.ui.parts.SEND_HINT
import ch.dri56.vault.ui.parts.KeepOnEsc
import ch.dri56.vault.ui.parts.escLeavesField
import ch.dri56.vault.ui.parts.pasteFiles
import ch.dri56.vault.ui.parts.readable
import ch.dri56.vault.ui.parts.sendOnCtrlEnter
import ch.dri56.vault.ui.share.sizeLabel
import ch.dri56.vault.data.api.ChatView
import ch.dri56.vault.ui.parts.BackTopBar
import ch.dri56.vault.ui.parts.StatusPill
import ch.dri56.vault.ui.parts.isTabletWindow
import ch.dri56.vault.ui.theme.AppIcons
import ch.dri56.vault.ui.theme.added
import kotlin.time.Clock
import kotlinx.coroutines.launch
import kotlinx.datetime.toLocalDateTime

/**
 * チャット（1つの会話）。[onBack] が null なら、一覧の隣に出している。[onChat] は、開いている会話とその状態が変わるたびに呼ぶ。
 * chatId が null なら新しい会話（taskId があればタスクから始めた相談、draft は入力欄に入れておく文）
 */
@Composable
fun ChatScreen(container: AppContainer, chatId: String?, taskId: String?, fromShare: Boolean, draft: String?, onBack: (() -> Unit)?, onChat: (String?, ChatView?) -> Unit = { _, _ -> }) {
    val vm = viewModel {
        // 共有から来たときは、受け取ったものをここで引き取る（共有の受け口には残さない）
        val share = if (fromShare) container.pendingShare.value.also { container.pendingShare.value = null } else null
        ChatViewModel(container.api, chatId, taskId, share, container.settings::chatAgent, container.settings::saveChatAgent).also { if (draft != null) it.input = draft }
    }
    val onPicked = remember(vm) {
        { file: PickedFile?, err: String? -> if (file != null) vm.attach(file) else if (err != null) vm.reportError(err) }
    }
    val pick = container.filePicker.rememberLauncher(onPicked)
    var dropping by remember { mutableStateOf(false) }
    val drop = container.filePicker.dropTarget(onHover = { dropping = it }, onPicked = onPicked)
    LifecycleResumeEffect(LocalRefresh.current) {
        vm.resume()
        onPauseOrDispose { }
    }
    // 返事の通知のために、いま開いている会話を知らせる（要件 4.51）
    val openId = vm.chat?.id ?: chatId
    LaunchedEffect(openId, vm.chat) { onChat(openId, vm.chat) }
    DisposableEffect(openId) {
        container.push.setOpen(openId, true)
        onDispose { container.push.setOpen(openId, false) }
    }
    LifecycleResumeEffect(openId) {
        container.push.setVisible(openId, true)
        onPauseOrDispose { container.push.setVisible(openId, false) }
    }
    val items = remember(vm.events.size) { groupTools(chatItems(vm.events.toList())) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val running = vm.running
    val outgoing = vm.outgoing?.let { mineItem("outgoing", it) }
    val busy = when {
        vm.sending -> "送信中…"
        vm.stopping -> "停止中…"
        running -> "回答を生成中…"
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
        if (isDesktop) launch {
            var last = 0 to 0
            snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }.collect { at ->
                if (at.first < last.first || (at.first == last.first && at.second < last.second)) follow = !listState.canScrollForward
                last = at
            }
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
    KeepOnEsc(vm.input.isNotBlank() || vm.attachments.isNotEmpty())
    val uri = LocalUriHandler.current
    val focus = remember { FocusRequester() }
    val thumbs = remember(vm) { Thumbs(vm.thumbs, vm::loadThumb) }
    Column(Modifier.fillMaxSize().then(drop).then(if (dropping) Modifier.background(MaterialTheme.colorScheme.primaryContainer) else Modifier).imePadding()) {
        ChatTopBar(
            title = vm.chat?.title ?: if (vm.taskMode) "タスクの相談" else "新しい相談",
            onBack = onBack,
            gemini = vm.gemini && !vm.fresh,
            // まだ会話がないうちと、Gemini の会話では、することがないので ⋮ を出さない
            menu = vm.chat != null && !vm.gemini,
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
            if (vm.fresh) NewChatGuide(container, vm, taskId, onPrompt = { focus.requestFocus() })
            else LazyColumn(state = listState, contentPadding = PaddingValues(horizontal = 16.dp), modifier = Modifier.fillMaxSize()) {
                itemsIndexed(items, key = { _, item -> item.key }) { i, item ->
                    Box(Modifier.readable().padding(top = gapBefore(items.getOrNull(i - 1), item))) { ChatItemView(item, thumbs, divided = i > 0) }
                }
                outgoing?.let { sent ->
                    item(key = "outgoing") {
                        Box(Modifier.readable().padding(top = gapBefore(items.lastOrNull(), sent)).alpha(if (vm.sending) 0.6f else 1f)) { ChatItemView(sent, thumbs, divided = items.isNotEmpty()) }
                    }
                }
                if (busy != null) item(key = "busy") {
                    Text(
                        busy,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.readable().padding(top = 12.dp),
                    )
                }
                item(key = "tail") { Spacer(Modifier.height(8.dp)) }
            }
            if (!vm.fresh) ScrollBar(listState, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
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
                vm.uploadingFile?.let { AttachmentCard(it.name, "アップロード中…", it.thumb, onRemove = null) }
            }
        }
        InputBar(vm, focus, onPick = pick, onPaste = { container.filePicker.paste(onPicked) }, onSend = {
            follow = true
            vm.send()
        })
    }
}

/** まだ何も送っていない相談の案内。タスクを選ぶと、そのタスクの相談として送る */
@Composable
private fun NewChatGuide(container: AppContainer, vm: ChatViewModel, routeTask: String?, onPrompt: () -> Unit) {
    val start = viewModel(key = "start") { ChatStartViewModel(container.api, container.days, routeTask) }
    val task = start.task
    Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
        when {
            task != null -> TaskGuide(
                task,
                start.today,
                onClear = if (routeTask != null) null else ({ start.task = null; vm.chooseTask(null) }),
            )
            routeTask == null -> StartGuide(
                title = "何から相談しますか？",
                tasks = start.plan,
                today = start.today,
                onTask = { start.task = it; vm.chooseTask(it.id) },
                onPrompt = { vm.input = withPrompt(vm.input, it); onPrompt() },
                gemini = vm.gemini,
            )
        }
    }
}

/** 上の段: 戻る・題・⋮（たまに使う操作はここに入れ、題の幅を空ける） */
@Composable
private fun ChatTopBar(title: String, onBack: (() -> Unit)?, gemini: Boolean, menu: Boolean, canContinueInClaude: Boolean, onContinueInClaude: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    BackTopBar(title, onBack) {
        if (gemini) StatusPill("Gemini", Modifier.padding(end = if (menu) 0.dp else 12.dp))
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

/**
 * 入力欄: 丸い1つの枠に、添付・文・送る。返事を作っている間は、送るが「止める」に変わる。
 * 新しい相談では、書き始めると2段になり、下の段で相手（Claude・Gemini）を選べる（要件 4.60）
 */
@Composable
private fun InputBar(vm: ChatViewModel, focus: FocusRequester, onPick: () -> Unit, onPaste: () -> Boolean, onSend: () -> Unit) {
    val clear = Color.Transparent
    // 例や送れなかった文が外から入ったときは、続きを書けるようにカーソルを文の終わりに置く
    var field by remember { mutableStateOf(TextFieldValue(vm.input, TextRange(vm.input.length))) }
    val shown = if (field.text == vm.input) field else TextFieldValue(vm.input, TextRange(vm.input.length))
    var focused by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    // 書きかけがあれば、キーボードを閉じても誰に送るかが見えるように開いておく
    val open = vm.fresh && (focused || choosing || vm.input.isNotBlank() || vm.attachments.isNotEmpty())
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = RoundedCornerShape(28.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 2.dp,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).readable().onFocusChanged { focused = it.hasFocus },
    ) {
        Column {
            Row(verticalAlignment = Alignment.Bottom) {
                if (!open) AttachButton(vm, onPick)
                TextField(
                    value = shown,
                    onValueChange = { field = it; vm.input = it.text },
                    placeholder = {
                        Text(
                            when {
                                vm.remoteUrl != null -> "Claude アプリで継続中は送信できません"
                                vm.running -> "回答の完了後に送信できます"
                                vm.fresh -> "${if (vm.gemini) "Gemini" else "Claude"} に相談する"
                                else -> "メッセージを入力$SEND_HINT"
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
                    modifier = Modifier.weight(1f).focusRequester(focus).sendOnCtrlEnter { if (vm.canSend) onSend() }.pasteFiles(onPaste).escLeavesField(),
                )
                if (!open) SendButton(vm, onSend)
            }
            if (open) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                AttachButton(vm, onPick)
                AgentPicker(vm.gemini, choosing, onOpen = { choosing = true }) { gemini ->
                    if (gemini != null) vm.chooseAgent(gemini)
                    focus.requestFocus()   // 続けて書けるように、入力欄に戻す
                    choosing = false
                }
                Spacer(Modifier.weight(1f))
                SendButton(vm, onSend)
            }
        }
    }
}

@Composable
private fun AttachButton(vm: ChatViewModel, onPick: () -> Unit) {
    IconButton(onClick = onPick, enabled = !vm.uploading, modifier = Modifier.padding(4.dp)) {
        Icon(AppIcons.AttachFile, contentDescription = "添付")
    }
}

@Composable
private fun SendButton(vm: ChatViewModel, onSend: () -> Unit) {
    if (vm.running) FilledIconButton(
        onClick = vm::stop,
        enabled = !vm.stopping,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.secondary,
            contentColor = MaterialTheme.colorScheme.onSecondary,
        ),
        modifier = Modifier.padding(6.dp).size(44.dp),
    ) { Icon(AppIcons.Stop, contentDescription = "生成を停止") }
    else FilledIconButton(onClick = onSend, enabled = vm.canSend, modifier = Modifier.padding(6.dp).size(44.dp)) {
        Icon(AppIcons.Send, contentDescription = "送信", modifier = Modifier.size(22.dp))
    }
}

/** 新しい相談の相手。[onDone] には選んだもの（gemini か）を渡す。選ばずに閉じたら null */
@Composable
private fun AgentPicker(gemini: Boolean, open: Boolean, onOpen: () -> Unit, onDone: (gemini: Boolean?) -> Unit) {
    Box {
        Surface(onClick = onOpen, color = MaterialTheme.colorScheme.surfaceVariant, shape = CircleShape) {
            Row(Modifier.padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (gemini) "Gemini" else "Claude", style = MaterialTheme.typography.labelLarge)
                Icon(AppIcons.ExpandMore, contentDescription = "相談の相手を選ぶ", modifier = Modifier.padding(start = 2.dp).size(18.dp))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { onDone(null) }) {
            for (g in listOf(false, true)) DropdownMenuItem(
                text = {
                    Column {
                        Text(if (g) "Gemini" else "Claude")
                        if (g) Text(
                            "Gmail・カレンダーは使えません",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                trailingIcon = if (g == gemini) ({ Icon(AppIcons.Check, contentDescription = "選択中") }) else null,
                onClick = { onDone(g) },
            )
        }
    }
}

/**
 * Claude アプリで続けている間の帯: 開き直す・アプリに戻す。続けている間はここから送れない。
 * 最後の動きから1時間で常時稼働機が自分で終える。向こうで話した分は、続けている間もここに増える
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
                    url == null -> "常時稼働機で準備中…"
                    else -> "Claude アプリで継続中です"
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
    item is ChatItem.Mine -> 20.dp   // この下に線と、もう20dp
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
        if (isImageName(name) || name == IMAGE_LABEL) AppIcons.Image else AppIcons.Description,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.secondary,
        modifier = Modifier.size(24.dp),
    )
}

/** 送った後の添付（吹き出しの中）。画像は小さな絵と名前、ほかは（消えた画像も）名前の札。常時稼働機のパスは出さない */
@Composable
private fun SentFileView(f: SentFile, thumbs: Thumbs) {
    val ref = f.thumbRef
    if (ref != null) LaunchedEffect(ref) { thumbs.load(ref) }
    val thumb = ref?.let { thumbs.loaded[it] }
    // 読んでいる間も同じ大きさを空けておく（読めたときに会話が動かないように）
    val picture = ref != null && (thumb != null || ref !in thumbs.loaded)
    Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(8.dp)) {
        if (picture) Column(Modifier.width(180.dp)) {
            Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                if (thumb != null) Image(thumb, contentDescription = "送った画像", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else FileIcon(f.name)
            }
            Text(
                f.name,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        } else Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            FileIcon(f.name)
            Text(
                f.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

/** 送った画像の小さな絵: 読めたもの（null は出せない）と、読み始める関数 */
private class Thumbs(val loaded: Map<String, ImageBitmap?>, val load: (String) -> Unit)

/** [divided] なら、本人の発言の上に線を引く（どこから次のやりとりかが分かるように） */
@Composable
private fun ChatItemView(item: ChatItem, thumbs: Thumbs, divided: Boolean = false) {
    when (item) {
        is ChatItem.Mine -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            if (divided) HorizontalDivider(Modifier.padding(bottom = 20.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp),
                modifier = Modifier.widthIn(max = if (isTabletWindow()) 480.dp else 320.dp),
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (item.text.isNotEmpty()) SelectionContainer { Text(item.text) }
                    item.files.forEach { SentFileView(it, thumbs) }
                }
            }
            item.at?.let {
                Row(Modifier.padding(top = 4.dp)) {
                    if (item.viaClaude) Text(
                        "Claude アプリから",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                    TimeText(it)
                }
            }
        }
        is ChatItem.Reply -> Column {
            MarkdownText(item.text)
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
                contentDescription = "回答をコピー",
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
    // 途中の失敗は AI が立て直すことが多いので赤くしない（件数は出る。中の行は赤い）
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
                    if (result.length > RESULT_SHOWN) result.take(RESULT_SHOWN) + "\n…（ほか ${result.length - RESULT_SHOWN} 文字を省略）" else result,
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

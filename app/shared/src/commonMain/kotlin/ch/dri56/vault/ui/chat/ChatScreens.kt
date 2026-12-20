package ch.dri56.vault.ui.chat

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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.api.ChatView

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
fun ChatScreen(container: AppContainer, chatId: String?, taskId: String?, onBack: () -> Unit) {
    val vm = viewModel { ChatViewModel(container.api, chatId, taskId) }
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
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Bottom) {
            OutlinedTextField(
                value = vm.input,
                onValueChange = { vm.input = it },
                placeholder = { Text(if (running) "返事が終わってから送れる" else "相談すること") },
                maxLines = 6,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = vm::send,
                enabled = !vm.sending && !running && vm.input.isNotBlank(),
                modifier = Modifier.padding(start = 8.dp),
            ) { Text(if (vm.sending) "送信中" else "送る") }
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
        // Markdown の見た目にするのは後で（今は文字のまま出す）
        is ChatItem.Reply -> SelectionContainer { Text(item.text, style = MaterialTheme.typography.bodyMedium) }
        is ChatItem.Tool -> Text(
            "🔧 ${item.name}" + if (item.summary.isNotEmpty()) "  ${item.summary}" else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        is ChatItem.Note -> Text(
            item.text,
            style = MaterialTheme.typography.labelMedium,
            color = if (item.warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

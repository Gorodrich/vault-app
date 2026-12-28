package ch.dri56.vault.ui.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ch.dri56.vault.data.update.AppUpdater
import ch.dri56.vault.data.update.UpdateStep
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.settings.CardPart
import ch.dri56.vault.ui.settings.Muted
import ch.dri56.vault.ui.settings.SectionTitle

/** 新しい版の知らせ（要件 4.59）。タブの画面の上に細く出す */
@Composable
internal fun UpdateBar(updater: AppUpdater) {
    val s by updater.state.collectAsStateWithLifecycle()
    val r = s.release ?: return
    var open by remember { mutableStateOf(false) }
    if (open) UpdateDialog(updater) { open = false }
    if (s.hidden) return
    val c = MaterialTheme.colorScheme
    Surface(color = c.primaryContainer, contentColor = c.onPrimaryContainer) {
        Row(
            Modifier.fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (s.message != null) "${r.version} への更新が終わっていません" else "新しい版 ${r.version} があります",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { open = true }) { Text("詳細") }
            TextButton(onClick = updater::hide) { Text("閉じる") }
        }
    }
}

/** 変更内容と「更新」。ダウンロード中は閉じず、途中でやめられるようにする（後から急にアプリが閉じないように） */
@Composable
internal fun UpdateDialog(updater: AppUpdater, onClose: () -> Unit) {
    val s by updater.state.collectAsStateWithLifecycle()
    val r = s.release ?: return
    AlertDialog(
        onDismissRequest = { if (!s.busy) onClose() },
        title = { Text("${r.version} に更新") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (s.step) {
                    UpdateStep.Downloading -> {
                        Text("ダウンロード中… ${(s.progress * 100).toInt()}%")
                        LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                    }
                    UpdateStep.Installing -> {
                        Text("インストール中…")
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    else -> {
                        s.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        if (r.notes.isNotEmpty()) Text(r.notes)
                        Muted("今の版は ${updater.version}、ダウンロードは約 ${(r.size + 500_000) / 1_000_000} MB です。更新するとアプリが閉じ、書きかけの文は消えます。")
                    }
                }
            }
        },
        confirmButton = {
            if (!s.busy) TextButton(onClick = updater::install, enabled = s.step == UpdateStep.Idle) { Text("更新") }
        },
        dismissButton = {
            if (!s.busy) TextButton(onClick = onClose) { Text("あとで") }
            else if (s.step == UpdateStep.Downloading || updater.canCancelInstall) TextButton(onClick = updater::cancel) { Text("キャンセル") }
        },
    )
}

/** 設定の「アプリの更新」 */
@Composable
internal fun UpdateSettings(updater: AppUpdater) {
    val version = updater.version ?: return
    val s by updater.state.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    if (open) UpdateDialog(updater) { open = false }
    SectionTitle("アプリの更新")
    GroupCard {
        CardPart {
            Text("今の版 $version", style = MaterialTheme.typography.titleSmall)
            s.release?.let { Text("新しい版 ${it.version} があります", style = MaterialTheme.typography.bodyMedium) }
            s.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Muted("1日1回、GitHub のリリースを自動で確認します。ダウンロードとインストールは「更新」を押したときだけ行います。")
        }
        Row(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp)) {
            if (s.release != null) TextButton(onClick = { open = true }) { Text("詳細と更新") }
            TextButton(onClick = updater::check, enabled = s.step == UpdateStep.Idle) {
                Text(if (s.step == UpdateStep.Checking) "確認中…" else "更新を確認")
            }
        }
    }
}

package ch.dri56.vault.ui.update

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import ch.dri56.vault.ui.parts.AppDialog
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.parts.LinkButton
import ch.dri56.vault.ui.parts.RowDivider
import ch.dri56.vault.ui.parts.ThinProgress
import ch.dri56.vault.ui.settings.CardPart
import ch.dri56.vault.ui.settings.Muted
import ch.dri56.vault.ui.settings.SectionTitle
import ch.dri56.vault.ui.theme.card

/** 新しい版の知らせ（要件 4.59）。タブの画面の上に細く出す */
@Composable
internal fun UpdateBar(updater: AppUpdater) {
    val s by updater.state.collectAsStateWithLifecycle()
    val r = s.release ?: return
    var open by remember { mutableStateOf(false) }
    if (open) UpdateDialog(updater) { open = false }
    if (s.hidden) return
    val c = MaterialTheme.colorScheme
    Surface(
        color = c.card, shape = RoundedCornerShape(16.dp),
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(start = 16.dp, end = 16.dp, top = 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (s.message != null) "${r.version} への更新が終わっていません" else "新しい版 ${r.version} があります",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            LinkButton("詳細", { open = true })
            LinkButton("閉じる", updater::hide, color = c.onSurfaceVariant)
        }
    }
}

/** 変更内容と「更新」。ダウンロード中は閉じず、途中でやめられるようにする（後から急にアプリが閉じないように） */
@Composable
internal fun UpdateDialog(updater: AppUpdater, onClose: () -> Unit) {
    val s by updater.state.collectAsStateWithLifecycle()
    val r = s.release ?: return
    AppDialog(
        "${r.version} に更新",
        onDismiss = { if (!s.busy) onClose() },
        ok = if (s.busy) null else "更新",
        onOk = updater::install,
        okEnabled = s.step == UpdateStep.Idle,
        cancel = when {
            !s.busy -> "あとで"
            s.step == UpdateStep.Downloading || updater.canCancelInstall -> "キャンセル"
            else -> null
        },
        onCancel = { if (s.busy) updater.cancel() else onClose() },
    ) {
        when (s.step) {
            UpdateStep.Downloading -> {
                Text("ダウンロード中… ${(s.progress * 100).toInt()}%")
                ThinProgress { s.progress }
            }
            UpdateStep.Installing -> {
                Text("インストール中…")
                ThinProgress()
            }
            else -> {
                s.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (r.notes.isNotEmpty()) Text(r.notes)
                Muted("今の版は ${updater.version}、ダウンロードは約 ${(r.size + 500_000) / 1_000_000} MB です。更新するとアプリが閉じ、書きかけの文は消えます。")
            }
        }
    }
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
            Text("今の版 $version", style = MaterialTheme.typography.bodyLarge)
            s.release?.let { Text("新しい版 ${it.version} があります", style = MaterialTheme.typography.bodyMedium) }
            s.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Muted("1日1回、GitHub のリリースを自動で確認します。ダウンロードとインストールは「更新」を押したときだけ行います。")
        }
        RowDivider()
        Row(Modifier.padding(horizontal = 8.dp)) {
            if (s.release != null) LinkButton("詳細と更新", { open = true })
            LinkButton(if (s.step == UpdateStep.Checking) "確認中…" else "更新を確認", updater::check, enabled = s.step == UpdateStep.Idle)
        }
    }
}

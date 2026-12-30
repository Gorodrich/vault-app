package ch.dri56.vault.ui.parts

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import ch.dri56.vault.platform.isDesktop

// マウスとキーボードの操作（要件 4.58）

/** 読み直しの合図（F5）。増えるたびに、画面に戻ったときと同じ読み直しをする */
internal val LocalRefresh = compositionLocalOf { 0 }

/** 一言・相談を Enter だけで送るか（設定で選ぶ。要件 4.63）。false なら Ctrl+Enter で送る */
internal val LocalEnterSends = compositionLocalOf { false }

/** 入力欄の案内に添える、送るキー */
@Composable
internal fun sendHint(): String = when {
    !isDesktop -> ""
    LocalEnterSends.current -> "（Enter で送信）"
    else -> "（Ctrl+Enter で送信）"
}

/** 右クリック。長押しと同じ操作に使う */
internal fun Modifier.secondaryClick(enabled: Boolean = true, onClick: () -> Unit): Modifier = composed {
    val click by rememberUpdatedState(onClick)
    pointerInput(enabled) {
        if (!enabled) return@pointerInput
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (e.type == PointerEventType.Press && e.buttons.isSecondaryPressed) {
                    e.changes.forEach { it.consume() }
                    click()
                }
            }
        }
    }
}

internal enum class EnterAction { Send, NewLine, /** 入力欄に任せる（Enter なら改行、変換中なら確定） */ Pass }

/** Enter が押されたときにすること。[composing] は日本語の変換の途中（確定の Enter で送らないように） */
internal fun enterAction(enterSends: Boolean, ctrl: Boolean, shift: Boolean, composing: Boolean): EnterAction = when {
    !enterSends -> if (ctrl) EnterAction.Send else EnterAction.Pass
    composing -> EnterAction.Pass
    ctrl || shift -> EnterAction.NewLine
    else -> EnterAction.Send
}

/** 設定で選んだキーで送る（要件 4.63）。[onNewLine] はカーソルの位置に改行を入れる（Ctrl+Enter などでは、入力欄は自分で改行しない） */
@Composable
internal fun Modifier.sendOnEnter(composing: () -> Boolean, onNewLine: () -> Unit, onSend: () -> Unit): Modifier {
    val enterSends = LocalEnterSends.current
    return onPreviewKeyEvent { e ->
        if (e.key != Key.Enter && e.key != Key.NumPadEnter) return@onPreviewKeyEvent false
        val action = enterAction(enterSends, e.isCtrlPressed, e.isShiftPressed, composing())
        if (e.type == KeyEventType.KeyDown) when (action) {
            EnterAction.Send -> onSend()
            EnterAction.NewLine -> onNewLine()
            EnterAction.Pass -> Unit
        }
        action != EnterAction.Pass
    }
}

/** 入力欄で Esc を押したら、まず入力欄から抜けるだけにする（画面ごと戻って、書きかけの文が消えないように）。PC だけ */
internal fun Modifier.escLeavesField(): Modifier = if (!isDesktop) this else composed {
    val focus = LocalFocusManager.current
    onPreviewKeyEvent { e ->
        if (e.key == Key.Escape && e.type == KeyEventType.KeyDown) focus.clearFocus()
        e.key == Key.Escape
    }
}

/** [keep] の間、Esc で画面を閉じない（Esc は続けて押しやすく、書きかけの文が消えるため）。戻るボタンでは閉じる。PC だけ */
@Composable
internal fun KeepOnEsc(keep: Boolean) {
    if (isDesktop) NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = keep) { }
}

/** Ctrl+V。[onPaste] が true を返したら（ファイルか画像を受け取った）、文字の貼り付けはしない */
internal fun Modifier.pasteFiles(onPaste: () -> Boolean): Modifier = onPreviewKeyEvent { e ->
    e.type == KeyEventType.KeyDown && e.isCtrlPressed && e.key == Key.V && onPaste()
}

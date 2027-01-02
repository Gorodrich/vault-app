package ch.dri56.vault.desktop

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.DWORDByReference
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.LRESULT
import com.sun.jna.platform.win32.WinDef.POINT
import com.sun.jna.platform.win32.WinDef.RECT
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinUser.HHOOK
import com.sun.jna.platform.win32.WinUser.HOOKPROC
import com.sun.jna.win32.StdCallLibrary
import java.awt.AWTEvent
import java.awt.Component
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.InputMethodEvent
import java.awt.font.TextHitInfo
import javax.swing.SwingUtilities
import kotlin.math.ceil

/**
 * Windows の日本語入力で、変換の候補を、打っている文字に重ねずに出す（要件 4.65）。
 *
 * Java は候補を出す点（カーソルの左下）だけを伝えるので、下に余裕がなくて上に折り返すと、文字の行に重なる。
 * Java が伝えた点はそのままにして、避ける範囲（カーソルの高さ）を足す。Java は点が同じなら伝え直さないので、上書きされない。
 */
internal fun keepCandidatesOffText() {
    val keeper = try {
        CandidateKeeper()
    } catch (_: UnsatisfiedLinkError) {
        return
    }
    Toolkit.getDefaultToolkit().addAWTEventListener(keeper::onEvent, AWTEvent.INPUT_METHOD_EVENT_MASK)
}

private class CandidateKeeper {
    private val imm = Native.load("imm32", Imm32::class.java)
    private val focus = Native.load("user32", Focus::class.java)
    private val user = User32.INSTANCE
    private var installed: HHOOK? = null
    @Volatile private var height = 0

    // ウィンドウを持つスレッドで、メッセージが届くたびに動く。使い捨てにすると、呼ばれる前に GC で消えることがある
    private val hook = object : HOOKPROC {
        @Suppress("unused")   // JNA が呼ぶ
        fun callback(code: Int, wParam: WPARAM, lParam: Pointer): LRESULT {
            // CWPSTRUCT: lParam・wParam・message・hwnd
            val message = lParam.getInt(2L * Native.POINTER_SIZE)
            if (code >= 0 && (message == WM_NULL || message == WM_IME_NOTIFY && lParam.getInt(Native.POINTER_SIZE.toLong()) == IMN_SETCANDIDATEPOS)) avoidText()
            return user.CallNextHookEx(null, code, wParam, LPARAM(Pointer.nativeValue(lParam)))
        }
    }

    fun onEvent(e: AWTEvent) {
        if (e !is InputMethodEvent || e.id != InputMethodEvent.INPUT_METHOD_TEXT_CHANGED) return
        val text = e.text
        if (text != null && text.endIndex - text.beginIndex > e.committedCharacterCount) (e.source as? Component)?.let(::start) else stop()
    }

    /** 変換中だけ、Java が点を伝えるのを見張る。候補は伝わった時点の値で開くので、後から足しても間に合わない */
    private fun start(client: Component) {
        val caret = client.inputMethodRequests?.getTextLocation(TextHitInfo.leading(0)) ?: return
        height = ceil(caret.height * client.graphicsConfiguration.defaultTransform.scaleY).toInt()
        if (installed != null) return
        val window = client as? Window ?: SwingUtilities.getWindowAncestor(client) ?: return
        val handle = HWND(Native.getComponentPointer(window))
        installed = user.SetWindowsHookEx(WH_CALLWNDPROC, hook, null, user.GetWindowThreadProcessId(handle, null)) ?: return
        // 見張る前に伝わっていた分
        user.SendMessageTimeout(handle, WM_NULL, WPARAM(0), LPARAM(0), SMTO_ABORTIFHUNG, 100, DWORDByReference())
    }

    private fun stop() {
        installed?.let(user::UnhookWindowsHookEx)
        installed = null
    }

    private fun avoidText() {
        val owner = focus.GetFocus() ?: return
        val context = imm.ImmGetContext(owner) ?: return
        try {
            val form = CandidateForm()
            // まだ伝えていないか、もう足してあれば、何もしない
            if (!imm.ImmGetCandidateWindow(context, 0, form) || form.dwStyle != CFS_CANDIDATEPOS) return
            val at = form.ptCurrentPos
            form.dwIndex = 0
            form.dwStyle = CFS_EXCLUDE
            form.rcArea.left = at.x
            form.rcArea.top = at.y - height
            form.rcArea.right = at.x + 1
            form.rcArea.bottom = at.y
            imm.ImmSetCandidateWindow(context, form)
        } finally {
            imm.ImmReleaseContext(owner, context)
        }
    }
}

@Suppress("FunctionName")
private interface Imm32 : StdCallLibrary {
    fun ImmGetContext(window: HWND): Pointer?
    fun ImmReleaseContext(window: HWND, context: Pointer): Boolean
    fun ImmGetCandidateWindow(context: Pointer, index: Int, form: CandidateForm): Boolean
    fun ImmSetCandidateWindow(context: Pointer, form: CandidateForm): Boolean
}

@Suppress("FunctionName")
private interface Focus : StdCallLibrary {
    fun GetFocus(): HWND?
}

/** CANDIDATEFORM */
@Structure.FieldOrder("dwIndex", "dwStyle", "ptCurrentPos", "rcArea")
internal class CandidateForm : Structure() {
    @JvmField var dwIndex = 0
    @JvmField var dwStyle = 0
    @JvmField var ptCurrentPos = POINT()
    @JvmField var rcArea = RECT()
}

private const val WH_CALLWNDPROC = 4
private const val WM_NULL = 0
private const val WM_IME_NOTIFY = 0x0282
private const val IMN_SETCANDIDATEPOS = 0x0009
private const val CFS_CANDIDATEPOS = 0x0040
private const val CFS_EXCLUDE = 0x0080
private const val SMTO_ABORTIFHUNG = 0x0002

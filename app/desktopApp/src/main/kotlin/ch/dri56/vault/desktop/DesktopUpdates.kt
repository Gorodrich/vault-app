package ch.dri56.vault.desktop

import ch.dri56.vault.platform.UpdatePlatform
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext

/**
 * アプリ内の更新（要件 4.59）。
 * Windows: 動いている間は入れ替えられないので、別のプロセスに頼んでから終わる。頼んだ先が、終わるのを待つ → MSI を入れる → 開き直す。
 * Linux: pkexec（パスワードの画面）で .deb を入れてから、開き直して終わる。
 * [quit] はウィンドウを閉じるときと同じ終わり方
 */
internal class DesktopUpdates(dir: File, private val quit: () -> Unit) : UpdatePlatform {
    // どちらも jpackage の起動用の実行ファイルが入れる。Gradle から動かしたときはない
    override val version: String? = System.getProperty("jpackage.app-version")?.takeIf { exe != null }
    private val exe: String? get() = System.getProperty("jpackage.app-path")
    override val suffix = if (isWindows) ".msi" else ".deb"
    private val updates = File(dir, "updates")
    override val folder: String = updates.path
    override val canCancelInstall = false
    // updates の中は更新のたびに消すので、外に置く
    private val result = File(dir, "update-result.txt")

    override fun prepare(): String? = null

    override suspend fun install(path: String): String = withContext(Dispatchers.IO) {
        val exe = checkNotNull(exe)
        if (isWindows) windows(path, exe) else linux(path, exe)?.let { return@withContext it }
        quit()
        awaitCancellation()
    }

    private fun windows(msi: String, exe: String) {
        result.delete()
        // 起動用の Vault.exe は、本体の親としてもう1つ動いている。両方が終わらないと入れ替えられない
        val me = ProcessHandle.current()
        val parent = me.parent().orElse(null)?.takeIf { it.info().command().orElse("").equals(exe, ignoreCase = true) }
        // パスは環境変数で渡す（引用符の扱いで崩れないように）
        ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", WINDOWS_STEPS).apply {
            environment()["VAULT_UP_PIDS"] = listOfNotNull(me.pid(), parent?.pid()).joinToString(",")
            environment()["VAULT_UP_MSI"] = msi
            environment()["VAULT_UP_EXE"] = exe
            environment()["VAULT_UP_RESULT"] = result.path
            directory(updates.parentFile)   // インストール先を今のフォルダにすると、入れ替えの邪魔になる
            redirectOutput(ProcessBuilder.Redirect.DISCARD)
            redirectError(ProcessBuilder.Redirect.DISCARD)
        }.start()
    }

    /** 失敗したらその文 */
    private fun linux(deb: String, exe: String): String? {
        val code = try {
            ProcessBuilder("pkexec", "apt-get", "install", "-y", deb)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start().waitFor()
        } catch (_: IOException) {
            return "パスワードの画面（pkexec）を開けないため、更新できません"
        }
        if (code == 126) return "インストールをキャンセルしました"
        if (code != 0) return "インストールできませんでした（コード $code）"
        // 2つ同時には動けないので、今のものが終わるのを待ってから開く
        ProcessBuilder("setsid", "sh", "-c", "while kill -0 \"$1\" 2>/dev/null; do sleep 0.2; done; exec \"$2\"", "sh", ProcessHandle.current().pid().toString(), exe)
            .directory(File("/"))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        return null
    }

    override fun takeFailure(): String? {
        if (!result.exists()) return null
        val code = result.readText().trim().trimStart('\uFEFF')
        result.delete()
        return when (code) {
            "0", "3010" -> null   // 3010 は「再起動で完了」
            "1602" -> "インストールをキャンセルしました"
            "1618" -> "ほかのインストールが進行中のため、更新できませんでした。終わってから再度お試しください"
            else -> "インストールできませんでした（msiexec のコード $code）"
        }
    }

    private companion object {
        val WINDOWS_STEPS = """
            foreach (${'$'}id in ${'$'}env:VAULT_UP_PIDS.Split(',')) { Wait-Process -Id ${'$'}id -Timeout 60 -ErrorAction SilentlyContinue }
            ${'$'}p = Start-Process msiexec.exe -ArgumentList ('/i "' + ${'$'}env:VAULT_UP_MSI + '" /passive /norestart') -Wait -PassThru
            [IO.File]::WriteAllText(${'$'}env:VAULT_UP_RESULT, [string]${'$'}p.ExitCode)
            Start-Process -FilePath ${'$'}env:VAULT_UP_EXE
        """.trimIndent().lines().joinToString("; ")
    }
}

package ch.dri56.vault.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import org.jetbrains.skia.FontMgr

/**
 * 使う書体（先にあるものから）。名前で選ばないと、足りない字を OS が勝手に補い、漢字が中国語の字形になることがある。
 * どれも入っていなければ既定のまま
 */
private val JAPANESE = listOf(
    "Noto Sans JP", "Noto Sans CJK JP",   // 本人の PC にはどちらかを入れてある
    "Yu Gothic UI", "Meiryo UI", "BIZ UDPGothic", "IPAexGothic", "IPAGothic", "TakaoPGothic", "VL PGothic",
)

@OptIn(ExperimentalTextApi::class)
private val typography: Typography by lazy {
    val name = JAPANESE.firstOrNull { FontMgr.default.matchFamily(it).count() > 0 }
    if (name == null) Typography() else Typography(fontFamily = FontFamily(name))
}

@Composable
internal actual fun appTypography(): Typography = typography

package ch.dri56.vault.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import ch.dri56.vault.resources.Res
import ch.dri56.vault.resources.gen_interface_jp
import org.jetbrains.compose.resources.Font

/** 可変フォント（Gen Interface JP、OFL）から1つの太さを作る。既定の太さは Thin なので、必ず太さを渡す。[size] は字の大きさに合わせた形（opsz） */
@Composable
private fun face(weight: FontWeight, size: Float): Font = Font(
    Res.font.gen_interface_jp,
    weight,
    variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight), FontVariation.Setting("opsz", size)),
)

/** 字の書体と大きさ。Android・Windows・Linux で同じ。数字は幅をそろえる（tnum） */
@Composable
internal fun appTypography(): Typography {
    val text = FontFamily(face(FontWeight.Normal, 14f), face(FontWeight.Medium, 14f), face(FontWeight.SemiBold, 14f))
    val display = FontFamily(face(FontWeight.SemiBold, 32f))
    return remember(text, display) {
        val base = Typography()
        fun TextStyle.to(size: Int, line: Int, weight: FontWeight, family: FontFamily = text, spacing: TextUnit = 0.sp) = copy(
            fontFamily = family, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = spacing, fontFeatureSettings = "tnum",
        )
        fun TextStyle.title() = to(28, 36, FontWeight.SemiBold, display, (-0.01).em).copy(lineBreak = LineBreak.Heading)
        base.copy(
            displayLarge = base.displayLarge.title(), displayMedium = base.displayMedium.title(), displaySmall = base.displaySmall.title(),
            headlineLarge = base.headlineLarge.title(), headlineMedium = base.headlineMedium.title(), headlineSmall = base.headlineSmall.title(),
            titleLarge = base.titleLarge.to(20, 28, FontWeight.SemiBold).copy(lineBreak = LineBreak.Heading),
            titleMedium = base.titleMedium.to(16, 24, FontWeight.SemiBold),
            titleSmall = base.titleSmall.to(14, 20, FontWeight.SemiBold),
            bodyLarge = base.bodyLarge.to(16, 24, FontWeight.Normal),
            bodyMedium = base.bodyMedium.to(14, 20, FontWeight.Normal),
            bodySmall = base.bodySmall.to(12, 16, FontWeight.Medium),
            labelLarge = base.labelLarge.to(14, 20, FontWeight.Medium),
            labelMedium = base.labelMedium.to(12, 16, FontWeight.Medium),
            labelSmall = base.labelSmall.to(12, 16, FontWeight.Medium),
        )
    }
}

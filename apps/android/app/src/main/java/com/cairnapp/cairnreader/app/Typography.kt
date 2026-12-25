package com.cairnapp.cairnreader.app

import android.content.res.AssetManager
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * The brand faces of the app's own text: the iOS app's font files, packaged as assets. The article body's
 * face, Atkinson Hyperlegible Next, is loaded by `reader.css`.
 */
enum class BrandFont(val file: String, val weight: FontWeight) {
    Inter("Inter_400Regular.ttf", FontWeight.Normal),
    InterMedium("Inter_500Medium.ttf", FontWeight.Medium),
    InterSemiBold("Inter_600SemiBold.ttf", FontWeight.SemiBold),
    InterBold("Inter_700Bold.ttf", FontWeight.Bold),
    CrimsonPro("CrimsonPro_400Regular.ttf", FontWeight.Normal),
    CrimsonProMedium("CrimsonPro_500Medium.ttf", FontWeight.Medium),
    CrimsonProSemiBold("CrimsonPro_600SemiBold.ttf", FontWeight.SemiBold),
    CrimsonProBold("CrimsonPro_700Bold.ttf", FontWeight.Bold),
    ;

    fun font(assets: AssetManager): Font = Font(file, assets, weight)
}

/**
 * The roles of the iOS app's `Typography.swift` as Material's, so components pick them up. The sizes are
 * Material's own, which are the iOS ones:
 *
 * | iOS                                    | Material         |
 * |----------------------------------------|------------------|
 * | `wordmark`                             | `displayLarge` (56 sp) |
 * | `largeTitle`                           | `headlineLarge` (32 sp) |
 * | the bars' large title                  | `headlineMedium` (28 sp) |
 * | `title`                                | `headlineSmall` (24 sp) |
 * | the bars' inline title                 | `titleLarge` (22 sp) |
 * | `body`, inherited without a style      | `bodyLarge` (16 sp) |
 * | `bodyBold`                             | `titleMedium` (16 sp) |
 * | `subheadline`                          | `bodyMedium` (14 sp) |
 * | `caption`                              | `bodySmall` (12 sp) |
 * | tab bar items                          | `labelMedium` (12 sp) |
 */
fun cairnTypography(assets: AssetManager): Typography {
    val inter = FontFamily(BrandFont.entries.filter { it.name.startsWith("Inter") }.map { it.font(assets) })
    val crimsonPro = FontFamily(BrandFont.entries.filter { it.name.startsWith("Crimson") }.map { it.font(assets) })
    // Material's letter spacing is tuned for Roboto.
    fun TextStyle.brand(family: FontFamily, weight: FontWeight) =
        copy(fontFamily = family, fontWeight = weight, letterSpacing = 0.sp)

    return Typography().run {
        copy(
            displayLarge = displayLarge.brand(crimsonPro, FontWeight.Bold),
            displayMedium = displayMedium.brand(crimsonPro, FontWeight.Bold),
            displaySmall = displaySmall.brand(crimsonPro, FontWeight.Bold),
            headlineLarge = headlineLarge.brand(crimsonPro, FontWeight.Bold),
            headlineMedium = headlineMedium.brand(inter, FontWeight.Bold),
            headlineSmall = headlineSmall.brand(crimsonPro, FontWeight.SemiBold),
            titleLarge = titleLarge.brand(inter, FontWeight.SemiBold),
            titleMedium = titleMedium.brand(inter, FontWeight.Bold),
            titleSmall = titleSmall.brand(inter, FontWeight.Medium),
            bodyLarge = bodyLarge.brand(inter, FontWeight.Normal),
            bodyMedium = bodyMedium.brand(inter, FontWeight.Normal),
            bodySmall = bodySmall.brand(inter, FontWeight.Normal),
            labelLarge = labelLarge.brand(inter, FontWeight.Medium),
            labelMedium = labelMedium.brand(inter, FontWeight.Medium),
            labelSmall = labelSmall.brand(inter, FontWeight.Medium),
        )
    }
}

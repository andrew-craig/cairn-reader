package com.cairnapp.cairnreader

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import androidx.annotation.ColorRes
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.contentColorFor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.app.BrandFont
import com.cairnapp.cairnreader.app.CairnColors
import com.cairnapp.cairnreader.app.DarkColors
import com.cairnapp.cairnreader.app.LightColors
import com.cairnapp.cairnreader.app.materialColors
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every token in design/tokens/colors.json is in the generated Colors.kt and colors.xml with its light and
 * dark value. The test reads the source palette (unit tests run in the module's directory) instead of a
 * hand-kept list of names.
 */
@RunWith(AndroidJUnit4::class)
class DesignTokenTests {
    private val app = ApplicationProvider.getApplicationContext<Context>()

    private fun palette(mode: String): Map<String, String> =
        Json.parseToJsonElement(File("../../../design/tokens/colors.json").readText())
            .jsonObject.getValue(mode).jsonObject
            .mapValues { it.value.jsonObject.getValue("\$value").jsonPrimitive.content.uppercase() }

    @Test
    fun everyTokenResolves() {
        assertEquals(palette("light"), hexByName(LightColors))
        assertEquals(palette("dark"), hexByName(DarkColors))
    }

    @Test
    fun xmlColorsResolve() = assertXmlColors(palette("light"))

    @Test
    @Config(qualifiers = "night")
    fun xmlColorsResolveAtNight() = assertXmlColors(palette("dark"))

    private fun assertXmlColors(palette: Map<String, String>) {
        assertEquals(palette["background"], xmlHex(R.color.background))
        assertEquals(palette["brand"], xmlHex(R.color.brand))
    }

    // Native graphics, because Robolectric's default mode does not read the font files.
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun fontsLoad() {
        val default = width(Typeface.DEFAULT)
        for (font in BrandFont.entries) {
            assertNotEquals(font.name, default, width(Typeface.createFromAsset(app.assets, font.file)))
        }
    }

    private fun width(typeface: Typeface) = Paint().apply {
        textSize = 100f
        this.typeface = typeface
    }.measureText("Cairn Reader")

    /** WCAG AA (4.5:1) for the pairs that components draw text with. */
    @Test
    fun themeTextIsReadable() {
        for (colors in listOf(LightColors, DarkColors)) {
            val scheme = materialColors(colors)
            for ((name, text, fill) in textPairs(scheme)) {
                val ratio = contrast(text, fill)
                assertTrue("$name: $ratio", ratio >= 4.5)
            }
        }
    }

    /** Sheets, menus and dialogs look their content colour up by their container's value. */
    @Test
    fun textOnCardsIsNotAnotherRolesColor() {
        for (colors in listOf(LightColors, DarkColors)) {
            assertEquals(colors.text, materialColors(colors).run { contentColorFor(surfaceContainerLow) })
        }
    }

    private fun textPairs(scheme: ColorScheme) = with(scheme) {
        val surfaces = listOf(
            surface, surfaceVariant, surfaceContainerLow, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest,
        )
        surfaces.flatMap {
            listOf(Triple("onSurface", onSurface, it), Triple("onSurfaceVariant", onSurfaceVariant, it))
        } + listOf(
            Triple("onPrimary", onPrimary, primary),
            Triple("onPrimaryContainer", onPrimaryContainer, primaryContainer),
            Triple("onSecondary", onSecondary, secondary),
            Triple("onSecondaryContainer", onSecondaryContainer, secondaryContainer),
            Triple("onTertiary", onTertiary, tertiary),
            Triple("onTertiaryContainer", onTertiaryContainer, tertiaryContainer),
            Triple("onError", onError, error),
            Triple("onErrorContainer", onErrorContainer, errorContainer),
            Triple("error on surface", error, surface),
            Triple("inverseOnSurface", inverseOnSurface, inverseSurface),
            Triple("inversePrimary", inversePrimary, inverseSurface),
        )
    }

    private fun contrast(a: Color, b: Color): Double {
        val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
        return (light + 0.05) / (dark + 0.05)
    }

    private fun xmlHex(@ColorRes id: Int) = hex(app.getColor(id))

    /** The generated class's fields by name. A `Color` field is stored as its packed `ULong`. */
    private fun hexByName(colors: CairnColors): Map<String, String> =
        CairnColors::class.java.declaredFields
            .filter { it.type == Long::class.java }
            .associate { it.isAccessible = true; it.name to hex(Color(it.getLong(colors).toULong()).toArgb()) }

    /** '#RRGGBB', or '#RRGGBBAA' when not opaque, matching colors.json. */
    private fun hex(argb: Int): String {
        val rgb = "#%06X".format(argb and 0xFFFFFF)
        val alpha = argb ushr 24
        return if (alpha == 0xFF) rgb else rgb + "%02X".format(alpha)
    }
}

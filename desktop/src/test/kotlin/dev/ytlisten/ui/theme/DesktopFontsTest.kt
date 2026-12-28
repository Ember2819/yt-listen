package dev.ytlisten.ui.theme

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopFontsTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)

    private fun width(text: String, style: TextStyle) = measurer.measure(text, style.copy(fontSize = 200.sp)).size.width

    @Test fun everyWeightIsItsOwnCutOfGeist() {
        val widths = listOf(400, 500, 550, 600, 650, 700, 800).map {
            width("Listening history", TextStyle(fontFamily = Geist, fontWeight = FontWeight(it)))
        }
        assertEquals(widths.toString(), widths.size, widths.distinct().size)
        assertTrue(widths.toString(), widths == widths.sorted())
    }

    @Test fun figuresInGeistMonoLineUp() {
        assertEquals(width("1:11", SlateType().mono), width("8:08", SlateType().mono))
    }
}

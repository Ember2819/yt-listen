package dev.ytlisten.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopAppearanceTest {
    private fun portal(scheme: Int, animations: Boolean = true, reducedMotion: Int = 0) = """
           array [
              dict entry(
                 org.gnome.desktop.interface            array [
                       dict entry(
                          enable-animations                variant                   boolean $animations
                       )
                       dict entry(
                          color-scheme                variant                   prefer-dark
                       )
                 ]
              )
              dict entry(
                 org.freedesktop.appearance            array [
                       dict entry(
                          color-scheme                variant                   uint32 $scheme
                       )
                       dict entry(
                          reduced-motion                variant                   uint32 $reducedMotion
                       )
                 ]
              )
           ]
    """

    @Test fun readsTheSettingsPortal() {
        assertEquals(SystemAppearance(dark = true), linuxAppearance(portal(scheme = 1)))
        // The portal's own setting beats GNOME's.
        assertEquals(SystemAppearance(dark = false), linuxAppearance(portal(scheme = 2)))
        assertTrue(linuxAppearance(portal(scheme = 1, animations = false)).reduceMotion)
        assertTrue(linuxAppearance(portal(scheme = 1, reducedMotion = 1)).reduceMotion)
    }

    @Test fun readsGsettingsWithoutAPortal() {
        val text = "org.gnome.desktop.interface color-scheme 'prefer-dark'\norg.gnome.desktop.interface enable-animations false\n"
        assertEquals(SystemAppearance(dark = true, reduceMotion = true), linuxAppearance(text))
        assertEquals(SystemAppearance(), linuxAppearance("org.gnome.desktop.interface color-scheme 'default'\n"))
        assertEquals(SystemAppearance(), linuxAppearance(""))
    }

    @Test fun readsWindowsPreferences() {
        assertFalse(windowsReduceMotion("    UserPreferencesMask    REG_BINARY    9E1E078012000000\r\n"))
        assertTrue(windowsReduceMotion("    UserPreferencesMask    REG_BINARY    9012038010000000\r\n"))
        assertFalse(windowsReduceMotion(""))
    }
}

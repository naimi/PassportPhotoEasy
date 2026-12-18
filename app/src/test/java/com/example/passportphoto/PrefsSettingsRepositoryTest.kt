package com.example.passportphoto

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrefsSettingsRepositoryTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private fun repository() = PrefsSettingsRepository(ctx)

    @Test fun `defaults on first launch`() {
        assertEquals(SPECS.first(), repository().loadSpec())
        assertFalse(repository().voice)
        assertTrue(repository().autoCapture)
    }

    @Test fun `choices are remembered`() {
        repository().run { saveSpec(STANDARD_35X45); voice = true; autoCapture = false }
        assertEquals(STANDARD_35X45, repository().loadSpec())
        assertTrue(repository().voice)
        assertFalse(repository().autoCapture)
    }

    @Test fun `names stored by earlier versions still work`() {
        prefs.edit().putString("spec", "Indian passport (abroad)").commit()
        assertEquals(INDIA_PASSPORT_ABROAD, repository().loadSpec())
        prefs.edit().putString("spec", "US passport").commit()
        assertEquals(US_PASSPORT, repository().loadSpec())
        prefs.edit().putString("spec", "no such size").commit()
        assertEquals(SPECS.first(), repository().loadSpec())
    }
}

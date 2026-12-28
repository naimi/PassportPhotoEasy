package com.example.passportphoto.data

import android.content.Context
import com.example.passportphoto.model.INDIA_PASSPORT_ABROAD
import com.example.passportphoto.model.SPECS
import com.example.passportphoto.model.STANDARD_35X45
import com.example.passportphoto.model.US_PASSPORT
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
        for (old in listOf("Indian passport (abroad)", "India – Passport & OCI card")) {
            prefs.edit().putString("spec", old).commit()
            assertEquals(INDIA_PASSPORT_ABROAD, repository().loadSpec())
        }
        for (old in listOf("US passport", "US passport, visa & green card")) {
            prefs.edit().putString("spec", old).commit()
            assertEquals(US_PASSPORT, repository().loadSpec())
        }
        prefs.edit().putString("spec", "no such size").commit()
        assertEquals(SPECS.first(), repository().loadSpec())
    }
}

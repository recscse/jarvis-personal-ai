package com.jarvis.core.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NeuralVoiceCatalogTest {
    @Test
    fun `default voice is the calm British male`() {
        assertEquals("bm_george", NeuralVoiceCatalog.default.id)
        assertEquals(26, NeuralVoiceCatalog.default.sid)
    }

    @Test
    fun `preference names round trip`() {
        NeuralVoiceCatalog.ENGLISH.forEach { voice ->
            assertEquals(voice, NeuralVoiceCatalog.byPrefName(voice.prefName))
        }
        assertNull(NeuralVoiceCatalog.byPrefName(null))
        assertNull(NeuralVoiceCatalog.byPrefName("en-us-x-tpd-local"))
        assertNull(NeuralVoiceCatalog.byPrefName("kokoro:nobody"))
    }

    @Test
    fun `speaker ids are unique`() {
        val ids = NeuralVoiceCatalog.ENGLISH.map { it.sid } + NeuralVoiceCatalog.HINDI_MALE.sid + NeuralVoiceCatalog.HINDI_FEMALE.sid
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `devanagari text is detected`() {
        assertTrue(NeuralVoiceCatalog.isHindi("आपके तीन नए संदेश हैं"))
        assertTrue(NeuralVoiceCatalog.isHindi("Call माँ now"))
        assertFalse(NeuralVoiceCatalog.isHindi("You have three new messages"))
        assertFalse(NeuralVoiceCatalog.isHindi("aapke teen naye sandesh hain"))
    }

    @Test
    fun `hindi sentences use the hindi voice of the same gender`() {
        val george = NeuralVoiceCatalog.default
        val emma = NeuralVoiceCatalog.byPrefName("kokoro:bf_emma")
        assertNotNull(emma)
        assertEquals(NeuralVoiceCatalog.HINDI_MALE, NeuralVoiceCatalog.voiceFor("नमस्ते", george))
        assertEquals(NeuralVoiceCatalog.HINDI_FEMALE, NeuralVoiceCatalog.voiceFor("नमस्ते", emma))
        assertEquals(george, NeuralVoiceCatalog.voiceFor("Hello", george))
    }
}

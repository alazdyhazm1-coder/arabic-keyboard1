package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipHashKey
import com.arabicsmart.keyboard.clip.ClipHasher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClipHasherTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val keyA = ByteArray(32) { 1 }
    private val keyB = ByteArray(32) { 2 }

    @Test
    fun sameKeyAndSameTextGiveTheSameHash() {
        val h = ClipHasher(keyA)

        assertEquals(h.hash("\u0645\u0631\u062D\u0628\u0627"), h.hash("\u0645\u0631\u062D\u0628\u0627"))
    }

    @Test
    fun differentTextsDiffer() {
        val h = ClipHasher(keyA)

        assertNotEquals(h.hash("a"), h.hash("b"))
    }

    @Test
    fun differentKeysGiveDifferentHashes() {
        assertNotEquals(ClipHasher(keyA).hash("a"), ClipHasher(keyB).hash("a"))
    }

    @Test
    fun hashIsSixtyFourHexCharacters() {
        val hash = ClipHasher(keyA).hash("a")

        assertEquals(64, hash.length)
        assertTrue(hash.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun installKeyIsCreatedOnceAndReused() {
        val root = tmp.newFolder("clips")
        val first = ClipHashKey.load(root)
        val second = ClipHashKey.load(root)

        assertEquals(ClipHasher.KEY_BYTES, first.size)
        assertTrue(first.contentEquals(second))
    }
}

package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipPaths
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClipPathsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun nestedFileIsInside() {
        val parent = tmp.newFolder("no_backup")
        val child = File(parent, "clips/clips.db")

        assertTrue(ClipPaths.isInside(parent, child))
    }

    @Test
    fun siblingFolderIsNotInside() {
        val parent = tmp.newFolder("no_backup")
        val other = tmp.newFolder("databases")

        assertFalse(ClipPaths.isInside(parent, File(other, "clips.db")))
    }

    @Test
    fun dotDotEscapeIsNotInside() {
        val parent = tmp.newFolder("no_backup")
        tmp.newFolder("databases")

        assertFalse(ClipPaths.isInside(parent, File(parent, "../databases/clips.db")))
    }

    @Test
    fun prefixLookalikeFolderIsNotInside() {
        val parent = tmp.newFolder("no_backup")
        val lookalike = tmp.newFolder("no_backup_extra")

        assertFalse(ClipPaths.isInside(parent, File(lookalike, "clips.db")))
    }
}

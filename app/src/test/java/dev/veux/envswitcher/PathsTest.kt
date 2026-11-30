package dev.veux.envswitcher

import dev.veux.envswitcher.core.Paths
import org.junit.Assert.assertEquals
import org.junit.Test

class PathsTest {

    private val files = "/data/user/0/dev.veux.envswitcher/files"
    private val external = "/storage/emulated/0/Android/data/dev.veux.envswitcher/files"

    @Test
    fun `expands the FILES placeholder`() {
        assertEquals(
            "$files/envs/alpine",
            Paths.expand("\${FILES}/envs/alpine", files, external),
        )
    }

    @Test
    fun `expands the EXTERNAL placeholder`() {
        assertEquals(
            "$external/envs/x",
            Paths.expand("\${EXTERNAL}/envs/x", files, external),
        )
    }

    @Test
    fun `keeps absolute paths untouched`() {
        assertEquals(
            "/data/local/tmp/envswitcher/gsi-aosp13",
            Paths.expand("/data/local/tmp/envswitcher/gsi-aosp13", files, external),
        )
    }

    @Test
    fun `expands every occurrence`() {
        assertEquals(
            "$files/a:$files/b",
            Paths.expand("\${FILES}/a:\${FILES}/b", files, external),
        )
    }
}

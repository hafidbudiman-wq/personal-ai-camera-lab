package id.camlab.camera

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class UpdateTest {
    private val sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad" // "abc"

    @Test fun parsesVersionFile() {
        val i = Update.parse("{\"versionCode\":3,\"versionName\":\"0.4.0\",\"sha256\":\"$sha\",\"notes\":\"Baru\"}")
        assertEquals(3, i.versionCode); assertEquals("0.4.0", i.versionName); assertEquals(sha, i.sha256); assertEquals("Baru", i.notes)
        assertThrows(IllegalArgumentException::class.java) { Update.parse("{\"versionCode\":3,\"versionName\":\"x\",\"sha256\":\"abc\"}") }
    }

    @Test fun copyReturnsChecksumAndProgress() {
        val out = ByteArrayOutputStream(); val seen = mutableListOf<Int>()
        assertEquals(sha, Update.copy("abc".byteInputStream(), out, 3) { seen += it })
        assertEquals("abc", out.toString()); assertEquals(listOf(100), seen)
    }
}

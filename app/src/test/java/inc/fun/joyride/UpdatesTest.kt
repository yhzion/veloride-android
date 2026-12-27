package inc.`fun`.joyride

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class UpdatesTest {
    private val sum = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824" // of "hello"

    private fun manifest(version: String = "0.3.1", code: String = "31", sha256: String = sum) =
        """{"version":"$version","code":$code,"sha256":"$sha256","notes":" It listens. "}"""

    @Test fun manifestNamesAVersionOfThisRepositoryOnly() {
        val found = release(manifest())!!
        assertEquals("https://github.com/yhzion/veloride-android/releases/download/v0.3.1/veloride-0.3.1.apk", found.url)
        assertEquals(31, found.code)
        assertEquals("It listens.", found.notes)
    }

    @Test fun anythingElseIsNoManifest() {
        for (other in listOf("", "<html>", "{}", manifest(version = "0.3.1/../../x"), manifest(version = "1"), manifest(code = "0"),
            manifest(code = "\"new\""), manifest(sha256 = "abc"), manifest(sha256 = sum.uppercase()))) assertNull(other, release(other))
    }

    private fun copy(text: String, sha256: String = sum, most: Long = 100): String {
        val out = ByteArrayOutputStream()
        copyChecked(text.byteInputStream(), out, sha256, most) {}
        return out.toString()
    }

    @Test fun onlyTheFileWithTheChecksumIsTaken() {
        assertEquals("hello", copy("hello"))
        assertThrows(Untrusted::class.java) { copy("hellO") }
        assertThrows(Untrusted::class.java) { copy("") }
        assertThrows(Untrusted::class.java) { copy("hello", most = 4) }
    }
}

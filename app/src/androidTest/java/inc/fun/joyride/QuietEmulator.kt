package inc.`fun`.joyride

import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.runner.Description
import org.junit.runner.notification.RunListener

/**
 * Turns off the Google apps that set themselves up for minutes on a new emulator. On the shared machines of CI they leave
 * so little time that Joy doesn't get a picture of the screen before her time limit. Only for an emulator that is thrown
 * away: `-e listener inc.fun.joyride.QuietEmulator`.
 * `com.google.android.as` stays: Android's language detector needs it.
 */
class QuietEmulator : RunListener() {
    override fun testRunStarted(description: Description) {
        check(Build.HARDWARE == "ranchu") { "for an emulator only" }
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        for (name in listOf("gms", "googlequicksearchbox", "gm", "calendar", "youtube", "apps.youtube.music", "apps.docs", "apps.maps", "apps.messaging",
            "apps.photos", "apps.wellbeing").map { "com.google.android.$it" } + "com.android.vending")
            ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("pm disable-user --user 0 $name")).use { it.readBytes() }
    }
}

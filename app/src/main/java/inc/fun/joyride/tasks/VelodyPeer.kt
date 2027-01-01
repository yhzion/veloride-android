package inc.`fun`.joyride.tasks

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import inc.`fun`.joyride.skydive.Handoff
import inc.`fun`.joyride.skydive.taskText

internal object VelodyPeer {
    private const val OWN = "io.github.yhzion.veloride"
    private const val PEER = "io.github.yhzion.velody"
    private const val PIN = "1d4afe750623a88561194ccb77d6611c93bbc1c9844335b23a70235c7d9f86ba"
    private val certificate = ByteArray(32) { PIN.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    private val id = Regex("[0-9a-f]{32}")

    /** A forwarder can inherit the result target, but not the identity of the launcher. */
    fun trusted(own: String, target: String?, launcher: String?, signed: (ByteArray) -> Boolean, sameSigner: () -> Boolean): Boolean =
        target != null && launcher == target && signedPeer(own, target, signed, sameSigner)

    private fun signedPeer(own: String, target: String, signed: (ByteArray) -> Boolean, sameSigner: () -> Boolean): Boolean {
        return when (own) {
            OWN -> target == PEER && signed(certificate)
            "$OWN.debug" -> target == "$PEER.debug" && sameSigner()
            else -> false
        }
    }

    fun caller(activity: Activity): String? = try {
        val target = activity.callingPackage
        val own = activity.packageName
        val pm = activity.packageManager
        target?.takeIf { peer ->
            trusted(own, peer, activity.launchedFromPackage,
                signed = { pm.hasSigningCertificate(peer, it, PackageManager.CERT_INPUT_SHA256) },
                sameSigner = { pm.checkSignatures(own, peer) == PackageManager.SIGNATURE_MATCH }) &&
                activity.launchedFromUid == pm.getPackageUid(peer, 0)
        }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    fun matches(context: Context, client: String): Boolean = try {
        val pm = context.packageManager
        val own = context.packageName
        signedPeer(own, client,
            signed = { pm.hasSigningCertificate(client, it, PackageManager.CERT_INPUT_SHA256) },
            sameSigner = { pm.checkSignatures(own, client) == PackageManager.SIGNATURE_MATCH })
    } catch (_: RuntimeException) {
        false
    }

    class Question(val handoff: Handoff, val spoken: Boolean)

    fun question(client: String, version: Any?, text: Any?, launch: Any?, spoken: Any?): Question? {
        if (version != 1 || text !is String || !taskText(text) || launch !is String || !id.matches(launch) || spoken !is Boolean) return null
        return Question(Handoff(text, client, launch), spoken)
    }

    @Suppress("DEPRECATION")
    fun parse(intent: Intent, own: String, client: String): Question? {
        if (intent.action != "$OWN.action.HAND_OFF_TASK" || intent.`package` != own || !intent.hasCategory(Intent.CATEGORY_DEFAULT) ||
            intent.flags and (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null
        val fields = intent.extras ?: return null
        if (fields.size() != 4) return null
        return question(client, fields.get("v"), fields.get("text"), fields.get("launch"), fields.get("spoken"))
    }
}

package inc.`fun`.joyride.tasks

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import inc.`fun`.joyride.skydive.Review
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun Review.Guide.details() = buildString {
    append("Decline if the client asks for another task or broader access.\n\nOriginal task:\n$goal")
    approved.forEachIndexed { index, text -> append("\n\nApproved clarification ${index + 1}:\n$text") }
    append("\n\nNew clarification:\n$addition")
}

internal class TaskApproval(private val owner: ComponentActivity) {
    private var dialog: AlertDialog? = null
    private var watch: Job? = null

    fun resume() {
        watch = owner.lifecycleScope.launch {
            TextTask.review.collect { pending ->
                dialog?.dismiss()
                dialog = pending?.let(::confirm)
            }
        }
    }

    fun pause() {
        watch?.cancel()
        dialog?.dismiss()
        dialog = null
    }

    private fun confirm(pending: Review): AlertDialog {
        val (title, details, action) = when (pending) {
            is Review.Start -> Triple("Allow this task?", "The task starts from Home. Check the account, destination and privacy before allowing it.\n\n${pending.goal}", "Allow once")
            is Review.Guide -> Triple("Clarify this task?", pending.details(), "Allow clarification")
            is Review.Share -> Triple("Share this answer?", "The linked client will receive the exact text below. Decline if it contains private or unrelated details.\n\n${pending.answer}", "Share answer")
        }
        return AlertDialog.Builder(owner).setTitle(title).setMessage(details)
            .setNegativeButton("Decline") { _, _ -> TextTask.decide(pending, false) }
            .setPositiveButton(action) { _, _ ->
                if (TextTask.canDecide(pending)) {
                    val ready = when (pending) {
                        is Review.Start -> leaveForHome()
                        is Review.Guide -> owner.moveTaskToBack(true)
                        is Review.Share -> true
                    }
                    TextTask.decide(pending, ready)
                }
            }
            .setOnCancelListener { TextTask.decide(pending, false) }.create().secure()
    }

    private fun leaveForHome(): Boolean = try {
        owner.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

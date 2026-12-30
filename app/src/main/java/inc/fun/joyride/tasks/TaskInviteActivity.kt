package inc.`fun`.joyride.tasks

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import inc.`fun`.joyride.skydive.Ride
import inc.`fun`.joyride.skydive.SkydiveWindows
import inc.`fun`.joyride.skydive.TaskServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only the private menu can start pairing. No session material is saved across recreation. */
class TaskInviteActivity : ComponentActivity() {
    private var prepared: TextTask? = null
    private var page: AlertDialog? = null
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val grant = result.data
        if (result.resultCode == RESULT_OK && grant != null && prepared?.share(grant) == true) {
            prepared = null
            Toast.makeText(this, "Return to Veloride to review the request.", Toast.LENGTH_LONG).show()
        } else Toast.makeText(this, "Screen sharing did not start.", Toast.LENGTH_LONG).show()
        finish()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (state != null || Ride.active || SkydiveWindows.instance == null) {
            finish()
            return
        }
        page = AlertDialog.Builder(this).setTitle("Text task")
            .setMessage("Choose where the client is running. Allow just one task, for up to 10 minutes. The microphone stays off. Review the request and each change here before anything runs.")
            .setPositiveButton("This phone") { _, _ -> prepare(false) }
            .setNegativeButton("Another phone") { _, _ -> prepare(true) }
            .setNeutralButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }.create().secure()
    }

    private fun prepare(remote: Boolean) {
        lifecycleScope.launch {
            var opened: TaskServer? = null
            try {
                withContext(Dispatchers.IO) { opened = TaskServer.open(applicationContext, remote) }
                if (isFinishing || isDestroyed || Ride.active) return@launch finish()
                val task = TextTask(applicationContext, checkNotNull(opened))
                prepared = task
                opened = null
                offer(task, remote)
                delay(90_000)
                if (prepared === task) finish()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                val notice = if (remote) "Check the system Tailscale VPN and try again." else "Could not prepare the invitation."
                Toast.makeText(this@TaskInviteActivity, notice, Toast.LENGTH_LONG).show()
                finish()
            } finally {
                opened?.close()
            }
        }
    }

    private fun offer(task: TextTask, remote: Boolean) {
        val invitation = task.invitation()
        val warning = if (remote) "Transfer this privately to the client on your other phone." else "Copy this for the client on this phone."
        val dialog = AlertDialog.Builder(this).setTitle("One-time invitation")
            .setMessage("$warning Only the first client can use it. It expires after 90 seconds of inactivity. Start sharing before sending a task.\n\n$invitation")
            .setNeutralButton("Copy", null)
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setPositiveButton("Share screen") { _, _ ->
                val manager = getSystemService(MediaProjectionManager::class.java)!!
                val request = if (Build.VERSION.SDK_INT >= 34)
                    manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                else manager.createScreenCaptureIntent()
                consent.launch(request)
            }
            .setOnCancelListener { finish() }.create().secure()
        page = dialog
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val clip = ClipData.newPlainText("Private invitation", invitation)
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
            getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(clip)
        }
    }

    override fun onDestroy() {
        page?.dismiss()
        prepared?.closed()
        super.onDestroy()
    }
}

internal fun AlertDialog.secure(): AlertDialog = apply {
    window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    setCanceledOnTouchOutside(false)
    show()
    for (which in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) {
        val button = getButton(which) ?: continue
        button.filterTouchesWhenObscured = true
        button.isEnabled = false
        button.postDelayed({ if (isShowing) button.isEnabled = true }, 1000)
    }
}

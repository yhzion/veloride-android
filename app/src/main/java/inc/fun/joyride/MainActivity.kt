package inc.`fun`.joyride

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.StatusBarManager
import android.content.*
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Icon
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.text.Editable
import android.text.TextWatcher
import android.view.*
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.animation.DecelerateInterpolator
import android.widget.*
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import inc.`fun`.joyride.art.*
import inc.`fun`.joyride.skydive.Ride
import inc.`fun`.joyride.skydive.SkydiveWindows
import inc.`fun`.joyride.tasks.TaskApproval
import inc.`fun`.joyride.tasks.TaskInviteActivity
import kotlinx.coroutines.*

open class MainActivity internal constructor(
    private val tailnet: TailnetConnection,
    private val openLogin: (MainActivity, TailnetState.NeedsLogin) -> Unit
) : ComponentActivity() {
    constructor() : this(Tailnet, MainActivity::openTailnetPage)

    private enum class Page { WELCOME, TAILNET, MODEL, ACCESS, HOME, UPDATES, DECISIONS }
    // Setting up sends nothing of the owner's to be replayed.
    private val server by lazy { ModelServer(applicationContext, null) }
    private val setup by lazy { getSharedPreferences("setup", MODE_PRIVATE) }
    private val live get() = Ride.active
    private val connected get() = SkydiveWindows.instance != null
    private val controls by lazy { ComponentName(this, SkydiveWindows::class.java) }
    private val accessGuide = AccessGuide.current()
    // A service can still be enabled while Android is rebinding it after an update.
    private val controlsEnabled get() = connected || isServiceEnabled(contentResolver, controls)
    private val controlsWait = ControlsWait()
    private val main = Handler(Looper.getMainLooper())
    private val reconnectTimeout = Runnable { refresh() }
    private val back = OnBackInvokedCallback { goBack() }
    private lateinit var container: ScrollView
    private lateinit var pages: FrameLayout
    private var columnPad = 0
    private val current get() = pages.getChildAt(pages.childCount - 1)
    private lateinit var page: Page
    private var unwrapped = false
    private var tailnetUpdates: Job? = null
    private var versionUpdates: Job? = null
    private var openUpdates = false
    private enum class AccessStep { INTRO, GUIDE, RETRY }
    private var accessStep = AccessStep.INTRO
    private var widgetStart = false
    private var offerWidget = false
    private var pendingStart = false
    private var popup: PopupMenu? = null
    private var dialog: AlertDialog? = null
    private var testingDecision: Job? = null
    private var testingModel: Job? = null
    private val approval = TaskApproval(this)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        container = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            // Neither a server address nor a request is for a password manager to fill or save.
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            setOnApplyWindowInsetsListener { v, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                columnPad = ((windowManager.currentWindowMetrics.bounds.width() - safe.left - safe.right - dp(COLUMN_WIDTH_DP)) / 2).coerceAtLeast(0)
                applyColumnPadding()
                insets
            }
        }
        pages = FrameLayout(this)
        container.addView(pages, MATCH_PARENT, MATCH_PARENT)
        setContentView(container)
        unwrapped = state?.getBoolean("unwrapped") == true
        accessStep = state?.getString("accessStep")?.let(AccessStep::valueOf) ?: AccessStep.INTRO
        pendingStart = state?.getBoolean("pendingStart") == true
        controlsWait.deadline = state?.getLong("controlsDeadline") ?: 0L
        widgetStart = state?.getBoolean("widgetStart") ?: isWidgetStart(intent)
        val saved = state?.getString("page")?.let(Page::valueOf)
        show(when {
            live -> Page.HOME
            saved != null -> saved
            state == null && intent.action == UPDATES -> Page.UPDATES
            !setup.getBoolean("welcomed", false) -> Page.WELCOME
            // Once set up, Home stays home: Start leads to whatever is missing.
            setup.getBoolean("finished", false) -> Page.HOME
            else -> nextSetupPage()
        })
        Updates.appOpened(this)
    }

    private fun nextSetupPage() = when {
        !tailnet.enabled(this) -> Page.TAILNET
        !server.ready -> Page.MODEL
        !setup.getBoolean("finished", false) -> Page.ACCESS
        else -> Page.HOME
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("page", page.name)
        out.putBoolean("unwrapped", (current as? WelcomeView)?.unwrapped ?: unwrapped)
        out.putString("accessStep", accessStep.name)
        out.putBoolean("widgetStart", widgetStart)
        out.putBoolean("pendingStart", pendingStart)
        out.putLong("controlsDeadline", controlsWait.deadline)
    }

    private fun show(next: Page, rebuild: Boolean = false) {
        if (::page.isInitialized && page == next && !rebuild) return
        testingModel?.cancel()
        offerWidget = false
        page = next
        val intro = (current as? WelcomeView)?.takeIf {
            next == Page.TAILNET && it.width > 0 && ValueAnimator.areAnimatorsEnabled()
        }
        if (intro == null) pages.removeAllViews()
        val screen = when (next) {
            Page.WELCOME -> WelcomeView(this, unwrapped) {
                unwrapped = true
                setup.edit().putBoolean("welcomed", true).apply()
                show(Page.TAILNET)
            }
            Page.TAILNET -> SetupView(this, false, ::goBack, ::tailnetPrimary, ::tailnetOther)
            Page.MODEL -> ModelView(this, ::goBack, ::connectServer) { show(nextSetupPage()) }
                .apply { fill(server.origin, server.hasKey) }
            Page.DECISIONS -> DecisionView(this, server.decisionServer?.origin, ::goBack, ::changeDecision)
            Page.ACCESS -> SetupView(this, true, ::goBack, ::enableAccess, ::skip)
            Page.HOME -> HomeView(this, { if (live) Ride.end() else startRide() }, ::options) {
                browse(Uri.parse("https://discord.gg/qYBbGmwBhr"))
            }
            Page.UPDATES -> {
                UpdateCheck.forget(this)
                UpdatesView(this, ::goBack, ::getUpdate)
            }
        }
        // A key must not end up in a screenshot, also not in one this app takes itself.
        if (next == Page.MODEL || next == Page.DECISIONS) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        applyColumnPadding()
        pages.addView(screen, MATCH_PARENT, MATCH_PARENT)
        if (intro != null) {
            // Cover the greeting in place. Joy stays at his final pose until the new page passes.
            intro.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            screen.setBackgroundColor(Color.BLACK)
            screen.translationX = intro.width.toFloat()
            screen.animate().translationX(0f).setDuration(300).setInterpolator(DecelerateInterpolator())
                .withEndAction { pages.removeView(intro) }.start()
        }
        container.scrollTo(0, 0)
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
        if (next != Page.WELCOME && next != Page.HOME)
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        refresh()
    }

    private fun applyColumnPadding() {
        val pad = if (::page.isInitialized && page == Page.HOME) 0 else columnPad
        pages.setPadding(pad, 0, pad, 0)
    }

    private fun goBack() {
        val finished = setup.getBoolean("finished", false)
        when (page) {
            Page.TAILNET -> if (finished) show(Page.HOME) else { unwrapped = true; show(Page.WELCOME) }
            Page.MODEL -> show(if (finished) Page.HOME else Page.TAILNET)
            Page.DECISIONS -> {
                testingDecision?.cancel()
                show(Page.HOME)
            }
            Page.UPDATES -> show(if (finished) Page.HOME else nextSetupPage())
            Page.ACCESS -> {
                if (accessStep != AccessStep.INTRO && controlsEnabled) return finishSetup()
                when (accessStep) {
                    AccessStep.RETRY -> showAccessGuide()
                    AccessStep.GUIDE -> {
                        accessStep = AccessStep.INTRO
                        show(Page.ACCESS, rebuild = true)
                    }
                    AccessStep.INTRO -> if (pendingStart) skip() else show(Page.MODEL)
                }
            }
            else -> Unit
        }
    }

    private fun refresh() {
        if (page == Page.ACCESS && (accessStep != AccessStep.INTRO || pendingStart) && controlsEnabled) return finishSetup()
        when (val view = current) {
            is SetupView -> if (page == Page.TAILNET) showTailnet(view) else {
                val title = "I can use any app you ask me to"
                val controls = getString(R.string.controls_name)
                if (controlsEnabled) view.show(title, "You can turn off $controls in Accessibility at any time.", "Continue")
                else if (accessStep != AccessStep.INTRO)
                    view.showAccessHelp(accessStep == AccessStep.RETRY, ::openAppInfo, ::showAccessGuide, accessGuide)
                else view.show(title, getString(R.string.enable_controls, controls),
                    "Enable app access", canSkip = true)
            }
            is HomeView -> {
                if (controlsWait.deadline != 0L && visible === this) {
                    main.removeCallbacks(reconnectTimeout)
                    when (controlsWait.advance(SystemClock.uptimeMillis(), connected, controlsEnabled)) {
                        ControlsWait.Result.ENABLE -> return show(Page.ACCESS)
                        ControlsWait.Result.WAIT -> main.postAtTime(reconnectTimeout, controlsWait.deadline)
                        ControlsWait.Result.READY -> {
                            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS), MICROPHONE)
                            else main.post(::shareScreen)
                        }
                        ControlsWait.Result.TIMEOUT -> {
                            pendingStart = false
                            message = getString(R.string.controls_timeout)
                        }
                        ControlsWait.Result.IDLE -> Unit
                    }
                }
                val newer = Updates.newer
                if (newer == null && !widgetStart && !live && !pendingStart && message.isEmpty() && visible === this) {
                    offerWidget = offerWidget || StartWidget.takeOffer(this, setup)
                }
                val status = when {
                    controlsWait.deadline != 0L -> getString(R.string.controls_wait)
                    !live -> message
                    !Ride.voice -> getString(R.string.working)
                    Ride.connecting -> getString(if (Ride.muted) R.string.connecting_muted else R.string.connecting)
                    else -> getString(if (Ride.muted) R.string.microphone_muted else R.string.listening)
                }
                view.show(live, pendingStart, status, when {
                    newer != null -> getString(R.string.update_to, newer.version) to { show(Page.UPDATES) }
                    offerWidget -> getString(R.string.add_widget) to ::addWidget
                    else -> null
                })
            }
            is UpdatesView -> showUpdates(view)
        }
    }

    private fun showUpdates(view: UpdatesView) {
        val installed = getString(R.string.update_installed, packageManager.getPackageInfo(packageName, 0).versionName)
        val state = Updates.state.value
        val newer = Updates.newer ?: return view.show(getString(if (state is UpdateState.Newest) R.string.update_newest else R.string.updates), installed, "",
            R.string.update_check, when (state) {
                is UpdateState.Checking -> getString(R.string.update_checking)
                is UpdateState.CheckFailed -> getString(R.string.update_check_failed)
                else -> ""
            }, busy = state is UpdateState.Checking, failed = state is UpdateState.CheckFailed)
        val problem = (state as? UpdateState.Found)?.problem
        view.show(getString(R.string.update_title, newer.version), installed, newer.notes, R.string.update_install, when (state) {
            is UpdateState.Loading -> getString(R.string.update_loading, state.percent)
            is UpdateState.Installing -> getString(R.string.update_installing)
            else -> problem?.let(::getString).orEmpty()
        }, busy = state !is UpdateState.Found, failed = problem != null)
    }

    private fun getUpdate() {
        if (Updates.newer == null) return Updates.check(this)
        if (packageManager.canRequestPackageInstalls()) return Updates.install(this)
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", packageName, null)))
            Toast.makeText(this, R.string.update_allow, Toast.LENGTH_LONG).show()
        } catch (_: ActivityNotFoundException) {
            Updates.notInstalled(R.string.update_refused)
        }
    }

    private fun showTailnet(view: SetupView) {
        val title = getString(R.string.tailnet_title)
        when (val state = tailnet.state.value) {
            TailnetState.Off -> view.show(title, getString(R.string.tailnet_detail), getString(R.string.tailnet_login))
            TailnetState.Starting -> view.show(title, getString(R.string.tailnet_detail), getString(R.string.tailnet_connecting),
                canSkip = true, busy = true, other = getString(android.R.string.cancel))
            is TailnetState.NeedsLogin -> {
                view.show(title, getString(R.string.tailnet_browser), getString(R.string.tailnet_continue),
                    canSkip = true, other = getString(android.R.string.cancel))
                if (visible === this && tailnet.takeLoginRequest()) openLogin(this, state)
            }
            TailnetState.LoggedOut -> view.show(title, getString(R.string.tailnet_ended), getString(R.string.tailnet_login))
            is TailnetState.Failed -> view.show(title, state.reason, getString(R.string.tailnet_login))
            is TailnetState.Blocked -> view.show(title, state.reason, "Continue", canSkip = true, other = getString(R.string.tailnet_logout))
            is TailnetState.Running -> view.show(getString(R.string.tailnet_connected),
                TextUtils.expandTemplate(getText(R.string.tailnet_device), state.name, state.ip), "Continue",
                canSkip = true, other = getString(R.string.tailnet_logout))
        }
    }

    private fun openTailnetPage(state: TailnetState.NeedsLogin) {
        startForegroundService(Intent(this, SignInService::class.java))
        browse(Uri.parse(state.url))
    }

    private fun tailnetPrimary() {
        when (val state = tailnet.state.value) {
            is TailnetState.NeedsLogin -> openLogin(this, state)
            is TailnetState.Running, is TailnetState.Blocked -> show(nextSetupPage())
            else -> tailnet.logIn(this)
        }
    }

    private fun tailnetOther() {
        when (tailnet.state.value) {
            is TailnetState.Running, is TailnetState.Blocked -> tailnet.logOut(this) {
                Toast.makeText(applicationContext, R.string.tailnet_logout_failed, Toast.LENGTH_LONG).show()
            }
            else -> tailnet.cancel(this)
        }
    }

    private fun connectServer(typed: String, key: String) {
        val view = current as? ModelView ?: return
        val origin = serverOrigin(typed) ?: return view.show(getString(R.string.server_wrong), failed = true)
        view.show(getString(R.string.server_connecting), busy = true)
        testingModel = lifecycleScope.launch {
            try {
                val models = withContext(Dispatchers.IO) { server.connect(origin, key.trim()) { ensureActive() } }
                if (models.isEmpty()) return@launch view.show(getString(R.string.server_no_models), failed = true)
                view.show("")
                chooseModel(view, models)
            } catch (e: ServerFailure) {
                view.show(e.inEnglish(this@MainActivity), failed = true)
            } catch (_: org.json.JSONException) {
                view.show(getString(R.string.server_not_opencodex), failed = true)
            }
        }
    }

    private fun chooseModel(view: ModelView, models: List<String>) {
        val filter = EditText(this).apply {
            hint = getString(R.string.model_filter_hint)
            setSingleLine()
        }
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_single_choice, models.toMutableList())
        val list = ListView(this).apply {
            this.adapter = adapter
            setEmptyView(TextView(this@MainActivity).apply {
                text = getString(R.string.model_no_matches)
                setPadding(dp(24), dp(16), dp(24), dp(16))
            })
            val current = models.indexOf(server.model)
            if (current >= 0) setItemChecked(current, true)
        }
        filter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val shown = filterModels(models, s?.toString().orEmpty())
                adapter.clear()
                adapter.addAll(shown)
                adapter.notifyDataSetChanged()
                val current = shown.indexOf(server.model)
                if (current >= 0) list.setItemChecked(current, true)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        list.setOnItemClickListener { _, _, which, _ ->
            val chosen = adapter.getItem(which) ?: return@setOnItemClickListener
            dialog?.dismiss()
            view.show(getString(R.string.model_testing, chosen), busy = true)
            testingModel = lifecycleScope.launch {
                try {
                    val ms = withContext(Dispatchers.IO) { server.choose(chosen) { ensureActive() } }
                    view.chosen(getString(R.string.model_ready, chosen, ms / 1000f))
                } catch (e: ServerFailure) {
                    view.show(e.inEnglish(this@MainActivity), failed = true)
                } catch (_: org.json.JSONException) {
                    view.show(getString(R.string.server_not_opencodex), failed = true)
                }
            }
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(filter, LinearLayout.LayoutParams(MATCH_PARENT, dp(56)))
            addView(list, LinearLayout.LayoutParams(MATCH_PARENT, dp(360)))
        }
        dialog = AlertDialog.Builder(this).setTitle(R.string.model_choose).setView(layout)
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun changeDecision(address: String, token: String) {
        val view = current as? DecisionView ?: return
        if (live || pendingStart || testingDecision?.isActive == true) return
        val enable = server.decisionServer == null
        val bridge = if (enable) {
            server.bridge(address, token.trim())
                ?: return view.show("Enter a separate server with a port and its own bridge token.")
        } else null
        view.show(if (enable) "Testing with sample requests…" else "Turning off…", busy = true)
        testingDecision = lifecycleScope.launch {
            try {
                if (bridge != null) {
                    val passed = withContext(Dispatchers.IO) { server.testBridge(bridge) { ensureActive() } }
                    if (!passed) return@launch view.show("The server failed the authentication or decision test. Clef stays off.")
                }
                if (current !== view || visible !== this@MainActivity || live || pendingStart) return@launch
                server.setBridge(bridge)
                show(Page.DECISIONS, rebuild = true)
            } catch (e: ServerFailure) {
                view.show(e.inEnglish(this@MainActivity))
            }
        }
    }

    private fun browse(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "A web browser is required.", Toast.LENGTH_LONG).show()
        }
    }

    private fun showAccessGuide() {
        accessStep = AccessStep.GUIDE
        refresh()
    }

    private fun openAppInfo() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            accessStep = AccessStep.RETRY
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Touch and hold Veloride, then tap App info.", Toast.LENGTH_LONG).show()
        }
    }

    private fun enableAccess() {
        if (controlsEnabled) return finishSetup()
        try {
            // Stock Settings scrolls to and highlights this preference. Other Settings apps can ignore it.
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .putExtra(":settings:fragment_args_key", controls.flattenToString()))
            accessStep = AccessStep.GUIDE
            val hint = if (accessGuide == AccessGuide.ANDROID) R.string.controls_hint else R.string.galaxy_hint
            Toast.makeText(this, getString(hint, getString(R.string.controls_name)),
                Toast.LENGTH_LONG).show()
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Open Accessibility in Android Settings.", Toast.LENGTH_LONG).show()
        }
    }

    private fun skip() {
        pendingStart = false
        finishSetup()
    }

    private fun finishSetup() {
        accessStep = AccessStep.INTRO
        setup.edit().putBoolean("finished", true).apply()
        val resumeStart = pendingStart
        pendingStart = false
        show(Page.HOME)
        if (resumeStart) startRide()
    }

    private fun addWidget() {
        offerWidget = false
        refresh()
        if (!StartWidget.requestPin(this, setup)) {
            dialog = AlertDialog.Builder(this).setTitle(R.string.add_widget).setMessage(R.string.manual_widget)
                .setPositiveButton(android.R.string.ok, null).show()
        }
    }

    private fun addTile() {
        val manager = getSystemService(StatusBarManager::class.java)
        if (manager == null) {
            Toast.makeText(this, R.string.manual_tile, Toast.LENGTH_LONG).show()
            return
        }
        manager.requestAddTileService(
            ComponentName(this, StartTile::class.java),
            getString(R.string.app_name),
            Icon.createWithResource(this, R.drawable.notification_cursor),
            mainExecutor
        ) { result ->
            when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> Unit
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                    Toast.makeText(this, R.string.tile_already_added, Toast.LENGTH_SHORT).show()
                else -> Toast.makeText(this, R.string.manual_tile, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun chooseSessionLimit() {
        val limit = SessionLimit(this)
        val labels = limit.choices.map { resources.getQuantityString(R.plurals.session_minutes, it, it) }.toTypedArray()
        dialog = AlertDialog.Builder(this)
            .setTitle(R.string.session_limit)
            .setSingleChoiceItems(labels, limit.choices.indexOf(limit.minutes)) { picker, index ->
                limit.minutes = limit.choices[index]
                picker.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun recordings() {
        lifecycleScope.launch {
            val asked = Recordings.dialog(this@MainActivity)
            // A request may have begun while the folder was measured.
            if (live) return@launch
            dialog?.dismiss()
            dialog = asked.show()
        }
    }

    private fun options(anchor: View) {
        if (pendingStart || popup != null) return
        val options = PopupMenu(this, anchor, Gravity.END, 0, R.style.InstantPopupMenu)
        fun item(title: Int, act: () -> Unit) = options.menu.add(title).setOnMenuItemClickListener {
            act()
            true
        }
        // A voice session offers the microphone and nothing else; a request sent as text offers nothing.
        if (live) {
            if (!Ride.voice) return
            item(if (Ride.muted) R.string.unmute_microphone else R.string.mute_microphone) { Ride.mute(!Ride.muted) }
            options.setOnDismissListener { popup = null }
            popup = options
            return options.show()
        }
        item(R.string.session_limit, ::chooseSessionLimit)
        item(R.string.text_task) {
            when {
                !tailnet.enabled(this) || !server.ready -> show(nextSetupPage())
                !controlsEnabled -> show(Page.ACCESS)
                !connected -> Toast.makeText(this, R.string.controls_timeout, Toast.LENGTH_LONG).show()
                else -> startActivity(Intent(this, TaskInviteActivity::class.java))
            }
        }
        item(R.string.recordings, ::recordings)
        val newer = Updates.newer
        if (newer != null) options.menu.add(getString(R.string.update_to, newer.version)).setOnMenuItemClickListener {
            show(Page.UPDATES)
            true
        }
        item(R.string.add_widget, ::addWidget)
        item(R.string.add_tile, ::addTile)
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) item(R.string.replay_setup) {
            unwrapped = false
            show(Page.WELCOME)
        }
        item(R.string.model) { show(Page.MODEL) }
        if (server.ready) item(R.string.decisions) { show(Page.DECISIONS) }
        item(R.string.tailnet) { show(Page.TAILNET) }
        if (newer == null && Updates.possible(this)) item(R.string.update_check) {
            show(Page.UPDATES)
            Updates.check(this)
        }
        options.setOnDismissListener { popup = null }
        popup = options
        options.show()
    }

    private fun startRide() {
        if (page != Page.HOME || live || pendingStart) return
        offerWidget = false
        message = ""
        if (!tailnet.enabled(this) || !server.ready) return show(nextSetupPage())
        pendingStart = true
        controlsWait.begin(SystemClock.uptimeMillis())
        refresh()
    }

    private fun shareScreen() {
        if (live || !pendingStart || visible !== this) return
        val manager = getSystemService(MediaProjectionManager::class.java)!!
        val consent = if (Build.VERSION.SDK_INT >= 34)
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        else manager.createScreenCaptureIntent()
        startActivityForResult(consent, SCREEN_SHARE)
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code != SCREEN_SHARE || !pendingStart) return
        pendingStart = false
        if (!live) {
            message = when {
                result != RESULT_OK || data == null -> getString(R.string.share_needed)
                !Ride.listen(data) -> atOnce(Told.SHARE_FAILED)
                else -> ""
            }
        }
        refresh()
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, names, grants)
        if (code != MICROPHONE || !pendingStart) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            main.post(::shareScreen)
        } else {
            pendingStart = false
            message = getString(R.string.microphone_needed)
        }
        refresh()
    }

    // Only the private widget alias may request Start. Recents and ordinary launches just open the UI.
    private fun isWidgetStart(source: Intent) = source.component?.className == "$packageName.WidgetStart" &&
        source.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        widgetStart = isWidgetStart(intent)
        openUpdates = intent.action == UPDATES
    }

    override fun onResume() {
        super.onResume()
        visible = this
        approval.resume()
        tailnet.resume(this)
        if (page == Page.TAILNET) stopService(Intent(this, SignInService::class.java))
        tailnetUpdates = lifecycleScope.launch { tailnet.state.collect { if (page == Page.TAILNET) refresh() } }
        versionUpdates = lifecycleScope.launch { Updates.state.collect { if (page == Page.HOME || page == Page.UPDATES) refresh() } }
        refresh()
        if (openUpdates) {
            openUpdates = false
            if (!live && !pendingStart) show(Page.UPDATES)
        }
        if (widgetStart) {
            widgetStart = false
            if (page == Page.HOME && !live && !pendingStart) {
                dialog?.dismiss()
                startRide()
            }
        }
    }

    override fun onPause() {
        approval.pause()
        if (testingDecision?.isActive == true) {
            testingDecision?.cancel()
            (current as? DecisionView)?.show("Testing cancelled. Settings unchanged.")
        }
        tailnetUpdates?.cancel()
        versionUpdates?.cancel()
        main.removeCallbacks(reconnectTimeout)
        popup?.dismiss()
        offerWidget = false
        if (visible === this) visible = null
        super.onPause()
    }

    override fun onDestroy() {
        dialog?.dismiss()
        super.onDestroy()
    }

    companion object {
        internal fun isServiceEnabled(resolver: ContentResolver, service: ComponentName): Boolean {
            val enabled = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            return enabled?.split(':')?.any { ComponentName.unflattenFromString(it) == service } == true
        }

        @SuppressLint("StaticFieldLeak") // Only between onResume and onPause.
        private var visible: MainActivity? = null
        private var message = ""
        private const val MICROPHONE = 1
        private const val SCREEN_SHARE = 2
        private const val UPDATES = "inc.fun.joyride.UPDATES"

        internal val open get() = visible != null
        /** Opens the page about updates. */
        internal fun updates(context: Context) = Intent(context, MainActivity::class.java).setAction(UPDATES).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun update(text: String? = null) {
            if (text != null) message = text
            visible?.refresh()
        }
    }
}

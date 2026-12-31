package inc.`fun`.joyride

import android.appwidget.AppWidgetManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.text.Spanned
import android.text.method.PasswordTransformationMethod
import android.text.style.CharacterStyle
import android.view.ContentInfo
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.autofill.AutofillValue
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.VideoView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import inc.`fun`.joyride.art.DecisionView
import inc.`fun`.joyride.art.GalaxyGuideView
import inc.`fun`.joyride.art.ModelPicker
import inc.`fun`.joyride.art.ModelView
import inc.`fun`.joyride.art.SetupView
import inc.`fun`.joyride.art.WelcomeView
import inc.`fun`.joyride.art.dp
import java.util.Locale
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test

class SetupTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val setup = context.getSharedPreferences("setup", Context.MODE_PRIVATE)
    private val server = context.getSharedPreferences("server", Context.MODE_PRIVATE)
    private val tailnet = context.getSharedPreferences("tailnet", Context.MODE_PRIVATE)

    // Pages follow the settings only. No browser, network or access grant; a phone that is set up is left alone.
    private fun withSetup(welcomed: Boolean, finished: Boolean, body: () -> Unit) {
        assumeFalse(tailnet.getBoolean("enabled", false) || server.contains("settings"))
        val saved = setup.all
        try {
            setup.edit().putBoolean("welcomed", welcomed).putBoolean("finished", finished).commit()
            body()
        } finally {
            val editor = setup.edit()
            for (key in listOf("welcomed", "finished", "widget_offer")) {
                editor.remove(key)
                (saved[key] as? Boolean)?.let { editor.putBoolean(key, it) }
            }
            editor.commit()
        }
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
        }
    }

    private fun MainActivity.controls() = window.decorView.descendants().filter { it.isShown }
    private fun MainActivity.button(name: String) = controls().filterIsInstance<Button>().single { it.text == name }
    private fun ActivityScenario<MainActivity>.awaitText(text: String) {
        val deadline = SystemClock.uptimeMillis() + 4000
        while (SystemClock.uptimeMillis() < deadline) {
            var found = false
            onActivity { a -> found = a.controls().filterIsInstance<TextView>().any { it.text.toString() == text } }
            if (found) return
            SystemClock.sleep(40)
        }
        fail("Never saw $text")
    }

    @Test fun bottomButtonsAndCaptionBaselinesMatchAcrossPages() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val width = context.dp(412)
            val height = context.dp(860)
            fun ViewGroup.footer(label: String): Rect {
                measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                layout(0, 0, width, height)
                val view = descendants().filterIsInstance<TextView>().single { it.text.toString() == label }
                val lastBaseline = view.baseline + view.layout.getLineBaseline(view.lineCount - 1) -
                    view.layout.getLineBaseline(0)
                return Rect(0, lastBaseline, view.width, view.height).also { offsetDescendantRectToMyCoords(view, it) }
            }
            val welcome = WelcomeView(context, false) {}
            val tailnet = SetupView(context, false, {}, {}, {}).apply { show("Tailscale", "", "Log in with Tailscale") }
            val model = ModelView(context, {}, { _, _ -> }, {})
            val access = SetupView(context, true, {}, {}, {}).apply { show("Apps", "", "Enable app access", true) }
            val next = welcome.footer("Next")
            assertEquals(height - context.dp(24), next.bottom)
            assertEquals(next, tailnet.footer("Log in with Tailscale"))
            assertEquals(next, model.footer(context.getString(R.string.server_connect)))
            assertEquals(next, access.footer("Skip for now"))
        }
    }

    @Test fun aSavedBridgeCanOnlyBeTurnedOffAndNeverFillsANewForm() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            var submission: Pair<String, String>? = null
            val setup = DecisionView(context, null, {}) { origin, token -> submission = origin to token }
            val (address, secret) = setup.descendants().filterIsInstance<EditText>().toList()
            for (field in listOf(address, secret)) {
                assertEquals(View.AUTOFILL_TYPE_NONE, field.autofillType)
                field.autofill(AutofillValue.forText("unwanted"))
                assertTrue(field.text.isEmpty())
                assertFalse(field.isSaveEnabled)
            }
            assertTrue(secret.transformationMethod is PasswordTransformationMethod)
            address.setText("bridge:8000")
            secret.setText("sample")
            val enable = setup.descendants().filterIsInstance<Button>().single()
            assertEquals("Test and enable", enable.text.toString())
            enable.performClick()
            assertEquals("bridge:8000" to "sample", submission)
            setup.show("Testing", busy = true)
            assertFalse(enable.isEnabled || address.isEnabled || secret.isEnabled)
            val active = DecisionView(context, "http://bridge:8000", {}) { origin, token -> submission = origin to token }
            assertFalse(active.descendants().any { it is EditText })
            active.descendants().filterIsInstance<Button>().single { it.text == "Turn off" }.performClick()
            assertEquals("" to "", submission)
        }
    }

    @Test fun modelFieldsAcceptTypingAndPasteButNotAutofill() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            var submitted: Pair<String, String>? = null
            val model = ModelView(context, {}, { address, key -> submitted = address to key }, {})
            model.fill("https://old.example", hasKey = true)
            val (address, key) = model.descendants().filterIsInstance<EditText>().toList()
            assertEquals("https://old.example", address.text.toString())
            assertTrue(key.text.isEmpty())
            assertTrue(key.transformationMethod is PasswordTransformationMethod)
            fun enter(field: EditText, typed: String, pasted: String) {
                assertEquals(View.AUTOFILL_TYPE_NONE, field.autofillType)
                field.selectAll()
                val input = checkNotNull(field.onCreateInputConnection(EditorInfo()))
                assertTrue(input.commitText(typed, 1))
                val clip = ClipData.newPlainText(null, pasted)
                assertNull(field.performReceiveContent(ContentInfo.Builder(clip, ContentInfo.SOURCE_CLIPBOARD).build()))
                assertNull(field.autofillValue)
                field.autofill(AutofillValue.forText("unwanted"))
                assertEquals(typed + pasted, field.text.toString())
                input.closeConnection()
            }
            enter(address, "https://", "new.example")
            enter(key, "test-", "value")
            model.descendants().filterIsInstance<Button>().single { it.text == context.getString(R.string.server_connect) }.performClick()
            assertEquals("https://new.example" to "test-value", submitted)
        }
    }

    @Test fun theModelInUseStaysMarkedWhileFilteringAndNothingFoundIsSaid() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val models = listOf("one/alpha", "one/beta", "two/alpha")
            var picked: String? = null
            val picker = ModelPicker(context, models, "two/alpha") { picked = it }
            val filter = picker.descendants().filterIsInstance<EditText>().single()
            val list = picker.descendants().filterIsInstance<ListView>().single()
            val none = picker.descendants().filterIsInstance<TextView>().single { it.text == context.getString(R.string.model_no_matches) }
            fun check(typed: String, shown: List<String>, marked: String?) {
                filter.setText(typed)
                assertEquals(shown, (0 until list.count).map(list::getItemAtPosition))
                assertEquals(marked, list.checkedItemPosition.takeIf { it >= 0 }?.let(list::getItemAtPosition))
                assertEquals(if (shown.isEmpty()) View.VISIBLE else View.GONE, none.visibility)
            }
            check("", models, "two/alpha")
            check("alpha", listOf("one/alpha", "two/alpha"), "two/alpha")
            check("beta", listOf("one/beta"), null)
            check("gamma", emptyList(), null)
            check("", models, "two/alpha")
            list.performItemClick(list, 1, 1)
            assertEquals("one/beta", picked)
        }
    }

    @Test fun galaxyGuideKeepsSettingsAndRetryActionsDistinct() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for (profile in AccessGuide.entries.filter { it != AccessGuide.ANDROID }) {
                val config = Configuration(context.resources.configuration).apply { setLocale(Locale.KOREA) }
                val korean = context.createConfigurationContext(config)
                val taps = mutableListOf<String>()
                val view = SetupView(korean, true, {}, { taps.add("access") }, { taps.add("skip") })
                fun press(label: String) {
                    val button = view.descendants().filterIsInstance<Button>().single { it.text == label }
                    assertEquals(View.VISIBLE, button.visibility)
                    assertTrue(button.performClick())
                }
                fun help(retry: Boolean) = view.showAccessHelp(retry, { taps.add("info") }, { taps.add("guide") }, profile)
                view.show("I can use any app you ask me to", "", "Enable app access", canSkip = true)
                assertTrue(view.descendants().none { it is GalaxyGuideView || it is VideoView })
                press("Skip for now")
                press("Enable app access")
                help(false)
                val animation = view.descendants().filterIsInstance<GalaxyGuideView>().single()
                help(false)
                assertSame(animation, view.descendants().filterIsInstance<GalaxyGuideView>().single())
                assertTrue(view.descendants().none { it is VideoView })
                press("Open Accessibility")
                press("Open App info")
                help(true)
                assertTrue(view.descendants().none { it is GalaxyGuideView || it is VideoView })
                assertTrue(view.descendants().filterIsInstance<TextView>().any { "Scroll to Installed apps" in it.text })
                press("Open Accessibility")
                press("Still blocked?")
                help(false)
                press("Open App info")
                assertEquals(1, view.descendants().count { it is GalaxyGuideView })
                assertEquals(listOf("skip", "access", "access", "info", "access", "guide", "info"), taps)
            }
        }
    }

    @Test fun stockGuideStillUsesVideoOnlyForRestrictedSettings() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val view = SetupView(context, true, {}, {}, {})
            assertTrue(view.descendants().none { it is GalaxyGuideView || it is VideoView })
            view.showAccessHelp(false, {}, {})
            assertEquals(1, view.descendants().count { it is VideoView })
            view.showAccessHelp(true, {}, {})
            assertTrue(view.descendants().none { it is VideoView })
        }
    }

    @Test fun openingThePackageSurvivesRecreationAndLeadsToTailscale() = withSetup(false, false) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                val pouch = a.controls().single { it.contentDescription == "Open the foil pouch to meet Joy" }
                assertTrue(pouch.performClick())
            }
            scenario.recreate()
            scenario.awaitText("Hi, I'm Joy.")
            val sentence = "You can ask me to do anything on your phone and I can do it really, really fast."
            scenario.awaitText(sentence)
            scenario.onActivity { a ->
                val text = a.controls().filterIsInstance<TextView>().single { it.text.toString() == sentence }.text as Spanned
                val glow = text.getSpans(0, text.length, CharacterStyle::class.java).single()
                assertEquals(sentence.indexOf("really"), text.getSpanStart(glow))
                assertEquals(sentence.length, text.getSpanEnd(glow))
                a.button("Next").performClick()
                // The next page enters immediately instead of waiting for another GL animation.
                assertTrue(a.button("Log in with Tailscale").isShown)
            }
            scenario.awaitText("Let me join your tailnet")
            scenario.onActivity { a ->
                val login = a.controls().filterIsInstance<SetupView>().single()
                assertEquals(1, login.descendants().filterIsInstance<Button>().count { it.isShown })
                a.controls().single { it.contentDescription == "Back" }.performClick()
                assertTrue(a.button("Next").isShown)
            }
        }
    }

    @Test fun startLeadsToWhatIsMissing() = withSetup(true, true) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                assertEquals(1, a.controls().filterIsInstance<Button>().count())
                val start = a.button("Start")
                assertEquals("Start Veloride", start.contentDescription)
                assertTrue(start.isLongClickable)
                start.performClick()
                assertTrue(a.button("Log in with Tailscale").isEnabled)
                a.controls().single { it.contentDescription == "Back" }.performClick()
                assertTrue(a.button("Start").isEnabled)
            }
        }
    }

    @Test fun bothShortcutsOpenTheSameMenuBelowMoreOptions() = withSetup(true, true) {
        for (longPress in listOf(false, true)) {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { a ->
                    val anchor = a.controls().single { it.contentDescription == "More options" }
                    if (longPress) assertTrue(a.button("Start").performLongClick())
                    else assertTrue(anchor.performClick())
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { a ->
                    val list = WindowInspector.getGlobalWindowViews().asSequence()
                        .flatMap { it.descendants() }.filterIsInstance<ListView>().single { it.isShown }
                    val labels = (0 until list.count).map { (list.getItemAtPosition(it) as MenuItem).title }
                    assertEquals(listOf("Session limit", "Text task", "Recordings for replay", "Add Widget to Home",
                        "Add to Quick Settings", "Replay setup", "Model", "Tailscale"), labels)
                    val anchor = a.controls().single { it.contentDescription == "More options" }
                    val buttonPosition = IntArray(2).also(anchor::getLocationOnScreen)
                    val menuPosition = IntArray(2).also(list::getLocationOnScreen)
                    val gap = menuPosition[1] - buttonPosition[1] - anchor.height
                    assertTrue("Gap below the options button was $gap px", gap in 0..a.dp(16))
                    val replay = labels.indexOf("Replay setup")
                    assertTrue(list.performItemClick(list.getChildAt(replay), replay, list.getItemIdAtPosition(replay)))
                    assertFalse("The popup should close immediately", list.isAttachedToWindow)
                }
                scenario.onActivity { a -> assertTrue(a.controls().any { it is WelcomeView }) }
            }
        }
    }

    @Test fun widgetOfferAppearsAtMostOnceAndSkipsExistingWidgets() = withSetup(true, true) {
        setup.edit().remove("widget_offer").commit()
        val manager = AppWidgetManager.getInstance(context)
        val provider = android.content.ComponentName(context, StartWidget::class.java)
        assertFalse(StartWidget.takeOffer(context, setup))
        StartWidget.sessionCompleted(context)
        assertEquals(manager.isRequestPinAppWidgetSupported && manager.getAppWidgetIds(provider).isEmpty(),
            StartWidget.takeOffer(context, setup))
        StartWidget.sessionCompleted(context)
        assertFalse(StartWidget.takeOffer(context, setup))
    }

    @Test fun quickSettingsTileIsDiscoverableAndSystemProtected() {
        val query = Intent(TileService.ACTION_QS_TILE).setPackage(context.packageName)
        val service = context.packageManager.queryIntentServices(query, PackageManager.GET_META_DATA).single().serviceInfo
        assertTrue(service.metaData.getBoolean(TileService.META_DATA_TOGGLEABLE_TILE))
        assertEquals(StartTile::class.java.name, service.name)
        assertTrue(service.exported)
        assertEquals(android.Manifest.permission.BIND_QUICK_SETTINGS_TILE, service.permission)
        val start = StartWidget.startIntent(context)
        assertTrue(start.isActivity)
        assertTrue(start.isImmutable)
    }

    @Test fun liveWidgetIsInvisibleAndInertUntilJoyReturns() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val idle = StartWidget.views(context, live = false)
            val live = StartWidget.views(context, live = true)
            val widget = idle.apply(context, FrameLayout(context))
            fun checkIdle() {
                assertEquals(View.VISIBLE, widget.visibility)
                assertEquals("Start Veloride", widget.contentDescription)
                assertTrue(widget.hasOnClickListeners())
            }
            checkIdle()
            live.reapply(context, widget)
            assertEquals(View.INVISIBLE, widget.visibility)
            assertNull(widget.contentDescription)
            assertFalse(widget.hasOnClickListeners())
            assertFalse(widget.performClick())
            idle.reapply(context, widget)
            checkIdle()
        }
    }

    @Test fun widgetRequestsOneCellAndUsesTheSameAccessGate() = withSetup(true, true) {
        val provider = AppWidgetManager.getInstance(context).installedProviders
            .single { it.provider.packageName == context.packageName }
        assertEquals(context.getString(R.string.app_name), context.applicationInfo.loadLabel(context.packageManager).toString())
        assertEquals("Start Veloride", provider.loadLabel(context.packageManager))
        assertEquals("Ask Joy to do something.", provider.loadDescription(context).toString())
        assertEquals(1, provider.targetCellWidth)
        assertEquals(1, provider.targetCellHeight)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                val widget = StartWidget.views(a, live = true).apply(a, FrameLayout(a))
                assertFalse(widget.performClick())
                StartWidget.views(a).reapply(a, widget)
                assertTrue(widget.performClick())
            }
            scenario.awaitText("Log in with Tailscale")
        }
    }
}

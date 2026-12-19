package inc.`fun`.joyride

import android.Manifest
import android.animation.ValueAnimator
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
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.*
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.animation.DecelerateInterpolator
import android.widget.*
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.ComponentActivity
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import inc.`fun`.joyride.art.*
import inc.`fun`.joyride.skydive.SkydiveForeground
import inc.`fun`.joyride.skydive.SkydiveWindows
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import java.net.UnknownHostException

class MainActivity : ComponentActivity() {
    // Only the state-checked loopback request can authenticate the user.
    private val authTab = AuthTabIntent.registerActivityResultLauncher(this) { result ->
        if (result.resultCode == AuthTabIntent.RESULT_CANCELED) cancelCallback?.invoke()
    }
    private enum class Page { WELCOME, SIGN_IN, ACCESS, HOME }
    private val login by lazy { ChatLogin(applicationContext) }
    private val geminiKeys by lazy { GeminiApiKeyStore(applicationContext) }
    private val geminiScreenSettings by lazy { GeminiScreenSettings(applicationContext) }
    private val geminiUsageStore by lazy { GeminiUsageStore(applicationContext) }
    private val setup by lazy { getSharedPreferences("setup", MODE_PRIVATE) }
    private val provider get() = AiProvider.parse(setup.getString("provider", AiProvider.OPENAI.name))
    private val providerReady get() = when (provider) {
        AiProvider.OPENAI -> login.signedIn
        AiProvider.GEMINI -> geminiKeys.configured
    }
    private val live get() = SkydiveForeground.active != null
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
    private val current get() = pages.getChildAt(pages.childCount - 1)
    private lateinit var page: Page
    private var unwrapped = false
    private var awaitingLogin = false
    private enum class AccessStep { INTRO, GUIDE, RETRY }
    private var accessStep = AccessStep.INTRO
    private var accessDenied = false
    private var widgetStart = false
    private var offerWidget = false
    private var pendingStart = false
    private var popup: PopupMenu? = null
    private var dialog: AlertDialog? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        container = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            setOnApplyWindowInsetsListener { v, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                val pad = ((windowManager.currentWindowMetrics.bounds.width() - safe.left - safe.right - dp(520)) / 2).coerceAtLeast(0)
                v.setPadding(safe.left + pad, safe.top, safe.right + pad, safe.bottom)
                insets
            }
        }
        pages = FrameLayout(this)
        container.addView(pages, MATCH_PARENT, MATCH_PARENT)
        setContentView(container)
        unwrapped = state?.getBoolean("unwrapped") == true
        awaitingLogin = state?.getBoolean("awaitingLogin") ?: signing
        accessStep = state?.getString("accessStep")?.let(AccessStep::valueOf) ?: AccessStep.INTRO
        pendingStart = state?.getBoolean("pendingStart") == true
        controlsWait.deadline = state?.getLong("controlsDeadline") ?: 0L
        accessDenied = state?.getBoolean("accessDenied") == true
        widgetStart = state?.getBoolean("widgetStart") ?: isWidgetStart(intent)
        val saved = state?.getString("page")?.let(Page::valueOf)
        show(when {
            live -> Page.HOME
            saved != null -> saved
            !setup.getBoolean("welcomed", false) -> Page.WELCOME
            !providerReady -> Page.SIGN_IN
            !setup.getBoolean("finished", false) -> Page.ACCESS
            else -> Page.HOME
        })
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("page", page.name)
        out.putBoolean("unwrapped", (current as? WelcomeView)?.unwrapped ?: unwrapped)
        out.putBoolean("awaitingLogin", awaitingLogin)
        out.putString("accessStep", accessStep.name)
        out.putBoolean("accessDenied", accessDenied)
        out.putBoolean("widgetStart", widgetStart)
        out.putBoolean("pendingStart", pendingStart)
        out.putLong("controlsDeadline", controlsWait.deadline)
    }

    private fun show(next: Page, rebuild: Boolean = false) {
        if (::page.isInitialized && page == next && !rebuild) return
        offerWidget = false
        page = next
        val intro = (current as? WelcomeView)?.takeIf {
            next == Page.SIGN_IN && it.width > 0 && ValueAnimator.areAnimatorsEnabled()
        }
        if (intro == null) pages.removeAllViews()
        val screen = when (next) {
            Page.WELCOME -> WelcomeView(this, unwrapped) {
                unwrapped = true
                setup.edit().putBoolean("welcomed", true).apply()
                show(Page.SIGN_IN)
            }
            Page.SIGN_IN -> SetupView(this, false, ::goBack, ::continueProvider) {}
            Page.ACCESS -> SetupView(this, true, ::goBack, ::enableAccess, ::skip)
            Page.HOME -> HomeView(this, {
                if (live) SkydiveForeground.active?.end() else startVoice()
            }, ::options) { browse(Uri.parse("https://discord.gg/qYBbGmwBhr")) }
        }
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
        if (next == Page.SIGN_IN || next == Page.ACCESS)
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        refresh()
    }

    private fun goBack() {
        when (page) {
            Page.SIGN_IN -> { unwrapped = true; show(Page.WELCOME) }
            Page.ACCESS -> {
                if (accessStep != AccessStep.INTRO && controlsEnabled) return finishSetup()
                when (accessStep) {
                    AccessStep.RETRY -> showAccessGuide()
                    AccessStep.GUIDE -> {
                        accessStep = AccessStep.INTRO
                        show(Page.ACCESS, rebuild = true)
                    }
                    AccessStep.INTRO -> if (pendingStart) skip() else show(Page.SIGN_IN)
                }
            }
            else -> Unit
        }
    }

    private fun refresh() {
        if (page == Page.HOME && denialPending && !live) {
            denialPending = false
            accessDenied = true
            widgetStart = false
            pendingStart = false
            controlsWait.deadline = 0L
            awaitingLogin = false
            signInError = null
            offerWidget = false
        }
        if (page == Page.SIGN_IN && awaitingLogin && providerReady) {
            awaitingLogin = false
            return show(Page.ACCESS)
        }
        if ((page == Page.ACCESS || page == Page.HOME) && !providerReady && !live) {
            pendingStart = false
            controlsWait.deadline = 0L
            return show(Page.SIGN_IN)
        }
        if (page == Page.ACCESS && (accessStep != AccessStep.INTRO || pendingStart) && controlsEnabled) return finishSetup()
        when (val view = current) {
            is SetupView -> if (page == Page.SIGN_IN) {
                val title = if (provider == AiProvider.OPENAI) "I'm powered by ChatGPT" else "I'm powered by Gemini"
                if (provider == AiProvider.OPENAI && finishingLogin)
                    view.show(title, getString(R.string.sharing_notice), "Finishing sign-in…", busy = true)
                else if (provider == AiProvider.OPENAI && signing) view.show(title, "Finish sign-in in your browser, then return here.",
                    if (browserUrl == null) "Opening sign-in…" else "Continue sign-in", busy = browserUrl == null)
                else view.show(title, signInError ?: getString(R.string.sharing_notice),
                    when {
                        provider == AiProvider.GEMINI && geminiKeys.configured -> "Continue with Gemini"
                        provider == AiProvider.GEMINI -> getString(R.string.use_gemini)
                        login.signedIn -> "Continue"
                        else -> "Sign in with ChatGPT"
                    }, secondary = if (provider == AiProvider.GEMINI) getString(R.string.use_openai)
                        else getString(R.string.use_gemini),
                    onSecondary = { selectProvider(if (provider == AiProvider.GEMINI) AiProvider.OPENAI else AiProvider.GEMINI) })
            } else {
                val title = "I can use any app you ask me to"
                val controls = getString(R.string.controls_name)
                if (controlsEnabled) view.show(title, "You can turn off $controls in Accessibility at any time.", "Continue")
                else if (accessStep != AccessStep.INTRO)
                    view.showAccessHelp(accessStep == AccessStep.RETRY, ::openAppInfo, ::showAccessGuide, accessGuide)
                else view.show(title, getString(R.string.enable_controls, controls),
                    "Enable app access", canSkip = true)
            }
            is HomeView -> {
                if ((accessDenied || awaitingLogin) && !live) {
                    if (signing || (accessDenied && (!awaitingLogin || signInError != null))) {
                        return view.showAccount(signing, finishingLogin, browserUrl != null, signInError, ::signIn)
                    }
                    message = signInError.orEmpty()
                    awaitingLogin = false
                    accessDenied = false
                }
                if (controlsWait.deadline != 0L && visible.value === this) {
                    main.removeCallbacks(reconnectTimeout)
                    when (controlsWait.advance(SystemClock.uptimeMillis(), connected, controlsEnabled)) {
                        ControlsWait.Result.ENABLE -> return show(Page.ACCESS)
                        ControlsWait.Result.WAIT -> main.postAtTime(reconnectTimeout, controlsWait.deadline)
                        ControlsWait.Result.READY -> requestVoicePermissions()
                        ControlsWait.Result.TIMEOUT -> {
                            pendingStart = false
                            message = getString(R.string.controls_timeout)
                        }
                        ControlsWait.Result.IDLE -> Unit
                    }
                }
                if (!widgetStart && !live && !pendingStart && message.isEmpty() && visible.value === this) {
                    offerWidget = offerWidget || StartWidget.takeOffer(this, setup)
                }
                val status = if (controlsWait.deadline != 0L) getString(R.string.controls_wait) else message
                view.show(live, pendingStart, status, if (offerWidget) ::addWidget else null,
                    allowOptionsDuringLive = live && provider == AiProvider.GEMINI)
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

    private fun openSignIn(uri: Uri): Boolean {
        val browser = CustomTabsClient.getPackageName(this, null)
        if (browser != null && CustomTabsClient.isAuthTabSupported(this, browser)) {
            val tab = AuthTabIntent.Builder().build()
            tab.intent.setPackage(browser)
            try {
                tab.launch(authTab, uri, ChatLogin.RETURN_SCHEME)
                return true
            } catch (_: ActivityNotFoundException) {
                // The browser may have changed since the capability check.
            }
        }
        startActivity(Intent(Intent.ACTION_VIEW, uri))
        return false
    }

    private fun signIn() {
        if (provider != AiProvider.OPENAI) return editGeminiKey()
        val switching = page == Page.HOME
        if (!switching && login.signedIn) return show(Page.ACCESS)
        awaitingLogin = true
        if (signing) {
            try {
                browserUrl?.let { openSignIn(it) }
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, "A web browser is required.", Toast.LENGTH_LONG).show()
            }
            return
        }
        signing = true
        signInError = null
        refresh()
        val auth = login
        val app = applicationContext
        val service = Intent(app, SignInService::class.java)
        fun finishCallback() {
            if (cancelCallback == null) return
            cancelCallback = null
            browserUrl = null
            app.stopService(service)
        }
        loginScope.launch {
            val failure = runCatching {
                auth.login(switching = switching, openBrowser = { uri, cancel ->
                    withContext(Dispatchers.Main) {
                        val activity = awaitActivity()
                        activity.startForegroundService(service)
                        cancelCallback = cancel
                        browserUrl = uri
                        activity.openSignIn(uri)
                    }
                }, awaitReturn = {
                    withContext(Dispatchers.Main) {
                        finishCallback()
                        finishingLogin = true
                        visible.value?.refresh()
                        awaitActivity()
                        Unit
                    }
                })
            }.exceptionOrNull()
            withContext(Dispatchers.Main) {
                finishCallback()
                signing = false
                finishingLogin = false
                signInError = when (failure) {
                    null -> null
                    is ActivityNotFoundException -> "A web browser is required."
                    is ChatLogin.Denied -> "Sign-in didn’t complete. Try again."
                    is UnknownHostException -> "Couldn’t reach OpenAI. Check your connection and try again."
                    is TimeoutCancellationException, is java.net.SocketTimeoutException -> "Sign-in timed out. Try again."
                    is ChatLogin.ExchangeFailed -> "OpenAI couldn’t complete sign-in (HTTP ${failure.status}). Try again."
                    else -> "Sign-in didn’t finish. Check your browser and try again."
                }
                if (failure != null) android.util.Log.w("Joyride", "Sign-in failed: " + failure.javaClass.simpleName)
                visible.value?.refresh()
            }
        }
    }

    private fun continueProvider() {
        when (provider) {
            AiProvider.OPENAI -> signIn()
            AiProvider.GEMINI -> if (geminiKeys.configured) {
                awaitingLogin = false
                if (page != Page.HOME) show(if (setup.getBoolean("finished", false)) Page.HOME else Page.ACCESS)
            } else editGeminiKey()
        }
    }

    private fun selectProvider(next: AiProvider) {
        if (live || pendingStart || signing) return
        setup.edit().putString("provider", next.name).apply()
        accessDenied = false
        awaitingLogin = false
        signInError = null
        message = ""
        if (page == Page.HOME && providerReady) {
            refresh()
            return
        }
        if (!providerReady) show(Page.SIGN_IN) else show(Page.ACCESS)
        if (next == AiProvider.GEMINI && !geminiKeys.configured) editGeminiKey()
    }

    private fun editGeminiKey() {
        if (live || pendingStart || signing) return
        val input = EditText(this).apply {
            hint = "Google AI Studio API key"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            filters = arrayOf(android.text.InputFilter.LengthFilter(512))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.gemini_key_hint)
                textSize = 14f
            })
            addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(12)
            })
        }
        val prompt = AlertDialog.Builder(this).setTitle(R.string.gemini_key_title).setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Save", null).create()
        prompt.setOnShowListener {
            prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    geminiKeys.save(input.text.toString())
                    setup.edit().putString("provider", AiProvider.GEMINI.name).apply()
                    accessDenied = false
                    awaitingLogin = false
                    signInError = null
                    prompt.dismiss()
                    if (page == Page.SIGN_IN) show(Page.ACCESS) else refresh()
                } catch (_: IllegalArgumentException) {
                    input.error = getString(R.string.gemini_key_invalid)
                } catch (failure: Exception) {
                    android.util.Log.w("Joyride", "Could not save Gemini API key", failure)
                    input.error = failure.message ?: getString(R.string.gemini_key_invalid)
                }
            }
        }
        prompt.show()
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
            Toast.makeText(this, "Touch and hold Joyride, then tap App info.", Toast.LENGTH_LONG).show()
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
        if (resumeStart) startVoice()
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

    private fun chooseGeminiModel(onChanged: () -> Unit) {
        val models = GeminiLiveModel.entries
        val choices = arrayOf(
            getString(R.string.gemini_model_gemini4),
            getString(R.string.gemini_model_preview),
        )
        AlertDialog.Builder(this).setTitle(R.string.gemini_model_title)
            .setMessage(R.string.gemini_model_notice)
            .setSingleChoiceItems(choices, geminiScreenSettings.model.ordinal) { dialog, which ->
                geminiScreenSettings.model = models[which]
                dialog.dismiss()
                onChanged()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun chooseGeminiPace(onChanged: () -> Unit) {
        val choices = arrayOf(
            getString(R.string.gemini_pace_balanced),
            getString(R.string.gemini_pace_responsive),
        )
        AlertDialog.Builder(this).setTitle(R.string.gemini_pace_title)
            .setMessage(R.string.gemini_screen_settings_notice)
            .setSingleChoiceItems(choices, geminiScreenSettings.pace.ordinal) { dialog, which ->
                geminiScreenSettings.pace = GeminiScreenPace.entries[which]
                dialog.dismiss()
                onChanged()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun chooseGeminiImageDetail(onChanged: () -> Unit) {
        val choices = arrayOf(
            getString(R.string.gemini_detail_standard),
            getString(R.string.gemini_detail_high),
        )
        AlertDialog.Builder(this).setTitle(R.string.gemini_detail_title)
            .setMessage(R.string.gemini_screen_settings_notice)
            .setSingleChoiceItems(choices, geminiScreenSettings.imageDetail.ordinal) { dialog, which ->
                geminiScreenSettings.imageDetail = GeminiImageDetail.entries[which]
                dialog.dismiss()
                onChanged()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showGeminiProfile() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(16))
        }
        fun section(title: Int) = label(
            getString(title), size = 15, color = ink, weight = 600, gravity = Gravity.START
        ).apply {
            isAccessibilityHeading = true
            minimumHeight = dp(40)
            setPadding(0, dp(8), 0, dp(4))
        }
        val active = live
        var refreshSettings: () -> Unit = {}
        val modelButton = pill("", primary = false) { chooseGeminiModel(refreshSettings) }
        val paceButton = pill("", primary = false) { chooseGeminiPace(refreshSettings) }
        val detailButton = pill("", primary = false) { chooseGeminiImageDetail(refreshSettings) }
        refreshSettings = {
            modelButton.text = getString(R.string.gemini_profile_model, geminiScreenSettings.model.modelId)
            paceButton.text = getString(R.string.gemini_profile_pace,
                getString(if (geminiScreenSettings.pace == GeminiScreenPace.BALANCED)
                    R.string.gemini_pace_balanced else R.string.gemini_pace_responsive))
            detailButton.text = getString(R.string.gemini_profile_detail,
                getString(if (geminiScreenSettings.imageDetail == GeminiImageDetail.STANDARD)
                    R.string.gemini_detail_standard else R.string.gemini_detail_high))
        }
        modelButton.isEnabled = !active
        paceButton.isEnabled = !active
        detailButton.isEnabled = !active
        val currentUsageLabel = label("", size = 13, color = muted, gravity = Gravity.START)
        val lastUsageLabel = label("", size = 13, color = muted, gravity = Gravity.START)
        content.addView(section(R.string.gemini_profile_configuration))
        fun addSetting(button: View) {
            content.addView(button, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(8)
            })
        }
        addSetting(modelButton)
        addSetting(paceButton)
        addSetting(detailButton)
        if (active) content.addView(label(
            getString(R.string.gemini_profile_settings_locked), size = 13, color = muted,
            gravity = Gravity.START,
        ).apply {
            setPadding(0, dp(8), 0, 0)
        })
        content.addView(section(R.string.gemini_profile_usage))
        content.addView(currentUsageLabel)
        content.addView(lastUsageLabel)
        content.addView(label(
            getString(R.string.gemini_usage_disclaimer), size = 12, color = muted,
            gravity = Gravity.START,
        ).apply { setPadding(0, dp(8), 0, 0) })
        refreshSettings()
        fun formatUsage(usage: GeminiTokenUsage?) =
            if (usage == null || usage.completedTurns == 0) getString(R.string.gemini_usage_unavailable)
            else getString(R.string.gemini_usage_counts, usage.modelId, usage.promptTokens,
                usage.responseTokens, usage.toolTokens, usage.thoughtsTokens, usage.totalTokens,
                usage.completedTurns)
        var profileShowing = false
        val refreshUsage = object : Runnable {
            override fun run() {
                val current = SkydiveForeground.active?.geminiUsage()
                currentUsageLabel.text = getString(R.string.gemini_usage_current, formatUsage(current))
                lastUsageLabel.text = getString(R.string.gemini_usage_last,
                    formatUsage(geminiUsageStore.lastSession()))
                if (profileShowing && live) main.postDelayed(this, 1_000L)
            }
        }
        val profileDialog = AlertDialog.Builder(this).setTitle(R.string.gemini_profile_title)
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton(android.R.string.ok, null).create()
        profileDialog.setOnShowListener {
            profileShowing = true
            refreshUsage.run()
        }
        profileDialog.setOnDismissListener {
            profileShowing = false
            main.removeCallbacks(refreshUsage)
        }
        profileDialog.show()
    }

    private fun options(anchor: View) {
        if (pendingStart || signing || popup != null) return
        val options = PopupMenu(this, anchor, Gravity.END, 0, R.style.InstantPopupMenu)
        if (live) {
            if (provider != AiProvider.GEMINI) return
            options.menu.add(R.string.gemini_profile).setOnMenuItemClickListener {
                showGeminiProfile()
                true
            }
            options.setOnDismissListener { popup = null }
            popup = options
            options.show()
            return
        }
        options.menu.add(R.string.provider_menu).setOnMenuItemClickListener {
            AlertDialog.Builder(this).setTitle(R.string.choose_provider)
                .setSingleChoiceItems(arrayOf(getString(R.string.provider_openai),
                    getString(R.string.provider_gemini)), provider.ordinal) { dialog, which ->
                    dialog.dismiss()
                    selectProvider(if (which == 0) AiProvider.OPENAI else AiProvider.GEMINI)
                }.setNegativeButton(android.R.string.cancel, null).show()
            true
        }
        if (provider == AiProvider.GEMINI) {
            options.menu.add(R.string.gemini_profile).setOnMenuItemClickListener {
                showGeminiProfile()
                true
            }
        }
        options.menu.add(R.string.add_widget).setOnMenuItemClickListener {
            addWidget()
            true
        }
        options.menu.add(R.string.add_tile).setOnMenuItemClickListener {
            addTile()
            true
        }
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            options.menu.add(R.string.replay_setup).setOnMenuItemClickListener {
                unwrapped = false
                show(Page.WELCOME)
                true
            }
        }
        if (!accessDenied) options.menu.add(
            if (provider == AiProvider.OPENAI) R.string.switch_account else R.string.edit_gemini_key
        ).setOnMenuItemClickListener {
            signIn()
            true
        }
        options.menu.add(
            if (provider == AiProvider.OPENAI) R.string.sign_out else R.string.remove_gemini_key
        ).setOnMenuItemClickListener {
            accessDenied = false
            awaitingLogin = false
            if (provider == AiProvider.OPENAI) login.signOut() else geminiKeys.clear()
            if (provider == AiProvider.GEMINI && !geminiUsageStore.clearLastSession())
                android.util.Log.w("Joyride", "Could not clear previous Gemini usage")
            setup.edit().remove("finished").apply()
            message = ""
            show(Page.SIGN_IN)
            true
        }
        options.setOnDismissListener { popup = null }
        popup = options
        options.show()
    }

    private fun startVoice() {
        if (page != Page.HOME || accessDenied || signing || live || pendingStart) return
        offerWidget = false
        message = ""
        if (!providerReady) return show(Page.SIGN_IN)
        pendingStart = true
        controlsWait.begin(SystemClock.uptimeMillis())
        refresh()
    }

    private fun requestVoicePermissions() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE)
        else if (provider == AiProvider.OPENAI) share() else startSelectedSession()
    }

    private fun startSelectedSession(projection: Intent? = null) {
        pendingStart = false
        if (!connected) {
            message = getString(R.string.controls_timeout)
            refresh()
            return
        }
        val service = Intent(this, SkydiveForeground::class.java)
            .putExtra("task", "")
            .putExtra("provider", provider.name)
        projection?.let { service.putExtra("projection", it) }
        startForegroundService(service)
        refresh()
    }

    private fun share() {
        val manager = getSystemService(MediaProjectionManager::class.java)!!
        val prompt = if (Build.VERSION.SDK_INT >= 34) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
        startActivityForResult(prompt, SCREEN)
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, names, grants)
        if (code != MICROPHONE || !pendingStart) return
        if (grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            if (provider == AiProvider.OPENAI) share() else startSelectedSession()
        }
        else {
            pendingStart = false
            message = "Allow microphone access to start a voice session."
            refresh()
        }
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code != SCREEN || !pendingStart) return
        pendingStart = false
        if (result == RESULT_OK && data != null && providerReady && !live) startSelectedSession(data)
        refresh()
    }

    // Only the private widget alias may request Start. Recents and ordinary launches just open the UI.
    private fun isWidgetStart(source: Intent) = source.component?.className == "$packageName.WidgetStart" &&
        source.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        widgetStart = isWidgetStart(intent)
    }

    override fun onResume() {
        super.onResume()
        visible.value = this
        refresh()
        if (widgetStart) {
            widgetStart = false
            if (page == Page.HOME && !live && !pendingStart) {
                dialog?.dismiss()
                startVoice()
            }
        }
    }

    override fun onPause() {
        main.removeCallbacks(reconnectTimeout)
        popup?.dismiss()
        offerWidget = false
        visible.compareAndSet(this, null)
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

        private const val MICROPHONE = 1
        private const val SCREEN = 2
        private val visible = MutableStateFlow<MainActivity?>(null)
        private val loginScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineName("ChatGPT sign-in"))
        private const val RETURN_TIMEOUT_MS = 180_000L
        private suspend fun awaitActivity() = withTimeout(RETURN_TIMEOUT_MS) { visible.filterNotNull().first() }

        private var finishingLogin = false
        private var signing = false
        private var browserUrl: Uri? = null
        private var cancelCallback: (() -> Unit)? = null
        private var signInError: String? = null
        private var message = ""
        private var denialPending = false

        internal fun skydiveDenied() {
            denialPending = true
            update("")
        }

        fun update(text: String? = null) {
            if (text != null) message = text
            visible.value?.refresh()
        }
    }
}

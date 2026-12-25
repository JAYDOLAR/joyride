package inc.`fun`.joyride

import android.Manifest
import android.animation.ValueAnimator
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
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.DecelerateInterpolator
import android.widget.*
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AlertDialog
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import inc.`fun`.joyride.art.*
import inc.`fun`.joyride.skydive.JoyrideLog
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
    private val wakeSettings by lazy { WakeSettings(this) }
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
    private var popup: BottomSheetDialog? = null
    private var choiceSheet: BottomSheetDialog? = null
    private var dialog: AlertDialog? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        JoyrideLog.init(this)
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
                view.enablePoweredBySwing(preferGeminiFirst = provider == AiProvider.GEMINI)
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
        val (fieldLayout, input) = materialTextField(
            labelText = getString(R.string.gemini_key_label),
            hintText = getString(R.string.gemini_key_placeholder),
            helper = getString(R.string.gemini_key_hint),
            password = true,
            maxLength = 512,
        )
        lateinit var sheet: BottomSheetDialog
        val (_, content, _) = createExpressiveSheet(
            title = getString(R.string.gemini_key_title),
            subtitle = getString(R.string.gemini_key_placeholder),
            onDismiss = { if (popup === sheet) popup = null },
        ).also { sheet = it.first }
        val saveButton = materialFilledButton("Save", iconRes = R.drawable.ic_m3_check) {
            expressiveTransition(content)
            try {
                fieldLayout.error = null
                geminiKeys.save(input.text?.toString().orEmpty())
                setup.edit().putString("provider", AiProvider.GEMINI.name).apply()
                accessDenied = false
                awaitingLogin = false
                signInError = null
                sheet.dismiss()
                if (page == Page.SIGN_IN) show(Page.ACCESS) else refresh()
            } catch (_: IllegalArgumentException) {
                fieldLayout.error = getString(R.string.gemini_key_invalid)
            } catch (failure: Exception) {
                android.util.Log.w("Joyride", "Could not save Gemini API key", failure)
                fieldLayout.error = failure.message ?: getString(R.string.gemini_key_invalid)
            }
        }
        val cancelButton = materialOutlinedButton(getString(android.R.string.cancel)) {
            sheet.dismiss()
        }
        content.addView(materialCardSection(rows = listOf(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(16), dp(14), dp(16))
                addView(fieldLayout, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        )))
        content.addView(saveButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(18) })
        content.addView(cancelButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        popup = sheet
        sheet.show()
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
            dialog = MaterialAlertDialogBuilder(this, R.style.OptionsDialog)
                .setTitle(R.string.add_widget)
                .setMessage(R.string.manual_widget)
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

    private fun showChoice(
        title: String,
        subtitle: String? = null,
        choices: List<ExpressiveChoice>,
        selectedIndex: Int,
        onSelected: (Int) -> Unit,
    ) {
        if (choiceSheet?.isShowing == true) return
        lateinit var sheet: BottomSheetDialog
        sheet = showExpressiveChoiceSheet(
            title = title,
            subtitle = subtitle,
            choices = choices,
            selectedIndex = selectedIndex,
            onDismiss = { if (choiceSheet === sheet) choiceSheet = null },
            onSelected = onSelected,
        )
        choiceSheet = sheet
    }

    private fun chooseGeminiModel(onChanged: () -> Unit) {
        val models = geminiScreenSettings.availableModels
        val currentId = geminiScreenSettings.selectedModelId
        val selectedIndex = models.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
        val choices = models.map { option ->
            val subtitle = if (option.displayName.equals(option.id, ignoreCase = true)) null else option.id
            val badge = if (option.id == GeminiLiveModel.GEMINI_4_LIVE.modelId) "Recommended" else null
            ExpressiveChoice(option.displayName, subtitle, badge)
        }
        showChoice(
            title = getString(R.string.gemini_model_title),
            choices = choices,
            selectedIndex = selectedIndex,
        ) { which ->
            geminiScreenSettings.selectedModelId = models[which].id
            onChanged()
        }
    }

    private fun chooseGeminiVoice(onChanged: () -> Unit) {
        val voices = GeminiVoice.entries
        val choices = voices.map { ExpressiveChoice(it.voiceName ?: getString(R.string.gemini_voice_default)) }
        showChoice(
            title = getString(R.string.gemini_voice_title),
            choices = choices,
            selectedIndex = geminiScreenSettings.voice.ordinal,
        ) { which ->
            geminiScreenSettings.voice = voices[which]
            onChanged()
        }
    }

    private fun chooseGeminiTemperature(onChanged: () -> Unit) {
        val presets = GeminiTemperature.entries
        val choices = listOf(
            ExpressiveChoice(getString(R.string.gemini_temp_default)),
            ExpressiveChoice(getString(R.string.gemini_temp_focused)),
            ExpressiveChoice(getString(R.string.gemini_temp_balanced)),
            ExpressiveChoice(getString(R.string.gemini_temp_creative)),
        )
        showChoice(
            title = getString(R.string.gemini_temp_title),
            subtitle = getString(R.string.gemini_temp_notice),
            choices = choices,
            selectedIndex = geminiScreenSettings.temperature.ordinal,
        ) { which ->
            geminiScreenSettings.temperature = presets[which]
            onChanged()
        }
    }

    private fun chooseGeminiVad(onChanged: () -> Unit) {
        val profiles = GeminiVadProfile.entries
        val choices = listOf(
            ExpressiveChoice(getString(R.string.gemini_vad_low_noisy), badge = "Recommended"),
            ExpressiveChoice(getString(R.string.gemini_vad_balanced)),
            ExpressiveChoice(getString(R.string.gemini_vad_fast_quiet)),
        )
        showChoice(
            title = getString(R.string.gemini_vad_title),
            choices = choices,
            selectedIndex = geminiScreenSettings.vadProfile.ordinal,
        ) { which ->
            geminiScreenSettings.vadProfile = profiles[which]
            onChanged()
        }
    }

    private fun chooseGeminiMediaResolution(onChanged: () -> Unit) {
        val options = GeminiMediaResolution.entries
        val choices = listOf(
            ExpressiveChoice(getString(R.string.gemini_media_res_default)),
            ExpressiveChoice(getString(R.string.gemini_media_res_low)),
            ExpressiveChoice(getString(R.string.gemini_media_res_medium)),
            ExpressiveChoice(getString(R.string.gemini_media_res_high)),
        )
        showChoice(
            title = getString(R.string.gemini_media_res_title),
            choices = choices,
            selectedIndex = geminiScreenSettings.mediaResolution.ordinal,
        ) { which ->
            geminiScreenSettings.mediaResolution = options[which]
            onChanged()
        }
    }

    private fun showGeminiProfile() {
        val active = live
        var refreshingModels = false
        var profileShowing = false
        var refreshSettings: () -> Unit = {}
        lateinit var sheet: BottomSheetDialog
        val (_, content, _) = createExpressiveSheet(
            title = getString(R.string.gemini_profile_title),
            subtitle = if (active) getString(R.string.gemini_profile_settings_locked)
                else geminiScreenSettings.selectedModelOption.displayName,
        ).also { sheet = it.first }
        val progress = materialExpressiveLoader()
        lateinit var refreshModelsButton: MaterialButton
        val modelRow = MaterialOptionRow(this, getString(R.string.gemini_field_model), "", R.drawable.ic_m3_sparkle) {
            chooseGeminiModel(refreshSettings)
        }
        refreshModelsButton = materialTonalButton(getString(R.string.gemini_models_refresh), R.drawable.ic_m3_refresh) {
            if (active || refreshingModels) return@materialTonalButton
            val apiKey = try {
                if (!geminiKeys.configured) {
                    Toast.makeText(this, R.string.gemini_key_missing, Toast.LENGTH_LONG).show()
                    return@materialTonalButton
                }
                geminiKeys.read()
            } catch (_: Exception) {
                Toast.makeText(this, R.string.gemini_key_missing, Toast.LENGTH_LONG).show()
                return@materialTonalButton
            }
            refreshingModels = true
            refreshModelsButton.isEnabled = false
            refreshModelsButton.text = getString(R.string.gemini_models_refreshing)
            expressiveTransition(content)
            progress.visibility = View.VISIBLE
            Thread {
                val result = runCatching { GeminiModelCatalog.fetchSupportedModels(apiKey) }
                main.post {
                    refreshingModels = false
                    if (isDestroyed || isFinishing || !profileShowing) return@post
                    expressiveTransition(content)
                    progress.visibility = View.GONE
                    refreshModelsButton.isEnabled = !live
                    refreshModelsButton.text = getString(R.string.gemini_models_refresh)
                    result.onSuccess { fetched ->
                        if (fetched.isEmpty()) {
                            Toast.makeText(this, R.string.gemini_models_empty, Toast.LENGTH_LONG).show()
                        } else {
                            geminiScreenSettings.cachedModels = fetched
                            val currentId = geminiScreenSettings.selectedModelId
                            if (fetched.none { it.id == currentId }) {
                                geminiScreenSettings.selectedModelId = fetched.first().id
                            }
                            refreshSettings()
                            Toast.makeText(
                                this, getString(R.string.gemini_models_loaded, fetched.size),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }.onFailure { failure ->
                        val detail = failure.message?.take(48) ?: failure.javaClass.simpleName
                        Toast.makeText(
                            this, getString(R.string.gemini_models_failed, detail),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }.start()
        }
        val voiceRow = MaterialOptionRow(this, getString(R.string.gemini_field_voice), "", R.drawable.ic_m3_mic) {
            chooseGeminiVoice(refreshSettings)
        }
        val temperatureRow = MaterialOptionRow(this, getString(R.string.gemini_field_temperature), "", R.drawable.ic_m3_sliders) {
            chooseGeminiTemperature(refreshSettings)
        }
        val vadRow = MaterialOptionRow(this, getString(R.string.gemini_field_vad), "", R.drawable.ic_m3_settings) {
            chooseGeminiVad(refreshSettings)
        }
        val (thinkingRow, thinkingGroup) = materialSegmentedRow(
            title = getString(R.string.gemini_field_thinking),
            options = listOf(
                getString(R.string.gemini_thinking_short_minimal),
                getString(R.string.gemini_thinking_short_default),
            ),
            selectedIndex = geminiScreenSettings.thinkingMode.ordinal,
        ) { idx ->
            geminiScreenSettings.thinkingMode = GeminiThinkingMode.entries[idx]
        }
        val (paceRow, paceGroup) = materialSegmentedRow(
            title = getString(R.string.gemini_field_pace),
            options = listOf(
                getString(R.string.gemini_pace_short_balanced),
                getString(R.string.gemini_pace_short_responsive),
            ),
            selectedIndex = geminiScreenSettings.pace.ordinal,
        ) { idx ->
            geminiScreenSettings.pace = GeminiScreenPace.entries[idx]
        }
        val (detailRow, detailGroup) = materialSegmentedRow(
            title = getString(R.string.gemini_field_detail),
            options = listOf(
                getString(R.string.gemini_detail_short_standard),
                getString(R.string.gemini_detail_short_high),
            ),
            selectedIndex = geminiScreenSettings.imageDetail.ordinal,
        ) { idx ->
            geminiScreenSettings.imageDetail = GeminiImageDetail.entries[idx]
        }
        val mediaResRow = MaterialOptionRow(this, getString(R.string.gemini_field_media_res), "", R.drawable.ic_m3_widget) {
            chooseGeminiMediaResolution(refreshSettings)
        }
        val resetButton = materialOutlinedButton(getString(R.string.gemini_profile_reset), R.drawable.ic_m3_refresh) {
            geminiScreenSettings.resetToDefaults()
            expressiveTransition(content)
            refreshSettings()
            Toast.makeText(this, R.string.gemini_profile_reset_done, Toast.LENGTH_SHORT).show()
        }

        refreshSettings = {
            val selected = geminiScreenSettings.selectedModelOption
            modelRow.value = if (selected.displayName.equals(selected.id, ignoreCase = true)) selected.id
                else "${selected.displayName} (${selected.id})"
            voiceRow.value = geminiScreenSettings.voice.voiceName ?: getString(R.string.gemini_voice_default)
            temperatureRow.value = when (geminiScreenSettings.temperature) {
                GeminiTemperature.DEFAULT -> getString(R.string.gemini_temp_default)
                GeminiTemperature.FOCUSED -> getString(R.string.gemini_temp_focused)
                GeminiTemperature.BALANCED -> getString(R.string.gemini_temp_balanced)
                GeminiTemperature.CREATIVE -> getString(R.string.gemini_temp_creative)
            }
            vadRow.value = when (geminiScreenSettings.vadProfile) {
                GeminiVadProfile.LOW_NOISY -> getString(R.string.gemini_vad_low_noisy)
                GeminiVadProfile.BALANCED -> getString(R.string.gemini_vad_balanced)
                GeminiVadProfile.FAST_QUIET -> getString(R.string.gemini_vad_fast_quiet)
            }
            thinkingGroup.getChildAt(geminiScreenSettings.thinkingMode.ordinal)?.let { thinkingGroup.check(it.id) }
            paceGroup.getChildAt(geminiScreenSettings.pace.ordinal)?.let { paceGroup.check(it.id) }
            detailGroup.getChildAt(geminiScreenSettings.imageDetail.ordinal)?.let { detailGroup.check(it.id) }
            mediaResRow.value = when (geminiScreenSettings.mediaResolution) {
                GeminiMediaResolution.DEFAULT -> getString(R.string.gemini_media_res_default)
                GeminiMediaResolution.LOW -> getString(R.string.gemini_media_res_low)
                GeminiMediaResolution.MEDIUM -> getString(R.string.gemini_media_res_medium)
                GeminiMediaResolution.HIGH -> getString(R.string.gemini_media_res_high)
            }
        }
        listOf(modelRow, refreshModelsButton, voiceRow, temperatureRow, vadRow, mediaResRow, resetButton)
            .forEach { it.isEnabled = !active }
        listOf(thinkingRow to thinkingGroup, paceRow to paceGroup, detailRow to detailGroup).forEach { (row, group) ->
            row.alpha = if (active) 0.45f else 1f
            group.isEnabled = !active
            for (i in 0 until group.childCount) group.getChildAt(i).isEnabled = !active
        }

        fun addNote(resId: Int) {
            content.addView(label(
                getString(resId), size = 12, color = m3Muted, gravity = Gravity.START,
            ).apply { setPadding(dp(8), dp(6), dp(8), 0) })
        }

        val currentUsageValue = label("", size = 13, color = m3Text, weight = 400, gravity = Gravity.START)
        val lastUsageValue = label("", size = 13, color = m3Text, weight = 400, gravity = Gravity.START)
        fun usageRow(titleRes: Int, valueView: TextView) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(label(getString(titleRes), size = 12, color = m3Muted, weight = 500, gravity = Gravity.START))
            addView(valueView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(2) })
        }

        val refreshRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(refreshModelsButton, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(progress, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(10) })
        }

        content.addView(materialCardSection(
            getString(R.string.gemini_profile_model_section),
            listOf(modelRow),
            dividerInsetDp = 66,
        ))
        content.addView(refreshRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        addNote(R.string.gemini_model_notice)

        content.addView(materialCardSection(
            getString(R.string.gemini_profile_configuration),
            listOf(voiceRow, temperatureRow, vadRow, thinkingRow),
            dividerInsetDp = 16,
        ))
        addNote(R.string.gemini_temp_notice)
        addNote(R.string.gemini_thinking_notice)

        content.addView(materialCardSection(
            getString(R.string.gemini_profile_stream_section),
            listOf(paceRow, detailRow, mediaResRow),
            dividerInsetDp = 16,
        ))
        addNote(R.string.gemini_screen_settings_notice)
        content.addView(resetButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })

        content.addView(materialCardSection(
            getString(R.string.gemini_profile_usage),
            listOf(
                usageRow(R.string.gemini_usage_current_label, currentUsageValue),
                usageRow(R.string.gemini_usage_last_label, lastUsageValue),
            ),
        ))
        addNote(R.string.gemini_usage_disclaimer)

        refreshSettings()
        fun formatUsage(usage: GeminiTokenUsage?) =
            if (usage == null || usage.completedTurns == 0) getString(R.string.gemini_usage_unavailable)
            else getString(R.string.gemini_usage_counts, usage.modelId, usage.promptTokens,
                usage.responseTokens, usage.toolTokens, usage.thoughtsTokens, usage.totalTokens,
                usage.completedTurns)
        val refreshUsage = object : Runnable {
            override fun run() {
                val current = SkydiveForeground.active?.geminiUsage()
                currentUsageValue.text = formatUsage(current)
                lastUsageValue.text = formatUsage(geminiUsageStore.lastSession())
                if (profileShowing && live) main.postDelayed(this, 1_000L)
            }
        }
        val clearUsageButton = materialOutlinedButton(getString(R.string.gemini_usage_clear), destructive = true) {
            if (!geminiUsageStore.clearLastSession()) {
                android.util.Log.w("Joyride", "Could not clear previous Gemini usage")
            }
            expressiveTransition(content)
            refreshUsage.run()
            Toast.makeText(this, R.string.gemini_usage_cleared, Toast.LENGTH_SHORT).show()
        }
        content.addView(clearUsageButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        sheet.setOnShowListener {
            profileShowing = true
            refreshUsage.run()
        }
        sheet.setOnDismissListener {
            profileShowing = false
            main.removeCallbacks(refreshUsage)
            if (popup === sheet) popup = null
        }
        popup = sheet
        sheet.show()
    }

    private fun showWakeSettings() {
        val (shutdownLayout, shutdownInput) = materialTextField(
            labelText = getString(R.string.shutdown_phrase_label),
            hintText = WakeSettings.DEFAULT_SHUTDOWN_PHRASE,
            initialText = wakeSettings.shutdownPhrase,
            maxLength = 64,
        )
        lateinit var sheet: BottomSheetDialog
        val (_, content, _) = createExpressiveSheet(
            title = getString(R.string.wake_settings_title),
            subtitle = getString(R.string.wake_settings_notice),
            onDismiss = { if (popup === sheet) popup = null },
        ).also { sheet = it.first }
        val phraseCard = materialCardSection(rows = listOf(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(16), dp(14), dp(16))
                addView(shutdownLayout, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        ))
        val saveButton = materialFilledButton("Save", iconRes = R.drawable.ic_m3_check) {
            expressiveTransition(content)
            shutdownLayout.error = null
            val stop = shutdownInput.text?.toString()?.trim().orEmpty()
            if (!WakeSettings.isValidPhrase(stop)) {
                shutdownLayout.error = getString(R.string.wake_phrase_invalid)
                return@materialFilledButton
            }
            wakeSettings.shutdownPhrase = stop
            sheet.dismiss()
        }
        val cancelButton = materialOutlinedButton(getString(android.R.string.cancel)) {
            sheet.dismiss()
        }
        content.addView(phraseCard)
        content.addView(saveButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(18) })
        content.addView(cancelButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        popup = sheet
        sheet.show()
    }

    private fun openWriteSettings() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.fromParts("package", packageName, null)))
        } catch (_: ActivityNotFoundException) {
            openAppInfo()
        }
    }

    private fun showSafetySheet() {
        lateinit var sheet: BottomSheetDialog
        sheet = showExpressiveInfoSheet(
            title = getString(R.string.safety_sheet_title),
            subtitle = getString(R.string.menu_safety_rules_sub),
            sections = listOf(
                "Runs directly" to getString(R.string.safety_runs_directly),
                "Requires your approval" to getString(R.string.safety_requires_approval),
                "Never automated" to getString(R.string.safety_never_allowed),
            ),
            primaryLabel = getString(android.R.string.ok),
            onPrimary = {},
            onDismiss = { if (popup === sheet) popup = null },
        )
        popup = sheet
    }

    private fun showPrivacySheet() {
        lateinit var sheet: BottomSheetDialog
        sheet = showExpressiveInfoSheet(
            title = getString(R.string.privacy_sheet_title),
            subtitle = getString(R.string.menu_privacy_sub),
            sections = listOf(
                "API keys" to getString(R.string.privacy_keys),
                "Screen & microphone" to getString(R.string.privacy_sharing),
                "Wake phrase listener" to getString(R.string.privacy_wake),
            ),
            primaryLabel = getString(android.R.string.ok),
            onPrimary = {},
            onDismiss = { if (popup === sheet) popup = null },
        )
        popup = sheet
    }

    private fun showDiagnosticsSheet() {
        val logText = TextView(this).apply {
            text = JoyrideLog.readTail(this@MainActivity)
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(m3Text)
            setTextIsSelectable(true)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        lateinit var sheet: BottomSheetDialog
        val (_, content, _) = createExpressiveSheet(
            title = getString(R.string.diag_sheet_title),
            subtitle = getString(R.string.diag_sheet_sub),
            onDismiss = { if (popup === sheet) popup = null },
        ).also { sheet = it.first }
        content.addView(materialCardSection(rows = listOf(logText)))
        val refreshBtn = materialTonalButton(getString(R.string.diag_refresh_btn), R.drawable.ic_m3_refresh) {
            expressiveTransition(content)
            logText.text = JoyrideLog.readTail(this@MainActivity)
        }
        val shareBtn = materialFilledButton(getString(R.string.diag_share_btn), R.drawable.ic_m3_info) {
            val payload = JoyrideLog.readTail(this@MainActivity, maxBytes = 64_000)
            val share = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "Joyride diagnostics log")
                .putExtra(Intent.EXTRA_TEXT, payload)
            startActivity(Intent.createChooser(share, getString(R.string.diag_share_btn)))
        }
        val clearBtn = materialOutlinedButton(getString(R.string.diag_clear_btn), destructive = true) {
            JoyrideLog.clear(this@MainActivity)
            expressiveTransition(content)
            logText.text = JoyrideLog.readTail(this@MainActivity)
            Toast.makeText(this@MainActivity, R.string.diag_cleared, Toast.LENGTH_SHORT).show()
        }
        content.addView(refreshBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        content.addView(shareBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        content.addView(clearBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        popup = sheet
        sheet.show()
    }

    private fun showAboutSheet() {
        val info = packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        val version = "${info.versionName ?: "—"} (${info.longVersionCode})"
        val buildKind = if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) "Debug" else "Release"
        lateinit var sheet: BottomSheetDialog
        sheet = showExpressiveInfoSheet(
            title = getString(R.string.about_sheet_title),
            subtitle = "Version $version · $buildKind",
            sections = listOf(
                "App details" to "Package: $packageName\nProvider: ${
                    getString(if (provider == AiProvider.OPENAI) R.string.provider_openai else R.string.provider_gemini)
                }\nAndroid API: ${Build.VERSION.SDK_INT}",
                "Credits" to "An experiment by fun.inc.\nNot affiliated with OpenAI or Google.",
            ),
            primaryLabel = getString(R.string.about_source_btn),
            onPrimary = { browse(Uri.parse("https://github.com/fundotinc/joyride")) },
            secondaryLabel = getString(R.string.about_credit_btn),
            onSecondary = { browse(Uri.parse("https://fun.inc/")) },
            onDismiss = { if (popup === sheet) popup = null },
        )
        popup = sheet
    }

    private fun options(@Suppress("UNUSED_PARAMETER") anchor: View) {
        if (pendingStart || signing || popup?.isShowing == true || choiceSheet?.isShowing == true) return
        val sections = if (live) {
            if (provider != AiProvider.GEMINI) return
            listOf(
                ActionMenuSection(
                    header = getString(R.string.menu_section_assistant),
                    items = listOf(
                        ActionMenuItem(
                            title = getString(R.string.gemini_profile),
                            subtitle = geminiScreenSettings.selectedModelOption.displayName,
                            iconRes = R.drawable.ic_m3_sliders,
                            badge = getString(R.string.menu_status_active),
                            badgeTone = BadgeTone.POSITIVE,
                        ) { showGeminiProfile() }
                    ),
                ),
                ActionMenuSection(
                    header = getString(R.string.menu_section_about),
                    items = listOf(
                        ActionMenuItem(
                            title = getString(R.string.menu_safety_rules),
                            subtitle = getString(R.string.menu_safety_rules_sub),
                            iconRes = R.drawable.ic_m3_shield,
                        ) { showSafetySheet() },
                        ActionMenuItem(
                            title = getString(R.string.menu_privacy),
                            subtitle = getString(R.string.menu_privacy_sub),
                            iconRes = R.drawable.ic_m3_info,
                        ) { showPrivacySheet() },
                        ActionMenuItem(
                            title = getString(R.string.menu_diagnostics),
                            subtitle = getString(R.string.menu_diagnostics_sub),
                            iconRes = R.drawable.ic_m3_sliders,
                        ) { showDiagnosticsSheet() },
                    ),
                ),
            )
        } else {
            val micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val canWriteSettings = Settings.System.canWrite(this)
            val versionTag = packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0)).versionName
            val assistantItems = buildList {
                add(ActionMenuItem(
                    title = getString(R.string.provider_menu),
                    subtitle = getString(
                        if (provider == AiProvider.OPENAI) R.string.provider_openai else R.string.provider_gemini
                    ),
                    iconRes = R.drawable.ic_m3_sparkle,
                ) {
                    showChoice(
                        title = getString(R.string.choose_provider),
                        choices = listOf(
                            ExpressiveChoice(getString(R.string.provider_openai)),
                            ExpressiveChoice(getString(R.string.provider_gemini)),
                        ),
                        selectedIndex = provider.ordinal,
                    ) { which ->
                        selectProvider(if (which == 0) AiProvider.OPENAI else AiProvider.GEMINI)
                    }
                })
                if (provider == AiProvider.GEMINI) {
                    add(ActionMenuItem(
                        title = getString(R.string.gemini_profile),
                        subtitle = geminiScreenSettings.selectedModelOption.displayName,
                        iconRes = R.drawable.ic_m3_sliders,
                    ) { showGeminiProfile() })
                }
                add(ActionMenuItem(
                    title = getString(R.string.wake_settings),
                    subtitle = "\"${wakeSettings.shutdownPhrase}\"",
                    iconRes = R.drawable.ic_m3_mic,
                    badge = getString(R.string.menu_badge_in_session),
                    badgeTone = BadgeTone.NEUTRAL,
                ) { showWakeSettings() })
            }
            val permissionItems = listOf(
                ActionMenuItem(
                    title = getString(R.string.menu_perm_controls),
                    subtitle = getString(R.string.controls_name),
                    iconRes = R.drawable.ic_m3_shield,
                    badge = getString(if (controlsEnabled) R.string.menu_status_on else R.string.menu_status_enable),
                    badgeTone = if (controlsEnabled) BadgeTone.POSITIVE else BadgeTone.WARNING,
                ) { enableAccess() },
                ActionMenuItem(
                    title = getString(R.string.menu_perm_mic),
                    iconRes = R.drawable.ic_m3_mic,
                    badge = getString(if (micGranted) R.string.menu_status_allowed else R.string.menu_status_allow),
                    badgeTone = if (micGranted) BadgeTone.POSITIVE else BadgeTone.WARNING,
                ) {
                    if (micGranted) openAppInfo()
                    else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE_MENU)
                },
                ActionMenuItem(
                    title = getString(R.string.menu_perm_write_settings),
                    subtitle = getString(R.string.menu_perm_write_settings_sub),
                    iconRes = R.drawable.ic_m3_settings,
                    badge = getString(if (canWriteSettings) R.string.menu_status_allowed else R.string.menu_status_allow),
                    badgeTone = if (canWriteSettings) BadgeTone.POSITIVE else BadgeTone.WARNING,
                ) { openWriteSettings() },
                ActionMenuItem(
                    title = getString(R.string.menu_app_info),
                    subtitle = getString(R.string.menu_app_info_sub),
                    iconRes = R.drawable.ic_m3_settings,
                ) { openAppInfo() },
                ActionMenuItem(
                    title = getString(R.string.menu_safety_rules),
                    subtitle = getString(R.string.menu_safety_rules_sub),
                    iconRes = R.drawable.ic_m3_shield,
                ) { showSafetySheet() },
            )
            val shortcutItems = buildList {
                add(ActionMenuItem(
                    title = getString(R.string.add_widget),
                    iconRes = R.drawable.ic_m3_widget,
                ) { addWidget() })
                add(ActionMenuItem(
                    title = getString(R.string.add_tile),
                    iconRes = R.drawable.ic_m3_tile,
                ) { addTile() })
                add(ActionMenuItem(
                    title = getString(R.string.menu_shortcut_accessibility),
                    subtitle = getString(R.string.menu_shortcut_accessibility_sub),
                    iconRes = R.drawable.ic_m3_shield,
                ) {
                    try {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            .putExtra(":settings:fragment_args_key", controls.flattenToString()))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(this@MainActivity, "Open Accessibility in Android Settings.", Toast.LENGTH_LONG).show()
                    }
                })
                if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                    add(ActionMenuItem(
                        title = getString(R.string.replay_setup),
                        iconRes = R.drawable.ic_m3_refresh,
                    ) {
                        unwrapped = false
                        show(Page.WELCOME)
                    })
                }
            }
            val accountItems = buildList {
                if (!accessDenied) add(ActionMenuItem(
                    title = getString(if (provider == AiProvider.OPENAI) R.string.switch_account else R.string.edit_gemini_key),
                    iconRes = R.drawable.ic_m3_key,
                ) { signIn() })
                add(ActionMenuItem(
                    title = getString(if (provider == AiProvider.OPENAI) R.string.sign_out else R.string.remove_gemini_key),
                    iconRes = R.drawable.ic_m3_logout,
                    destructive = true,
                    showChevron = false,
                ) {
                    accessDenied = false
                    awaitingLogin = false
                    if (provider == AiProvider.OPENAI) login.signOut() else geminiKeys.clear()
                    if (provider == AiProvider.GEMINI && !geminiUsageStore.clearLastSession())
                        android.util.Log.w("Joyride", "Could not clear previous Gemini usage")
                    setup.edit().remove("finished").apply()
                    message = ""
                    show(Page.SIGN_IN)
                })
            }
            val aboutItems = listOf(
                ActionMenuItem(
                    title = getString(R.string.menu_privacy),
                    subtitle = getString(R.string.menu_privacy_sub),
                    iconRes = R.drawable.ic_m3_shield,
                ) { showPrivacySheet() },
                ActionMenuItem(
                    title = getString(R.string.menu_diagnostics),
                    subtitle = getString(R.string.menu_diagnostics_sub),
                    iconRes = R.drawable.ic_m3_sliders,
                ) { showDiagnosticsSheet() },
                ActionMenuItem(
                    title = getString(R.string.menu_about),
                    iconRes = R.drawable.ic_m3_info,
                    badge = versionTag?.let { "v$it" },
                ) { showAboutSheet() },
            )
            listOf(
                ActionMenuSection(getString(R.string.menu_section_assistant), assistantItems),
                ActionMenuSection(getString(R.string.menu_section_permissions), permissionItems),
                ActionMenuSection(getString(R.string.menu_section_shortcuts), shortcutItems),
                ActionMenuSection(getString(R.string.menu_section_account), accountItems),
                ActionMenuSection(getString(R.string.menu_section_about), aboutItems),
            )
        }
        lateinit var sheet: BottomSheetDialog
        sheet = showMaterialActionSheet(
            title = getString(R.string.menu_title),
            subtitle = getString(if (live) R.string.menu_subtitle_live else R.string.menu_subtitle_idle),
            sections = sections,
            onDismiss = { if (popup === sheet) popup = null },
        )
        popup = sheet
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
        choiceSheet?.dismiss()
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
        private const val MICROPHONE_MENU = 4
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

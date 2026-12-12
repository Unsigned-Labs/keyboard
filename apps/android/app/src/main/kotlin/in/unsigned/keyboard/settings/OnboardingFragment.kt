package `in`.unsigned.keyboard.settings

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import `in`.unsigned.keyboard.R
import `in`.unsigned.keyboard.SettingsActivity
import `in`.unsigned.keyboard.packs.PackInfo
import `in`.unsigned.keyboard.packs.PackRepository
import `in`.unsigned.keyboard.registry.CatalogSignature
import `in`.unsigned.keyboard.registry.RegistryCatalog
import `in`.unsigned.keyboard.registry.RegistryClient
import `in`.unsigned.keyboard.registry.RegistryPack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Multi-step Indian language onboarding flow matching SettingsUi monochrome styling.
 *
 * Step 1 (SELECT_LANGUAGES): Offline welcome & searchable multi-select Indian languages.
 *   Continuing with 0 selected languages completes onboarding with ZERO network calls.
 * Step 2 (CHOOSE_PACKS): Loads the registry catalog via RegistryClient (signature verified, except
 *   from a debug build's local test registry),
 *   shows each selected language's ways to type and extras from catalog data (nothing preselected),
 *   with download sizes.
 * Step 3 (INSTALLING): Downloads verified typing pack bundles and optional models, installs
 *   atomically via PackRepository, enables newly installed input methods on the globe key,
 *   marks onboarding complete, and transitions to HomeSettingsFragment.
 */
class OnboardingFragment : Fragment() {
    private val controller = OnboardingViewController(this)

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = controller.onCreateView(savedInstanceState)

    override fun onResume() {
        super.onResume()
        controller.onResume()
    }

    override fun onStop() {
        controller.onStop()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        controller.onSaveInstanceState(outState)
        super.onSaveInstanceState(outState)
    }

    companion object {
        const val ARG_FIRST_RUN = "first_run"
        const val ARG_LANGUAGES = "languages"
        const val ARG_WAYS_ONLY = "ways_only"

        /**
         * [languages] start ticked in step 1. With [waysOnly], as when adding another way to type a
         * language, the page opens straight on their ways to type.
         */
        fun newInstance(firstRun: Boolean, languages: List<String> = emptyList(), waysOnly: Boolean = false): OnboardingFragment =
            OnboardingFragment().apply {
                arguments = Bundle().apply {
                    putBoolean(ARG_FIRST_RUN, firstRun)
                    putStringArrayList(ARG_LANGUAGES, ArrayList(languages))
                    putBoolean(ARG_WAYS_ONLY, waysOnly)
                }
            }
    }
}

/**
 * Controller holding onboarding UI state, rendering, and network/install coroutines.
 * Kept separate from [OnboardingFragment] so Fragment lifecycle stays minimal.
 */
private class OnboardingViewController(private val fragment: OnboardingFragment) {
    private enum class Step {
        SELECT_LANGUAGES,
        CHOOSE_PACKS,
        INSTALLING,
    }

    private val context get() = fragment.context
    private val activity get() = fragment.activity
    private val isAdded get() = fragment.isAdded
    private val lifecycleScope get() = fragment.lifecycleScope
    private fun requireContext() = fragment.requireContext()
    private fun requireActivity() = fragment.requireActivity()
    private fun getString(resId: Int): String = fragment.getString(resId)
    private fun getString(resId: Int, vararg formatArgs: Any): String = fragment.getString(resId, *formatArgs)

    private val prefs get() = PreferenceManager.getDefaultSharedPreferences(requireContext())
    private val firstRun get() = fragment.arguments?.getBoolean(OnboardingFragment.ARG_FIRST_RUN, false) == true
    /** Opened for the ways to type of the given languages: no language list. */
    private val waysOnly get() = fragment.arguments?.getBoolean(OnboardingFragment.ARG_WAYS_ONLY, false) == true

    private var step: Step = Step.SELECT_LANGUAGES
    private val selectedLanguages = LinkedHashSet<String>()
    private var searchQuery: String = ""

    // Step 2 registry state
    private var catalogLoading: Boolean = false
    private var catalogError: String? = null
    private var catalog: RegistryCatalog? = null
    private var languageSetups: List<LanguageSetup> = emptyList()
    private val selectedPackIds = LinkedHashSet<String>()
    /** Languages whose "More word suggestions" switch is on. */
    private val moreWordsLanguages = LinkedHashSet<String>()

    // Step 3 install state
    private var installInProgress: Boolean = false
    private var installStatusText: String = ""
    private var installProgressPercent: Int = 0
    private var installIndeterminate: Boolean = true
    private var installError: String? = null

    // Active network transport / coroutine job
    private var activeClient: RegistryClient? = null
    private var activeJob: Job? = null

    // View handles
    private var rootLayout: LinearLayout? = null
    private var scrollView: ScrollView? = null
    private var scrollContent: LinearLayout? = null
    private var footerBar: LinearLayout? = null
    private var languageListContainer: LinearLayout? = null
    private var imeStatusContainer: LinearLayout? = null
    private var installStatusView: TextView? = null
    private var installProgressBar: ProgressBar? = null

    fun onCreateView(savedInstanceState: Bundle?): View {
        if (savedInstanceState == null) {
            fragment.arguments?.getStringArrayList(OnboardingFragment.ARG_LANGUAGES)?.let(selectedLanguages::addAll)
        } else {
            val savedStep = savedInstanceState.getString(STATE_STEP)
            step = runCatching { Step.valueOf(savedStep.orEmpty()) }.getOrDefault(Step.SELECT_LANGUAGES)
            selectedLanguages.clear()
            selectedLanguages.addAll(savedInstanceState.getStringArrayList(STATE_LANGUAGES).orEmpty())
            searchQuery = savedInstanceState.getString(STATE_SEARCH).orEmpty()
            selectedPackIds.clear()
            selectedPackIds.addAll(savedInstanceState.getStringArrayList(STATE_PACKS).orEmpty())
            moreWordsLanguages.clear()
            moreWordsLanguages.addAll(savedInstanceState.getStringArrayList(STATE_MORE_WORDS).orEmpty())
            // If recreated while in Step 3 without active job, step back cleanly to Step 1.
            if (step == Step.INSTALLING) step = Step.SELECT_LANGUAGES
            if (step == Step.CHOOSE_PACKS && catalog == null) {
                catalogError = getString(R.string.onboarding_loading_title)
            }
        }

        val context = requireContext()
        val palette = SettingsPalette.of(context)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.canvas)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, context.dp(24))
        }
        val scroll = ScrollView(context).apply {
            setBackgroundColor(palette.canvas)
            isFillViewport = true
            addView(
                content,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.canvas)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(footer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        rootLayout = root
        scrollView = scroll
        scrollContent = content
        footerBar = footer

        PackRepository.ensureLoaded(context)
        if (waysOnly && selectedLanguages.isNotEmpty()) beginRegistryCheck() else renderCurrentStep()
        return root
    }

    fun onResume() {
        if (step == Step.SELECT_LANGUAGES) {
            renderImeStatusStrip()
        }
    }

    fun onStop() {
        cancelActiveWork()
        if (step == Step.CHOOSE_PACKS && catalogLoading) {
            catalogLoading = false
            catalogError = getString(R.string.onboarding_cancel)
            if (isAdded) renderCurrentStep()
        } else if (step == Step.INSTALLING && installInProgress) {
            installInProgress = false
            installError = getString(R.string.onboarding_cancel)
            if (isAdded) renderCurrentStep()
        }
    }

    fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_STEP, step.name)
        outState.putStringArrayList(STATE_LANGUAGES, ArrayList(selectedLanguages))
        outState.putString(STATE_SEARCH, searchQuery)
        outState.putStringArrayList(STATE_PACKS, ArrayList(selectedPackIds))
        outState.putStringArrayList(STATE_MORE_WORDS, ArrayList(moreWordsLanguages))
    }

    private fun cancelActiveWork() {
        val transport = activeClient
        activeJob?.cancel()
        activeJob = null
        activeClient = null
        transport?.cancel()
    }

    private fun renderCurrentStep() {
        when (step) {
            Step.SELECT_LANGUAGES -> renderStep1()
            Step.CHOOSE_PACKS -> renderStep2()
            Step.INSTALLING -> renderStep3()
        }
    }

    // ============================================================================================
    // Step 1: Welcome & Select Indian Languages (100% offline)
    // ============================================================================================

    private fun renderStep1() {
        val context = context ?: return
        val content = scrollContent ?: return
        val palette = SettingsPalette.of(context)

        content.removeAllViews()
        installStatusView = null
        installProgressBar = null

        if (firstRun) {
            content.addView(createStepHeader(
                badge = getString(R.string.onboarding_step_1_badge),
                title = getString(R.string.onboarding_welcome_title),
                subtitle = getString(R.string.onboarding_welcome_subtitle),
                showBack = false,
            ))
        } else {
            content.addView(createBackHeader(
                context,
                palette,
                getString(R.string.onboarding_add_languages_button),
                getString(R.string.onboarding_reentry_subtitle),
            ) { requireActivity().onBackPressedDispatcher.onBackPressed() })
        }

        // Non-blocking system keyboard status strip (only visible if keyboard isn't default yet)
        val statusHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        imeStatusContainer = statusHost
        content.addView(statusHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        renderImeStatusStrip()

        // Search bar (kept outside listContainer so typing never loses focus)
        val clearButton = ImageButton(context).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setColorFilter(palette.inkMuted)
            contentDescription = getString(R.string.onboarding_search_clear)
            background = rippleDrawable(palette.ripple, radiusPx = context.dpF(18f))
            visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(context.dp(36), context.dp(36))
        }
        val searchInput = EditText(context).apply {
            setText(searchQuery)
            setSelection(searchQuery.length)
            hint = getString(R.string.onboarding_search_hint)
            setTextColor(palette.ink)
            setHintTextColor(palette.inkMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = SettingsTypography.body(context)
            background = null
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            if (Build.VERSION.SDK_INT >= 26) imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchQuery = s?.toString().orEmpty()
                    clearButton.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                    renderLanguageList()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        clearButton.setOnClickListener { searchInput.setText("") }

        content.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(48)
            setPadding(context.dp(14), 0, context.dp(8), 0)
            background = roundedDrawable(palette.surfaceSubtle, context.dpF(24f), palette.border, context.dp(1))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                context.dp(48),
            ).apply { setMargins(context.dp(16), context.dp(18), context.dp(16), 0) }
            addView(createIconView(context, R.drawable.ic_ui_search, 20, palette.inkMuted))
            addView(searchInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginStart = context.dp(10)
            })
            addView(clearButton)
        })

        val listHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        languageListContainer = listHost
        content.addView(listHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        renderLanguageList()
        renderStep1Footer()
    }

    private fun renderImeStatusStrip() {
        val context = context ?: return
        val host = imeStatusContainer ?: return
        val palette = SettingsPalette.of(context)
        host.removeAllViews()

        val imeManager = context.getSystemService(InputMethodManager::class.java)
        val isEnabled = imeManager.enabledInputMethodList.any { it.packageName == context.packageName }
        val defaultIme = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        val isDefault = isEnabled && defaultIme.startsWith("${context.packageName}/")
        if (isDefault) return

        val strip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(14), context.dp(12), context.dp(12), context.dp(12))
            background = roundedDrawable(palette.surface, context.dpF(16f), palette.borderStrong, context.dp(1))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(context.dp(16), context.dp(16), context.dp(16), 0) }

            addView(FrameLayout(context).apply {
                background = roundedDrawable(palette.iconTile, context.dpF(10f))
                layoutParams = LinearLayout.LayoutParams(context.dp(34), context.dp(34)).apply {
                    marginEnd = context.dp(12)
                }
                addView(createIconView(context, R.drawable.ic_ui_keys, 18, palette.ink).apply {
                    layoutParams = FrameLayout.LayoutParams(context.dp(18), context.dp(18), Gravity.CENTER)
                })
            })

            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = getString(if (isEnabled) R.string.ui_status_enabled_title else R.string.ui_status_disabled_title)
                    setTextColor(palette.ink)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = SettingsTypography.bold(context)
                })
                addView(TextView(context).apply {
                    text = getString(if (isEnabled) R.string.ui_status_enabled_desc else R.string.ui_status_disabled_desc)
                    setTextColor(palette.inkMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = context.dp(2) }
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(10)
            })

            addView(TextView(context).apply {
                text = getString(if (isEnabled) R.string.ui_status_choose_cta else R.string.ui_status_enable_cta)
                setTextColor(palette.invertedInk)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = SettingsTypography.bold(context)
                gravity = Gravity.CENTER
                minimumHeight = context.dp(36)
                setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
                background = rippleDrawable(
                    palette.invertedRipple,
                    roundedDrawable(palette.invertedBg, context.dpF(10f)),
                    context.dpF(10f),
                )
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (isEnabled) imeManager.showInputMethodPicker()
                    else fragment.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                }
            })
        }
        host.addView(strip)
    }

    private fun renderLanguageList() {
        val context = context ?: return
        val host = languageListContainer ?: return
        val palette = SettingsPalette.of(context)
        host.removeAllViews()

        val installedCodes = OnboardingState.installedLanguageCodes(PackRepository.typingMethods())
        val filtered = OnboardingState.filterLanguages(searchQuery)

        if (filtered.isEmpty()) {
            host.addSettingsSection(palette, topMarginDp = 16) {
                noteRow(getString(R.string.onboarding_no_language_matches, searchQuery.trim()))
            }
            return
        }

        host.addSettingsSection(
            palette,
            title = getString(
                if (searchQuery.isNotBlank()) R.string.onboarding_section_search_results else R.string.onboarding_section_languages,
            ),
            topMarginDp = 18,
        ) {
            for (lang in filtered) {
                customRow(buildLanguageRow(palette, lang, OnboardingState.isLanguageInstalled(lang, installedCodes)))
            }
        }
    }

    private fun buildLanguageRow(
        palette: SettingsPalette,
        language: IndianLanguage,
        installed: Boolean,
    ): LinearLayout {
        val context = requireContext()
        val checkboxHolder = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(context.dp(22), context.dp(22)).apply {
                marginEnd = context.dp(14)
            }
        }
        fun syncCheckbox() {
            checkboxHolder.removeAllViews()
            checkboxHolder.addView(createCheckboxBadge(context, palette, language.code in selectedLanguages))
        }
        syncCheckbox()

        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(58)
            setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(12))
            background = rippleDrawable(palette.ripple)
            isClickable = true
            isFocusable = true

            addView(checkboxHolder)

            val nameView = TextView(context).apply {
                text = language.displayLabel
                setTextColor(palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                typeface = SettingsTypography.medium(context)
            }
            addView(nameView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(8)
            })

            if (installed) {
                addView(createMonoBadge(context, palette, getString(R.string.onboarding_badge_installed)))
            }

            actAsCheckable(
                "android.widget.CheckBox",
                { language.displayLabel },
                { language.code in selectedLanguages },
                labelView = nameView,
            )

            setOnClickListener {
                if (!selectedLanguages.add(language.code)) {
                    selectedLanguages.remove(language.code)
                }
                syncCheckbox()
                renderStep1Footer()
            }
        }
    }

    private fun renderStep1Footer() {
        val context = context ?: return
        val footer = footerBar ?: return
        val palette = SettingsPalette.of(context)
        footer.removeAllViews()

        footer.addView(View(context).apply {
            setBackgroundColor(palette.border)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1))
        })

        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(14))
        }

        if (selectedLanguages.isEmpty()) {
            val label = getString(if (firstRun) R.string.onboarding_continue_english else R.string.onboarding_done)
            inner.addView(
                createPrimaryButton(context, palette, label) {
                    // Zero network calls when no Indian languages are selected.
                    completeOnboarding(summaryToast = null)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        } else {
            inner.addView(TextView(context).apply {
                val source = RegistryInstaller.source
                text = if (source.signed) {
                    getString(R.string.onboarding_privacy_note, java.net.URI(source.origin).host)
                } else {
                    getString(R.string.onboarding_privacy_note_local, source.origin)
                }
                setTextColor(palette.inkMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = SettingsTypography.body(context)
                setLineSpacing(0f, 1.3f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = context.dp(10) }
            })
            inner.addView(
                createPrimaryButton(
                    context,
                    palette,
                    getString(R.string.onboarding_check_packs_cta, selectedLanguages.size),
                ) {
                    beginRegistryCheck()
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            if (firstRun) {
                inner.addView(
                    createSecondaryButton(context, palette, getString(R.string.onboarding_skip_english)) {
                        completeOnboarding(summaryToast = null)
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = context.dp(8)
                    },
                )
            }
        }
        footer.addView(inner)
    }

    // ============================================================================================
    // Step 2: Check Registry & Choose Packs to Install
    // ============================================================================================

    private fun beginRegistryCheck() {
        cancelActiveWork()
        // Explicit user tap grants registry access consent before any network call.
        prefs.edit().putBoolean(RegistryInstaller.PREF_CONSENT, true).apply()

        step = Step.CHOOSE_PACKS
        catalogLoading = true
        catalogError = null
        catalog = null
        languageSetups = emptyList()
        selectedPackIds.clear()
        moreWordsLanguages.clear()
        renderStep2()

        val appCtx = requireContext().applicationContext
        val sharedPrefs = prefs
        val transport = RegistryInstaller.createClient {
            sharedPrefs.getBoolean(RegistryInstaller.PREF_CONSENT, false)
        }
        activeClient = transport
        activeJob = lifecycleScope.launch {
            try {
                val fetched = withContext(Dispatchers.IO) {
                    RegistryInstaller.fetchCatalog(sharedPrefs, transport).catalog
                }
                ensureActive()
                val installedPacks = PackRepository.packs().associateBy { it.id }
                val installedModels = RegistryInstaller.installedModels(appCtx)
                val setups = OnboardingState.languageSetups(
                    selectedLanguageCodes = selectedLanguages,
                    catalog = fetched,
                    installedPacks = installedPacks,
                    installedModels = installedModels,
                )
                catalog = fetched
                languageSetups = setups
                // Nothing is preselected: the catalog says what exists, not what to pick.
                selectedPackIds.clear()
                moreWordsLanguages.clear()
                catalogLoading = false
                catalogError = null
                activeClient = null
                activeJob = null
                if (isAdded) renderStep2()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                catalogLoading = false
                catalogError = e.message?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.onboarding_error_title)
                activeClient = null
                activeJob = null
                if (isAdded) renderStep2()
            } finally {
                if (activeClient === transport) {
                    activeClient = null
                    activeJob = null
                }
            }
        }
    }

    private fun renderStep2() {
        val context = context ?: return
        val content = scrollContent ?: return
        val palette = SettingsPalette.of(context)

        content.removeAllViews()
        languageListContainer = null
        imeStatusContainer = null
        installStatusView = null
        installProgressBar = null

        val oneLanguage = selectedLanguages.singleOrNull()?.let { code ->
            OnboardingState.languageForCode(code)?.englishName ?: LanguageDisplay.displayNameForCode(code)
        }
        if (waysOnly && oneLanguage != null) {
            content.addView(createBackHeader(
                context,
                palette,
                getString(R.string.packs_add_way, oneLanguage),
                getString(R.string.setup_add_way_subtitle),
            ) { leaveStep2() })
        } else {
            content.addView(createStepHeader(
                badge = getString(R.string.onboarding_step_2_badge),
                title = getString(R.string.onboarding_step2_title),
                subtitle = getString(R.string.onboarding_step2_subtitle),
                showBack = true,
                onBack = ::leaveStep2,
            ))
        }

        when {
            catalogLoading -> renderStep2Loading(content, palette)
            catalogError != null -> renderStep2Error(content, palette, catalogError.orEmpty())
            else -> renderStep2Loaded(content, palette)
        }
        renderStep2Footer()
    }

    private fun renderStep2Loading(content: LinearLayout, palette: SettingsPalette) {
        val context = requireContext()
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(context.dp(20), context.dp(28), context.dp(20), context.dp(24))
            background = roundedDrawable(palette.surface, context.dpF(16f), palette.border, context.dp(1))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(context.dp(16), context.dp(24), context.dp(16), 0) }

            addView(ProgressBar(context).apply {
                isIndeterminate = true
                indeterminateTintList = ColorStateList.valueOf(palette.ink)
                layoutParams = LinearLayout.LayoutParams(context.dp(36), context.dp(36))
            })
            addView(TextView(context).apply {
                text = getString(R.string.onboarding_loading_title)
                setTextColor(palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = SettingsTypography.bold(context)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = context.dp(16) }
            })
            addView(TextView(context).apply {
                val source = RegistryInstaller.source
                text = if (source.signed) {
                    getString(R.string.onboarding_loading_desc, source.origin, CatalogSignature.UNSIGNED_REGISTRY_NPUB_SHORT)
                } else {
                    getString(R.string.onboarding_loading_desc_local, source.origin)
                }
                setTextColor(palette.inkMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = SettingsTypography.body(context)
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.35f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = context.dp(8) }
            })
            addView(
                createSecondaryButton(context, palette, getString(R.string.onboarding_cancel)) { leaveStep2() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(20)
                },
            )
        }
        content.addView(card)
    }

    /** Back from the ways to type: to the language list, or out when opened for one language. */
    private fun leaveStep2() {
        cancelActiveWork()
        catalogLoading = false
        if (waysOnly) {
            requireActivity().onBackPressedDispatcher.onBackPressed()
        } else {
            step = Step.SELECT_LANGUAGES
            renderStep1()
        }
    }

    private fun renderStep2Error(content: LinearLayout, palette: SettingsPalette, errorMessage: String) {
        val context = requireContext()
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(20), context.dp(20), context.dp(20), context.dp(20))
            background = roundedDrawable(palette.surface, context.dpF(16f), palette.border, context.dp(1))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(context.dp(16), context.dp(24), context.dp(16), 0) }

            addView(TextView(context).apply {
                text = getString(R.string.onboarding_error_title)
                setTextColor(palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = SettingsTypography.bold(context)
            })
            addView(TextView(context).apply {
                text = errorMessage
                setTextColor(palette.inkMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = SettingsTypography.body(context)
                setLineSpacing(0f, 1.35f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = context.dp(8) }
            })
            addView(
                createPrimaryButton(context, palette, getString(R.string.onboarding_retry)) {
                    beginRegistryCheck()
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(18)
                },
            )
            addView(
                createSecondaryButton(context, palette, getString(R.string.onboarding_back)) { leaveStep2() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(8)
                },
            )
            // Adding languages later, Back is the way out; only the first setup can be skipped.
            if (firstRun) addView(
                createSecondaryButton(context, palette, getString(R.string.onboarding_error_skip)) {
                    completeOnboarding(summaryToast = null)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(8)
                },
            )
        }
        content.addView(card)
    }

    private fun renderStep2Loaded(content: LinearLayout, palette: SettingsPalette) {
        val context = requireContext()

        content.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(context.dp(20), context.dp(12), context.dp(20), 0) }
            val source = RegistryInstaller.source
            if (source.signed) addView(createIconView(context, R.drawable.ic_ui_shield_check, 16, palette.inkMuted))
            addView(TextView(context).apply {
                text = if (source.signed) {
                    getString(R.string.onboarding_verified_badge, CatalogSignature.UNSIGNED_REGISTRY_NPUB_SHORT)
                } else {
                    getString(R.string.onboarding_local_registry_badge, source.origin)
                }
                setTextColor(if (source.signed) palette.inkMuted else palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = SettingsTypography.mono(context)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { if (source.signed) marginStart = context.dp(6) }
            })
        })

        // Rows refresh in place when the selection changes, so focus and scroll position stay put.
        val rowUpdaters = ArrayList<() -> Unit>()
        fun syncSelectionUi() {
            for (update in rowUpdaters) update()
            renderStep2Footer()
        }

        for (setup in languageSetups) {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedDrawable(palette.surface, context.dpF(16f), palette.border, context.dp(1))
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(context.dp(16), context.dp(18), context.dp(16), 0) }
            }
            card.addView(TextView(context).apply {
                text = setup.language.displayLabel
                setTextColor(palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = SettingsTypography.bold(context)
                isFocusable = true
                ViewCompat.setAccessibilityHeading(this, true)
                setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(12))
            })

            if (!setup.canType) {
                card.addView(createDivider(context, palette))
                card.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(16))
                    addView(TextView(context).apply {
                        text = getString(R.string.setup_no_way_title, setup.language.englishName)
                        setTextColor(palette.ink)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = SettingsTypography.medium(context)
                    })
                    addView(createRowText(context, palette, getString(R.string.setup_no_way_desc), topMarginDp = 4))
                })
                content.addView(card)
                continue
            }

            card.addView(createDivider(context, palette))
            card.addView(createSectionLabel(context, palette, getString(R.string.setup_ways_to_type)))
            setup.waysToType.forEachIndexed { index, option ->
                if (index > 0) card.addView(createDivider(context, palette))
                val tags = listOf(
                    if (option.hasWordSuggestions) {
                        OptionTag(getString(R.string.setup_word_suggestions), strong = true)
                    } else {
                        OptionTag(getString(R.string.setup_no_word_suggestions), strong = false)
                    },
                    statusTag(option),
                )
                card.addView(buildOptionRow(
                    context, palette, rowUpdaters,
                    title = option.pack.name,
                    description = option.pack.description,
                    example = option.pack.inputMethod?.example?.text,
                    state = { optionState(option) },
                    tags = { tags },
                    hint = { null },
                    details = packsOf(listOf(option)),
                    onToggle = { togglePack(option); syncSelectionUi() },
                ))
            }

            val extrasRows = ArrayList<View>()
            if (setup.addOns.isNotEmpty()) {
                val descriptions = setup.addOns.mapNotNull { it.pack.description }.distinct()
                extrasRows += buildOptionRow(
                    context, palette, rowUpdaters,
                    title = getString(R.string.setup_more_words_title),
                    description = descriptions.singleOrNull() ?: getString(R.string.setup_more_words_desc),
                    example = null,
                    state = { moreWordsRowState(setup) },
                    tags = { moreWordsTags(setup) },
                    hint = {
                        if (setup.moreWordsState(selectedPackIds) == MoreWordsState.INACTIVE) {
                            getString(R.string.setup_more_words_inactive)
                        } else {
                            null
                        }
                    },
                    details = packsOf(setup.addOns),
                    onToggle = {
                        val code = setup.language.code
                        if (!moreWordsLanguages.add(code)) moreWordsLanguages.remove(code)
                        syncSelectionUi()
                    },
                )
            }
            for (option in setup.extras) {
                val title = if (option.role == PackRole.EMOJI_SEARCH) {
                    emojiSearchTitle(context, setup.language.englishName, option.pack.languages)
                } else {
                    option.pack.name
                }
                val tags = listOf(statusTag(option))
                extrasRows += buildOptionRow(
                    context, palette, rowUpdaters,
                    title = title,
                    description = option.pack.description,
                    example = null,
                    state = { optionState(option) },
                    tags = { tags },
                    hint = { null },
                    details = packsOf(listOf(option)),
                    onToggle = { togglePack(option); syncSelectionUi() },
                )
            }
            if (extrasRows.isNotEmpty()) {
                card.addView(createDivider(context, palette))
                card.addView(createSectionLabel(context, palette, getString(R.string.setup_extras)))
                extrasRows.forEachIndexed { index, row ->
                    if (index > 0) card.addView(createDivider(context, palette))
                    card.addView(row)
                }
            }
            content.addView(card)
        }
        syncSelectionUi()
    }

    /** How an option row looks: ticked, and whether it can be changed. */
    private data class RowState(val checked: Boolean, val enabled: Boolean)

    /** A small outlined label under an option: word suggestions, size or install state. */
    private data class OptionTag(val text: String, val strong: Boolean = false)

    private fun optionState(option: SetupOption): RowState =
        if (option.installed) RowState(checked = true, enabled = false)
        else RowState(checked = option.pack.id in selectedPackIds, enabled = true)

    /** Every pack [options] bring, for their technical details. */
    private fun packsOf(options: List<SetupOption>): List<RegistryPack> = options.flatMap { option ->
        catalog?.let { c -> runCatching { c.closure(option.pack.id) }.getOrNull() } ?: listOf(option.pack)
    }.distinctBy { it.id }

    private fun togglePack(option: SetupOption) {
        if (option.installed) return
        if (!selectedPackIds.add(option.pack.id)) selectedPackIds.remove(option.pack.id)
    }

    private fun statusTag(option: SetupOption): OptionTag = when (option.status) {
        PackInstallStatus.INSTALLED_CURRENT -> OptionTag(getString(R.string.onboarding_badge_installed))
        PackInstallStatus.UPDATE_AVAILABLE ->
            OptionTag(getString(R.string.setup_update, OnboardingState.formatSize(option.downloadBytes)))
        PackInstallStatus.REMOVED_BUNDLED -> OptionTag(getString(R.string.onboarding_status_restore))
        PackInstallStatus.NOT_INSTALLED -> OptionTag(OnboardingState.formatSize(option.downloadBytes))
    }

    private fun moreWordsRowState(setup: LanguageSetup): RowState = when (setup.moreWordsState(selectedPackIds)) {
        MoreWordsState.INSTALLED -> RowState(checked = true, enabled = false)
        MoreWordsState.INACTIVE, MoreWordsState.NONE -> RowState(checked = false, enabled = false)
        MoreWordsState.AVAILABLE -> RowState(checked = setup.language.code in moreWordsLanguages, enabled = true)
    }

    private fun moreWordsTags(setup: LanguageSetup): List<OptionTag> = when (setup.moreWordsState(selectedPackIds)) {
        MoreWordsState.INSTALLED -> listOf(OptionTag(getString(R.string.onboarding_badge_installed)))
        MoreWordsState.INACTIVE, MoreWordsState.NONE -> emptyList()
        MoreWordsState.AVAILABLE -> {
            // Only what the add-ons add on top of the ways to type already picked.
            val installedPacks = PackRepository.packs().associateBy { it.id }
            val without = setup.installIds(selectedPackIds, moreWords = false)
            val with = setup.installIds(selectedPackIds, moreWords = true)
            val extra = catalog?.let { c ->
                OnboardingState.downloadBytes(with, c, installedPacks) - OnboardingState.downloadBytes(without, c, installedPacks)
            } ?: 0L
            val ways = setup.moreWordsFor(selectedPackIds).size
            val size = OnboardingState.formatSize(extra)
            listOf(OptionTag(if (ways > 1) getString(R.string.setup_size_extra_ways, size, ways) else getString(R.string.setup_size_extra, size)))
        }
    }

    /**
     * One choice: checkbox, name, description, typing example and tags. [state], [tags] and
     * [hint] are read again on every selection change.
     */
    private fun buildOptionRow(
        context: android.content.Context,
        palette: SettingsPalette,
        rowUpdaters: MutableList<() -> Unit>,
        title: String,
        description: String?,
        example: String?,
        state: () -> RowState,
        tags: () -> List<OptionTag>,
        hint: () -> String?,
        details: List<RegistryPack>,
        onToggle: () -> Unit,
    ): LinearLayout {
        val checkboxHolder = FrameLayout(context)
        val titleView = TextView(context).apply {
            text = title
            setTextColor(palette.ink)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = SettingsTypography.medium(context)
        }
        val hintView = createRowText(context, palette, "", topMarginDp = 6)
        val tagsView = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = context.dp(8) }
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(titleView)
            if (!description.isNullOrBlank()) addView(createRowText(context, palette, description, topMarginDp = 3))
            if (!example.isNullOrBlank()) {
                addView(TextView(context).apply {
                    text = example
                    setTextColor(palette.ink)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = SettingsTypography.mono(context)
                    setPadding(context.dp(10), context.dp(5), context.dp(10), context.dp(5))
                    background = roundedDrawable(palette.surfaceSubtle, context.dpF(8f), palette.border, context.dp(1))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = context.dp(8) }
                })
            }
            addView(hintView)
            addView(tagsView)
            addView(createTechnicalDetails(context, palette) { details }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = context.dp(4) })
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            minimumHeight = context.dp(56)
            setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
            addView(checkboxHolder, LinearLayout.LayoutParams(context.dp(22), context.dp(22)).apply {
                marginEnd = context.dp(14)
                topMargin = context.dp(1)
            })
            addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        fun update() {
            val current = state()
            checkboxHolder.removeAllViews()
            checkboxHolder.addView(createCheckboxBadge(context, palette, current.checked))
            checkboxHolder.alpha = if (current.enabled) 1f else 0.45f
            titleView.alpha = if (current.enabled || current.checked) 1f else 0.55f
            row.background = if (current.enabled) rippleDrawable(palette.ripple) else null
            row.isClickable = current.enabled
            row.isFocusable = true
            val hintText = hint()
            hintView.text = hintText.orEmpty()
            hintView.visibility = if (hintText == null) View.GONE else View.VISIBLE
            tagsView.removeAllViews()
            tags().forEachIndexed { index, tag ->
                tagsView.addView(createTag(context, palette, tag), LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { if (index > 0) marginStart = context.dp(6) })
            }
            tagsView.visibility = if (tagsView.childCount == 0) View.GONE else View.VISIBLE
        }
        rowUpdaters += ::update

        row.actAsCheckable(
            "android.widget.CheckBox",
            { title },
            { state().checked },
            labelView = titleView,
            enabled = { state().enabled },
        )
        row.setOnClickListener {
            if (state().enabled) onToggle()
        }
        return row
    }

    private fun createTag(context: android.content.Context, palette: SettingsPalette, tag: OptionTag): TextView =
        TextView(context).apply {
            text = tag.text
            setTextColor(if (tag.strong) palette.ink else palette.inkMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = SettingsTypography.mono(context)
            setPadding(context.dp(8), context.dp(3), context.dp(8), context.dp(3))
            background = roundedDrawable(
                android.graphics.Color.TRANSPARENT,
                context.dpF(6f),
                if (tag.strong) palette.borderBadge else palette.border,
                context.dp(1),
            )
        }

    private fun createRowText(
        context: android.content.Context,
        palette: SettingsPalette,
        value: String,
        topMarginDp: Int,
    ): TextView = TextView(context).apply {
        text = value
        setTextColor(palette.inkMuted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        typeface = SettingsTypography.body(context)
        setLineSpacing(0f, 1.3f)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = context.dp(topMarginDp) }
    }

    private fun createDivider(context: android.content.Context, palette: SettingsPalette): View = View(context).apply {
        setBackgroundColor(palette.border)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1))
    }

    private fun createSectionLabel(context: android.content.Context, palette: SettingsPalette, label: String): TextView =
        TextView(context).apply {
            text = label.uppercase()
            setTextColor(palette.inkMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = SettingsTypography.mono(context)
            letterSpacing = 0.08f
            ViewCompat.setAccessibilityHeading(this, true)
            setPadding(context.dp(16), context.dp(14), context.dp(16), 0)
        }

    /** Pack IDs the Install button installs, from the ways to type, extras and add-on switches. */
    private fun installIds(): Set<String> =
        OnboardingState.installSelection(languageSetups, selectedPackIds, moreWordsLanguages)

    /** "Hindi: 2 ways to type, emoji search" for each language with something picked. */
    private fun selectionSummary(): String {
        val ids = installIds()
        return languageSetups.map { it.summary(ids, it.language.code in moreWordsLanguages) }
            .filterNot { it.isEmpty }
            .joinToString("; ") { summary ->
                val parts = buildList {
                    if (summary.waysToType > 0) {
                        add(fragment.resources.getQuantityString(R.plurals.setup_summary_ways, summary.waysToType, summary.waysToType))
                    }
                    if (summary.moreWords) add(getString(R.string.setup_summary_more_words))
                    if (summary.emojiSearch) add(getString(R.string.setup_summary_emoji))
                    addAll(summary.otherExtras)
                }
                getString(R.string.setup_summary_language, summary.language.englishName, parts.joinToString(", "))
            }
    }

    private fun renderStep2Footer() {
        val context = context ?: return
        val footer = footerBar ?: return
        val palette = SettingsPalette.of(context)
        footer.removeAllViews()
        if (catalogLoading || catalogError != null) return

        val installedPacks = PackRepository.packs().associateBy { it.id }
        val installedModels = RegistryInstaller.installedModels(context)
        val ids = installIds()
        val planResult = runCatching {
            OnboardingState.resolveInstallPlan(
                selectedPackIds = ids,
                catalog = catalog,
                installedPacks = installedPacks,
                installedModels = installedModels,
            )
        }
        // Nothing left to choose: every option is installed, or no language can be typed yet.
        val nothingToChoose = languageSetups.all { setup ->
            setup.options.all { it.installed } &&
                setup.moreWordsState(selectedPackIds) != MoreWordsState.AVAILABLE
        }

        footer.addView(createDivider(context, palette))
        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(14))
        }

        val plan = planResult.getOrNull()
        val planError = planResult.exceptionOrNull()
        val summaryText = when {
            planError != null -> planError.message ?: getString(R.string.onboarding_err_group_too_large)
            plan == null || !plan.hasWork -> getString(
                if (nothingToChoose) R.string.setup_summary_all_set else R.string.onboarding_summary_none,
            )
            plan.totalDownloadBytes == 0L -> selectionSummary()
            else -> getString(
                R.string.setup_summary_with_size,
                selectionSummary(),
                OnboardingState.formatSize(plan.totalDownloadBytes),
            )
        }

        inner.addView(TextView(context).apply {
            text = summaryText
            setTextColor(palette.inkMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = SettingsTypography.mono(context)
            setLineSpacing(0f, 1.25f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = context.dp(10) }
        })

        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        buttons.addView(
            createSecondaryButton(context, palette, getString(R.string.onboarding_back)) { leaveStep2() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = context.dp(10)
            },
        )

        val hasWork = plan != null && plan.hasWork
        val picked = OnboardingState.pickedCount(languageSetups, selectedPackIds, moreWordsLanguages)
        val primaryLabel = when {
            nothingToChoose && !hasWork -> getString(R.string.onboarding_done)
            plan != null && plan.totalDownloadBytes > 0L -> getString(
                R.string.setup_install_count_size,
                picked,
                OnboardingState.formatSize(plan.totalDownloadBytes),
            )
            hasWork -> getString(R.string.setup_install_count, picked)
            else -> getString(R.string.setup_install)
        }
        val enabled = planError == null && (hasWork || nothingToChoose)
        val primaryBtn = createPrimaryButton(context, palette, primaryLabel) {
            if (!enabled || plan == null) return@createPrimaryButton
            if (!plan.hasWork) completeOnboarding(summaryToast = null) else startInstall(plan)
        }.apply {
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.45f
        }
        buttons.addView(primaryBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        inner.addView(buttons)
        footer.addView(inner)
    }

    // ============================================================================================
    // Step 3: Installing & Finish
    // ============================================================================================

    private fun startInstall(initialPlan: OnboardingInstallPlan) {
        cancelActiveWork()
        step = Step.INSTALLING
        installInProgress = true
        installError = null
        installIndeterminate = true
        installProgressPercent = 0
        installStatusText = getString(R.string.onboarding_progress_verifying)
        renderStep3()

        val appCtx = requireContext().applicationContext
        val sharedPrefs = prefs
        val transport = RegistryInstaller.createClient {
            sharedPrefs.getBoolean(RegistryInstaller.PREF_CONSENT, false)
        }
        activeClient = transport

        activeJob = lifecycleScope.launch {
            try {
                val installedCount = withContext(Dispatchers.IO) {
                    RegistryInstaller.installPlan(
                        appContext = appCtx,
                        prefs = sharedPrefs,
                        client = transport,
                        plan = initialPlan,
                        progress = object : RegistryInstaller.Progress {
                            override fun restoring(name: String) =
                                updateInstallProgress(getString(R.string.onboarding_progress_restoring, name), null)

                            override fun downloading(number: Int, total: Int, pack: RegistryPack, percent: Int) =
                                updateInstallProgress(
                                    getString(R.string.onboarding_progress_downloading, number, total, pack.name, percent),
                                    (((number - 1) * 100) + percent) / total.coerceAtLeast(1),
                                )

                            override fun verifying() =
                                updateInstallProgress(getString(R.string.onboarding_progress_verifying), null)
                        },
                        checkActive = { ensureActive() },
                    )
                }

                ensureActive()
                installInProgress = false
                activeClient = null
                activeJob = null
                if (isAdded) {
                    val toast = fragment.resources.getQuantityString(
                        R.plurals.onboarding_toast_installed,
                        installedCount,
                        installedCount,
                    )
                    completeOnboarding(summaryToast = toast)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                installInProgress = false
                installError = e.message?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.onboarding_install_error_title)
                activeClient = null
                activeJob = null
                if (isAdded) renderStep3()
            } finally {
                if (activeClient === transport) {
                    activeClient = null
                    activeJob = null
                }
            }
        }
    }

    private fun updateInstallProgress(message: String, overallPercent: Int?) {
        activity?.runOnUiThread {
            if (!isAdded || step != Step.INSTALLING) return@runOnUiThread
            installStatusText = message
            installIndeterminate = overallPercent == null
            if (overallPercent != null) installProgressPercent = overallPercent.coerceIn(0, 100)
            installStatusView?.text = message
            installProgressBar?.let { bar ->
                bar.isIndeterminate = installIndeterminate
                if (!installIndeterminate) bar.progress = installProgressPercent
            }
        }
    }

    private fun renderStep3() {
        val context = context ?: return
        val content = scrollContent ?: return
        val footer = footerBar ?: return
        val palette = SettingsPalette.of(context)

        content.removeAllViews()
        footer.removeAllViews()
        languageListContainer = null
        imeStatusContainer = null

        content.addView(createStepHeader(
            badge = getString(R.string.onboarding_step_3_badge),
            title = getString(R.string.onboarding_step3_title),
            subtitle = getString(R.string.onboarding_step3_subtitle),
            showBack = false,
        ))

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(20), context.dp(24), context.dp(20), context.dp(20))
            background = roundedDrawable(palette.surface, context.dpF(16f), palette.border, context.dp(1))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(context.dp(16), context.dp(24), context.dp(16), 0) }
        }

        if (installError != null) {
            installStatusView = null
            installProgressBar = null
            card.addView(TextView(context).apply {
                text = getString(R.string.onboarding_install_error_title)
                setTextColor(palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = SettingsTypography.bold(context)
            })
            card.addView(TextView(context).apply {
                text = installError
                setTextColor(palette.inkMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = SettingsTypography.body(context)
                setLineSpacing(0f, 1.35f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = context.dp(8) }
            })
            card.addView(
                createPrimaryButton(context, palette, getString(R.string.onboarding_retry)) {
                    val installedPacks = PackRepository.packs().associateBy { it.id }
                    val installedModels = RegistryInstaller.installedModels(context)
                    runCatching {
                        OnboardingState.resolveInstallPlan(installIds(), catalog, installedPacks, installedModels)
                    }.onSuccess { plan ->
                        if (plan.hasWork) startInstall(plan) else completeOnboarding(null)
                    }.onFailure { err ->
                        installError = err.message ?: getString(R.string.onboarding_err_group_too_large)
                        renderStep3()
                    }
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(18)
                },
            )
            card.addView(
                createSecondaryButton(context, palette, getString(R.string.onboarding_back_to_packs)) {
                    returnToStep2WithFreshInstalledState()
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(8)
                },
            )
            if (firstRun) card.addView(
                createSecondaryButton(context, palette, getString(R.string.onboarding_error_skip)) {
                    completeOnboarding(summaryToast = null)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(8)
                },
            )
        } else {
            val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                isIndeterminate = installIndeterminate
                progress = installProgressPercent
                progressTintList = ColorStateList.valueOf(palette.ink)
                indeterminateTintList = ColorStateList.valueOf(palette.ink)
                progressBackgroundTintList = ColorStateList.valueOf(palette.borderStrong)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    context.dp(8),
                )
            }
            val statusTv = TextView(context).apply {
                text = installStatusText
                setTextColor(palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = SettingsTypography.mono(context)
                setLineSpacing(0f, 1.3f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = context.dp(14) }
            }
            installProgressBar = bar
            installStatusView = statusTv
            card.addView(bar)
            card.addView(statusTv)
            card.addView(
                createSecondaryButton(context, palette, getString(R.string.onboarding_cancel)) {
                    cancelActiveWork()
                    installInProgress = false
                    returnToStep2WithFreshInstalledState()
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(20)
                },
            )
        }
        content.addView(card)
    }

    private fun returnToStep2WithFreshInstalledState() {
        val context = context ?: return
        val installedPacks = PackRepository.packs().associateBy { it.id }
        val installedModels = RegistryInstaller.installedModels(context)
        val current = catalog
        if (current != null) {
            languageSetups = OnboardingState.languageSetups(
                selectedLanguageCodes = selectedLanguages,
                catalog = current,
                installedPacks = installedPacks,
                installedModels = installedModels,
            )
            // Keep only selections that can still be installed
            val selectableIds = languageSetups.flatMap { it.options }.filterNot { it.installed }.map { it.pack.id }.toSet()
            selectedPackIds.retainAll(selectableIds)
        }
        installError = null
        step = Step.CHOOSE_PACKS
        renderStep2()
    }

    private fun completeOnboarding(summaryToast: String?) {
        cancelActiveWork()
        (activity as? SettingsActivity)?.finishOnboarding(summaryToast)
    }

    // ============================================================================================
    // Shared Monochrome UI Helpers
    // ============================================================================================

    private fun createStepHeader(
        badge: String,
        title: String,
        subtitle: String,
        showBack: Boolean,
        onBack: (() -> Unit)? = null,
    ): LinearLayout {
        val context = requireContext()
        val palette = SettingsPalette.of(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            if (showBack && onBack != null) {
                addView(FrameLayout(context).apply {
                    setPadding(context.dp(8), context.dp(8), context.dp(8), 0)
                    addView(ImageButton(context).apply {
                        setImageResource(R.drawable.ic_ui_back)
                        setColorFilter(palette.ink)
                        contentDescription = getString(R.string.onboarding_back)
                        background = rippleDrawable(palette.ripple, radiusPx = context.dpF(22f))
                        scaleType = android.widget.ImageView.ScaleType.CENTER
                        layoutParams = FrameLayout.LayoutParams(context.dp(44), context.dp(44))
                        setOnClickListener { onBack() }
                    })
                })
            }
            addView(TextView(context).apply {
                text = badge.uppercase()
                setTextColor(palette.inkMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = SettingsTypography.mono(context)
                letterSpacing = 0.08f
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    setMargins(context.dp(20), context.dp(if (showBack) 4 else 24), context.dp(20), 0)
                }
            })
            addView(TextView(context).apply {
                text = title
                setTextColor(palette.ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
                typeface = SettingsTypography.bold(context)
                letterSpacing = -0.02f
                setLineSpacing(0f, 1.12f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(context.dp(20), context.dp(6), context.dp(20), 0) }
            })
            addView(TextView(context).apply {
                text = subtitle
                setTextColor(palette.inkMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = SettingsTypography.body(context)
                setLineSpacing(0f, 1.35f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(context.dp(20), context.dp(8), context.dp(20), 0) }
            })
        }
    }

    private fun createMonoBadge(context: android.content.Context, palette: SettingsPalette, label: String): TextView =
        TextView(context).apply {
            text = label.uppercase()
            setTextColor(palette.inkMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = SettingsTypography.mono(context)
            letterSpacing = 0.05f
            setPadding(context.dp(8), context.dp(3), context.dp(8), context.dp(3))
            background = roundedDrawable(palette.surfaceSubtle, context.dpF(8f), palette.borderBadge, context.dp(1))
        }

    companion object {
        private const val STATE_STEP = "onboarding_step"
        private const val STATE_LANGUAGES = "onboarding_languages"
        private const val STATE_SEARCH = "onboarding_search"
        private const val STATE_PACKS = "onboarding_packs"
        private const val STATE_MORE_WORDS = "onboarding_more_words"
    }
}

package inc.`fun`.joyride.art

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.text.InputType
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDragHandleView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.loadingindicator.LoadingIndicator
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import inc.`fun`.joyride.R

internal enum class BadgeTone { NEUTRAL, POSITIVE, WARNING, DESTRUCTIVE }

internal data class ActionMenuItem(
    val title: String,
    val subtitle: String? = null,
    val iconRes: Int? = null,
    val badge: String? = null,
    val badgeTone: BadgeTone = BadgeTone.NEUTRAL,
    val destructive: Boolean = false,
    val showChevron: Boolean = true,
    val onClick: () -> Unit,
)

internal data class ActionMenuSection(
    val header: String? = null,
    val items: List<ActionMenuItem>,
)

internal data class ExpressiveChoice(
    val title: String,
    val subtitle: String? = null,
    val badge: String? = null,
)

// Refined light-black OLED Material 3 Expressive surface ladder.
internal const val m3Surface = 0xff111113.toInt()
internal const val m3Card = 0xff1b1b1f.toInt()
internal const val m3Elevated = 0xff25252b.toInt()
internal const val m3Highest = 0xff303038.toInt()
internal const val m3Divider = 0xff2c2c33.toInt()
internal const val m3Text = 0xffefeff4.toInt()
internal const val m3Muted = 0xffa4a4ae.toInt()
internal const val m3Blue = 0xff459dff.toInt()
internal const val m3BlueSoft = 0xff78b8ff.toInt()
internal const val m3BlueContainer = 0xff173152.toInt()
internal const val m3OnBlueContainer = 0xffd2e7ff.toInt()
internal const val m3OnPrimary = 0xff001a36.toInt()
internal const val m3Error = 0xffff7b80.toInt()
internal const val m3ErrorContainer = 0xff381c20.toInt()
internal const val m3Positive = 0xff7ae2b5.toInt()
internal const val m3PositiveContainer = 0xff143227.toInt()
internal const val m3Warning = 0xffffbe76.toInt()
internal const val m3WarningContainer = 0xff332517.toInt()
internal const val m3Outline = 0xff4a4a54.toInt()

private fun Context.selectableRipple(): Int {
    val value = TypedValue()
    theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
    return value.resourceId
}

internal fun expressiveTransition(container: ViewGroup) {
    if (!ValueAnimator.areAnimatorsEnabled()) return
    val transition = AutoTransition().apply {
        duration = 240L
        interpolator = OvershootInterpolator(0.7f)
    }
    TransitionManager.beginDelayedTransition(container, transition)
}

private fun View.attachSpringPress() {
    setOnTouchListener { v, event ->
        if (ValueAnimator.areAnimatorsEnabled()) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.975f).scaleY(0.975f)
                    .setDuration(90L).setInterpolator(DecelerateInterpolator()).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f)
                    .setDuration(220L).setInterpolator(OvershootInterpolator(1.6f)).start()
            }
        }
        false
    }
}

private fun animateEntrance(views: List<View>) {
    if (!ValueAnimator.areAnimatorsEnabled()) return
    val offset = views.firstOrNull()?.context?.dp(14)?.toFloat() ?: 24f
    views.forEachIndexed { idx, view ->
        view.alpha = 0f
        view.translationY = offset
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay((idx * 28L).coerceAtMost(140L))
            .setDuration(280L)
            .setInterpolator(DecelerateInterpolator(1.8f))
            .start()
    }
}

internal fun Context.materialCard(radiusDp: Int = 24): MaterialCardView = MaterialCardView(this).apply {
    radius = dp(radiusDp).toFloat()
    cardElevation = 0f
    strokeWidth = maxOf(1, dp(1))
    strokeColor = 0xff26262d.toInt()
    setCardBackgroundColor(m3Card)
    clipChildren = true
    clipToOutline = true
}

internal fun Context.materialDivider(insetDp: Int = 16): MaterialDivider = MaterialDivider(this).apply {
    dividerColor = m3Divider
    dividerThickness = maxOf(1, dp(1))
    dividerInsetStart = dp(insetDp)
    dividerInsetEnd = dp(insetDp)
}

internal fun Context.materialIconBadge(
    iconRes: Int,
    bgColor: Int = m3Elevated,
    tintColor: Int = m3BlueSoft,
    sizeDp: Int = 40,
): FrameLayout = FrameLayout(this).apply {
    background = GradientDrawable().apply {
        setColor(bgColor)
        cornerRadius = dp(14).toFloat()
    }
    val icon = ImageView(this@materialIconBadge).apply {
        setImageResource(iconRes)
        imageTintList = ColorStateList.valueOf(tintColor)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    addView(icon, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
    layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
}

internal fun Context.materialBadge(
    text: String,
    tone: BadgeTone = BadgeTone.NEUTRAL,
): TextView {
    val (bg, fg) = when (tone) {
        BadgeTone.POSITIVE -> m3PositiveContainer to m3Positive
        BadgeTone.WARNING -> m3WarningContainer to m3Warning
        BadgeTone.DESTRUCTIVE -> m3ErrorContainer to m3Error
        BadgeTone.NEUTRAL -> m3Elevated to m3OnBlueContainer
    }
    return TextView(this).apply {
        this.text = text
        textSize = 11f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        letterSpacing = 0.02f
        setTextColor(fg)
        includeFontPadding = false
        setPadding(dp(10), dp(5), dp(10), dp(5))
        background = GradientDrawable().apply {
            setColor(bg)
            cornerRadius = dp(100).toFloat()
        }
    }
}

internal fun Context.materialTrailingChevron(tint: Int = m3Muted): ImageView = ImageView(this).apply {
    setImageResource(R.drawable.ic_m3_chevron)
    imageTintList = ColorStateList.valueOf(tint)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

internal fun Context.materialSheetTitle(title: String, subtitle: String? = null): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(6), dp(2), dp(6), dp(10))
        addView(TextView(this@materialSheetTitle).apply {
            text = title
            textSize = 22f
            letterSpacing = -0.02f
            setTextColor(m3Text)
            typeface = Typeface.create(Typeface.SANS_SERIF, 700, false)
            isAccessibilityHeading = true
            includeFontPadding = false
        })
        if (!subtitle.isNullOrBlank()) {
            addView(TextView(this@materialSheetTitle).apply {
                text = subtitle
                textSize = 13f
                setTextColor(m3Muted)
                typeface = Typeface.create(Typeface.SANS_SERIF, 400, false)
                includeFontPadding = false
                setPadding(0, dp(4), 0, 0)
            })
        }
    }

internal fun Context.materialSectionHeader(text: CharSequence): TextView = TextView(this).apply {
    this.text = text.toString().uppercase()
    textSize = 11.5f
    letterSpacing = 0.07f
    setTextColor(m3BlueSoft)
    typeface = Typeface.create(Typeface.SANS_SERIF, 700, false)
    isAccessibilityHeading = true
    includeFontPadding = false
    setPadding(dp(8), dp(16), dp(8), dp(8))
}

internal fun Context.materialCardSection(
    header: CharSequence? = null,
    rows: List<View>,
    dividerInsetDp: Int = 16,
): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    if (header != null) addView(materialSectionHeader(header))
    val body = LinearLayout(this@materialCardSection).apply {
        orientation = LinearLayout.VERTICAL
        rows.forEachIndexed { index, row ->
            if (index > 0) addView(materialDivider(dividerInsetDp))
            addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }
    addView(materialCard().apply { addView(body, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) })
}

internal class MaterialOptionRow(
    context: Context,
    titleText: String,
    initialValue: String,
    iconRes: Int? = null,
    private val onTap: () -> Unit,
) : LinearLayout(context) {
    private val titleView = TextView(context).apply {
        text = titleText
        textSize = 12f
        letterSpacing = 0.01f
        setTextColor(m3Muted)
        typeface = Typeface.create(Typeface.SANS_SERIF, 500, false)
        includeFontPadding = false
    }
    private val valueView = TextView(context).apply {
        text = initialValue
        textSize = 15.5f
        setTextColor(m3Text)
        typeface = Typeface.create(Typeface.SANS_SERIF, 600, false)
        includeFontPadding = false
        setPadding(0, context.dp(3), 0, 0)
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(62)
        setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
        isClickable = true
        isFocusable = true
        setBackgroundResource(context.selectableRipple())
        attachSpringPress()
        if (iconRes != null) {
            addView(context.materialIconBadge(iconRes, sizeDp = 38), LayoutParams(context.dp(38), context.dp(38)).apply {
                marginEnd = context.dp(14)
            })
        }
        val textCol = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(titleView)
            addView(valueView)
        }
        addView(textCol, LayoutParams(0, WRAP_CONTENT, 1f))
        addView(context.materialTrailingChevron(), LayoutParams(context.dp(20), context.dp(20)).apply {
            marginStart = context.dp(8)
        })
        setOnClickListener { onTap() }
    }

    var value: String
        get() = valueView.text.toString()
        set(next) { valueView.text = next }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.45f
    }
}

internal fun Context.materialFilledButton(
    text: CharSequence,
    iconRes: Int? = null,
    tap: () -> Unit,
): MaterialButton = MaterialButton(this).apply {
    this.text = text
    isAllCaps = false
    textSize = 14.5f
    typeface = Typeface.create(Typeface.SANS_SERIF, 600, false)
    cornerRadius = dp(100)
    elevation = 0f
    stateListAnimator = null
    minimumHeight = dp(52)
    insetTop = 0
    insetBottom = 0
    setTextColor(m3OnPrimary)
    backgroundTintList = ColorStateList.valueOf(m3Blue)
    rippleColor = ColorStateList.valueOf(0x33ffffff)
    if (iconRes != null) {
        setIconResource(iconRes)
        iconTint = ColorStateList.valueOf(m3OnPrimary)
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        iconPadding = dp(8)
    }
    setOnClickListener { tap() }
}

internal fun Context.materialTonalButton(
    text: CharSequence,
    iconRes: Int? = null,
    tap: () -> Unit,
): MaterialButton = MaterialButton(
    this, null, com.google.android.material.R.attr.materialButtonTonalStyle
).apply {
    this.text = text
    isAllCaps = false
    textSize = 14f
    typeface = Typeface.create(Typeface.SANS_SERIF, 600, false)
    cornerRadius = dp(100)
    elevation = 0f
    stateListAnimator = null
    minimumHeight = dp(48)
    insetTop = 0
    insetBottom = 0
    setTextColor(m3OnBlueContainer)
    backgroundTintList = ColorStateList.valueOf(m3BlueContainer)
    rippleColor = ColorStateList.valueOf(0x3367b3ff)
    if (iconRes != null) {
        setIconResource(iconRes)
        iconTint = ColorStateList.valueOf(m3OnBlueContainer)
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        iconPadding = dp(8)
    }
    setOnClickListener { tap() }
}

internal fun Context.materialOutlinedButton(
    text: CharSequence,
    iconRes: Int? = null,
    destructive: Boolean = false,
    tap: () -> Unit,
): MaterialButton = MaterialButton(
    this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
).apply {
    this.text = text
    isAllCaps = false
    textSize = 14f
    typeface = Typeface.create(Typeface.SANS_SERIF, 600, false)
    cornerRadius = dp(100)
    minimumHeight = dp(48)
    insetTop = 0
    insetBottom = 0
    setTextColor(if (destructive) m3Error else m3Text)
    strokeColor = ColorStateList.valueOf(if (destructive) m3ErrorContainer else m3Outline)
    strokeWidth = maxOf(1, dp(1))
    backgroundTintList = ColorStateList.valueOf(if (destructive) m3ErrorContainer else m3Elevated)
    rippleColor = ColorStateList.valueOf(0x22ffffff)
    if (iconRes != null) {
        setIconResource(iconRes)
        iconTint = ColorStateList.valueOf(if (destructive) m3Error else m3Text)
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        iconPadding = dp(8)
    }
    setOnClickListener { tap() }
}

/** Expressive M3 shape-morphing loading indicator (Material 1.14.0). */
internal fun Context.materialExpressiveLoader(): LoadingIndicator = LoadingIndicator(this).apply {
    visibility = View.GONE
    setIndicatorColor(m3Blue, 0xff9b72cb.toInt(), m3BlueSoft)
    containerColor = m3Elevated
    indicatorSize = dp(32)
    containerWidth = dp(44)
    containerHeight = dp(44)
}

/** Connected Material 3 Expressive segmented button group for fast 1-tap selection. */
internal fun Context.materialSegmentedRow(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
): Pair<LinearLayout, MaterialButtonToggleGroup> {
    val group = MaterialButtonToggleGroup(this).apply {
        isSingleSelection = true
        isSelectionRequired = true
    }
    val ids = options.mapIndexed { idx, label ->
        val id = View.generateViewId()
        val btn = MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            this.id = id
            text = label
            isAllCaps = false
            textSize = 13f
            typeface = Typeface.create(Typeface.SANS_SERIF, 600, false)
            minHeight = dp(42)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(10), dp(6), dp(10), dp(6))
            backgroundTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(m3BlueContainer, m3Elevated),
            )
            setTextColor(ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(m3OnBlueContainer, m3Muted),
            ))
            strokeColor = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(m3Blue, m3Divider),
            )
            strokeWidth = maxOf(1, dp(1))
        }
        group.addView(btn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        id
    }
    if (selectedIndex in ids.indices) group.check(ids[selectedIndex])
    group.addOnButtonCheckedListener { _, checkedId, isChecked ->
        if (isChecked) {
            val idx = ids.indexOf(checkedId)
            if (idx >= 0) onSelected(idx)
        }
    }
    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(14))
        addView(TextView(this@materialSegmentedRow).apply {
            text = title
            textSize = 12f
            letterSpacing = 0.01f
            setTextColor(m3Muted)
            typeface = Typeface.create(Typeface.SANS_SERIF, 500, false)
            includeFontPadding = false
            setPadding(dp(2), 0, 0, dp(8))
        })
        addView(group, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    return container to group
}

internal fun Context.materialSwitchRow(
    title: CharSequence,
    subtitle: CharSequence? = null,
    iconRes: Int? = null,
    checked: Boolean,
    onChanged: ((Boolean) -> Unit)? = null,
): Pair<LinearLayout, MaterialSwitch> {
    val toggle = MaterialSwitch(this).apply {
        isChecked = checked
        isClickable = false
        isFocusable = false
    }
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(62)
        setPadding(dp(14), dp(12), dp(12), dp(12))
        isClickable = true
        isFocusable = true
        setBackgroundResource(selectableRipple())
        attachSpringPress()
        if (iconRes != null) {
            addView(materialIconBadge(iconRes, sizeDp = 38), LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                marginEnd = dp(14)
            })
        }
        val col = LinearLayout(this@materialSwitchRow).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@materialSwitchRow).apply {
                text = title
                textSize = 15.5f
                setTextColor(m3Text)
                typeface = Typeface.create(Typeface.SANS_SERIF, 600, false)
                includeFontPadding = false
            })
            if (!subtitle.isNullOrBlank()) {
                addView(TextView(this@materialSwitchRow).apply {
                    text = subtitle
                    textSize = 12.5f
                    setTextColor(m3Muted)
                    includeFontPadding = false
                    setPadding(0, dp(2), 0, 0)
                })
            }
        }
        addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(12) })
        addView(toggle)
        setOnClickListener {
            val next = !toggle.isChecked
            toggle.isChecked = next
            onChanged?.invoke(next)
        }
    }
    return row to toggle
}

internal fun Context.materialTextField(
    labelText: String,
    hintText: String,
    initialText: String = "",
    helper: String? = null,
    password: Boolean = false,
    maxLength: Int = 64,
): Pair<TextInputLayout, TextInputEditText> {
    val edit = TextInputEditText(this).apply {
        setText(initialText)
        setSingleLine(true)
        setTextColor(m3Text)
        setHintTextColor(m3Muted)
        textSize = 15f
        filters = arrayOf(InputFilter.LengthFilter(maxLength))
        if (password) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
    }
    val radius = dp(18).toFloat()
    val layout = TextInputLayout(this).apply {
        hint = labelText
        placeholderText = hintText
        helperText = helper
        setHelperTextColor(ColorStateList.valueOf(m3Muted))
        boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        boxBackgroundColor = m3Elevated
        setBoxCornerRadii(radius, radius, radius, radius)
        setBoxStrokeColorStateList(ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(m3Blue, m3Outline),
        ))
        defaultHintTextColor = ColorStateList.valueOf(m3Muted)
        hintTextColor = ColorStateList.valueOf(m3BlueSoft)
        setErrorTextColor(ColorStateList.valueOf(m3Error))
        setBoxStrokeErrorColor(ColorStateList.valueOf(m3Error))
        if (password) {
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            setEndIconTintList(ColorStateList.valueOf(m3Muted))
        }
        addView(edit, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    return layout to edit
}

internal fun Context.createExpressiveSheet(
    title: String,
    subtitle: String? = null,
    onDismiss: () -> Unit = {},
): Triple<BottomSheetDialog, LinearLayout, NestedScrollView> {
    val sheet = BottomSheetDialog(this, R.style.JoyrideBottomSheet)
    val baseBottomPad = dp(28)
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), 0, dp(16), baseBottomPad)
    }
    // NestedScrollView implements NestedScrollingChild so vertical drags scroll
    // content first and only hand off to BottomSheetBehavior drag-to-dismiss at the top.
    val scroll = NestedScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        isNestedScrollingEnabled = true
        isFillViewport = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    val shell = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        // Leave shell transparent so JoyrideBottomSheetModal's 32dp rounded surface renders as one sheet.
        addView(BottomSheetDragHandleView(this@createExpressiveSheet).apply {
            setPadding(0, dp(4), 0, dp(2))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(materialSheetTitle(title, subtitle).apply {
            setPadding(dp(22), dp(2), dp(22), dp(10))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    ViewCompat.setOnApplyWindowInsetsListener(shell) { _, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
        content.setPadding(dp(16), 0, dp(16), baseBottomPad + bars.bottom)
        insets
    }
    sheet.setContentView(shell)
    sheet.setOnShowListener { ViewCompat.requestApplyInsets(shell) }
    sheet.setOnDismissListener { onDismiss() }
    val maxSheetHeight = (resources.displayMetrics.heightPixels * 0.88f).toInt()
    sheet.behavior.maxHeight = maxSheetHeight
    sheet.behavior.isDraggable = true
    sheet.behavior.isHideable = true
    sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    sheet.behavior.skipCollapsed = true
    return Triple(sheet, content, scroll)
}

internal fun Context.showMaterialActionSheet(
    title: String,
    subtitle: String? = null,
    sections: List<ActionMenuSection>,
    onDismiss: () -> Unit = {},
): BottomSheetDialog {
    var pendingAction: (() -> Unit)? = null
    var actionPicked = false
    val (sheet, content, _) = createExpressiveSheet(title, subtitle) {
        onDismiss()
        val action = pendingAction
        pendingAction = null
        action?.invoke()
    }
    val animated = ArrayList<View>()
    sections.forEach { section ->
        if (section.items.isEmpty()) return@forEach
        val rows = section.items.map { item ->
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(60)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                isClickable = true
                isFocusable = true
                setBackgroundResource(selectableRipple())
                attachSpringPress()
                if (item.iconRes != null) {
                    val iconBg = if (item.destructive) m3ErrorContainer else m3Elevated
                    val iconTint = if (item.destructive) m3Error else m3BlueSoft
                    addView(materialIconBadge(item.iconRes, iconBg, iconTint, sizeDp = 40),
                        LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(14) })
                }
                val textCol = LinearLayout(this@showMaterialActionSheet).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@showMaterialActionSheet).apply {
                        text = item.title
                        textSize = 15.5f
                        setTextColor(if (item.destructive) m3Error else m3Text)
                        typeface = Typeface.create(Typeface.SANS_SERIF, 600, false)
                        includeFontPadding = false
                    })
                    if (!item.subtitle.isNullOrBlank()) {
                        addView(TextView(this@showMaterialActionSheet).apply {
                            text = item.subtitle
                            textSize = 12.5f
                            setTextColor(m3Muted)
                            includeFontPadding = false
                            setPadding(0, dp(2), 0, 0)
                        })
                    }
                }
                addView(textCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                if (!item.badge.isNullOrBlank()) {
                    addView(materialBadge(item.badge, item.badgeTone),
                        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) })
                }
                if (item.showChevron) {
                    addView(materialTrailingChevron(if (item.destructive) m3Error else m3Muted),
                        LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(6) })
                }
                setOnClickListener {
                    if (actionPicked) return@setOnClickListener
                    actionPicked = true
                    pendingAction = item.onClick
                    sheet.dismiss()
                }
            }
        }
        val card = materialCardSection(section.header, rows, dividerInsetDp = if (section.items.any { it.iconRes != null }) 68 else 16)
        animated.add(card)
        content.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    sheet.show()
    animateEntrance(animated)
    return sheet
}

internal fun Context.showExpressiveChoiceSheet(
    title: String,
    subtitle: String? = null,
    choices: List<ExpressiveChoice>,
    selectedIndex: Int,
    onDismiss: () -> Unit = {},
    onSelected: (Int) -> Unit,
): BottomSheetDialog {
    var pendingIndex: Int? = null
    var picked = false
    val (sheet, content, _) = createExpressiveSheet(title, subtitle) {
        onDismiss()
        val idx = pendingIndex
        pendingIndex = null
        if (idx != null) onSelected(idx)
    }
    val rows = choices.mapIndexed { idx, choice ->
        val selected = idx == selectedIndex
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(58)
            setPadding(dp(16), dp(12), dp(14), dp(12))
            isClickable = true
            isFocusable = true
            if (selected) setBackgroundColor(0x1f459dff)
            else setBackgroundResource(selectableRipple())
            attachSpringPress()
            val col = LinearLayout(this@showExpressiveChoiceSheet).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@showExpressiveChoiceSheet).apply {
                    text = choice.title
                    textSize = 15.5f
                    setTextColor(if (selected) m3OnBlueContainer else m3Text)
                    typeface = Typeface.create(Typeface.SANS_SERIF, if (selected) 700 else 500, false)
                    includeFontPadding = false
                })
                if (!choice.subtitle.isNullOrBlank()) {
                    addView(TextView(this@showExpressiveChoiceSheet).apply {
                        text = choice.subtitle
                        textSize = 12.5f
                        setTextColor(if (selected) m3BlueSoft else m3Muted)
                        includeFontPadding = false
                        setPadding(0, dp(2), 0, 0)
                    })
                }
            }
            addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (!choice.badge.isNullOrBlank()) {
                addView(materialBadge(choice.badge, if (selected) BadgeTone.POSITIVE else BadgeTone.NEUTRAL),
                    LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) })
            }
            if (selected) {
                val check = FrameLayout(this@showExpressiveChoiceSheet).apply {
                    background = GradientDrawable().apply {
                        setColor(m3BlueContainer)
                        cornerRadius = dp(100).toFloat()
                    }
                    addView(ImageView(this@showExpressiveChoiceSheet).apply {
                        setImageResource(R.drawable.ic_m3_check)
                        imageTintList = ColorStateList.valueOf(m3OnBlueContainer)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER))
                }
                addView(check, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginStart = dp(10) })
            }
            setOnClickListener {
                if (picked) return@setOnClickListener
                picked = true
                pendingIndex = idx
                sheet.dismiss()
            }
        }
    }
    val card = materialCardSection(rows = rows)
    content.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    sheet.show()
    animateEntrance(listOf(card))
    return sheet
}

internal fun Context.showExpressiveInfoSheet(
    title: String,
    subtitle: String? = null,
    sections: List<Pair<String, String>>,
    primaryLabel: String? = null,
    onPrimary: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    onDismiss: () -> Unit = {},
): BottomSheetDialog {
    var pendingAction: (() -> Unit)? = null
    var picked = false
    val (sheet, content, _) = createExpressiveSheet(title, subtitle) {
        onDismiss()
        val action = pendingAction
        pendingAction = null
        action?.invoke()
    }
    val animated = ArrayList<View>()
    sections.forEach { (heading, body) ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            addView(TextView(this@showExpressiveInfoSheet).apply {
                text = body
                textSize = 14f
                setLineSpacing(dp(3).toFloat(), 1f)
                setTextColor(m3Text)
                includeFontPadding = false
            })
        }
        val card = materialCardSection(heading, listOf(row))
        animated.add(card)
        content.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    if (primaryLabel != null && onPrimary != null) {
        val btn = materialFilledButton(primaryLabel) {
            if (picked) return@materialFilledButton
            picked = true
            pendingAction = onPrimary
            sheet.dismiss()
        }
        animated.add(btn)
        content.addView(btn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16) })
    }
    if (secondaryLabel != null && onSecondary != null) {
        val btn = materialOutlinedButton(secondaryLabel) {
            if (picked) return@materialOutlinedButton
            picked = true
            pendingAction = onSecondary
            sheet.dismiss()
        }
        animated.add(btn)
        content.addView(btn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
    }
    sheet.show()
    animateEntrance(animated)
    return sheet
}

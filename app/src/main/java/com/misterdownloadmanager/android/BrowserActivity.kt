package com.misterdownloadmanager.android

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.text.format.DateUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

class BrowserActivity : AppCompatActivity(), TabScreen {
    private lateinit var k: Tokens
    private val onChange: () -> Unit = { refresh() }
    private lateinit var root: FrameLayout
    private lateinit var column: LinearLayout
    private lateinit var address: EditText
    private lateinit var security: ImageButton
    private lateinit var shield: TextView
    private lateinit var progress: ProgressBar
    private lateinit var progressGate: LoaderGate
    private lateinit var pageHolder: FrameLayout
    private lateinit var errorView: LinearLayout
    private lateinit var errorText: TextView
    private lateinit var chip: TextView
    private lateinit var snack: LinearLayout
    private lateinit var findBar: LinearLayout
    private lateinit var findField: EditText
    private lateinit var findCount: TextView
    private lateinit var backButton: ImageButton
    private lateinit var forwardButton: ImageButton
    private lateinit var reloadButton: ImageButton
    private lateinit var tabsButton: TextView
    private lateinit var privateBadge: View
    private lateinit var bars: LinearLayout
    private lateinit var nav: LinearLayout
    private var barsHidden = false
    private lateinit var privateBar: LinearLayout
    private lateinit var pull: FrameLayout
    private var pullFrom = -1f
    private var pullArmed = false
    private val overlays = ArrayList<View>()
    private var fullView: View? = null
    private var fullDone: WebChromeClient.CustomViewCallback? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    private val files = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
        fileCallback = null
    }

    private fun tr(s: String) = Browser.tr(s)
    private fun tr(s: String, vararg a: Pair<String, Any>) = Browser.tr(s, *a)

    override fun onCreate(savedInstanceState: Bundle?) {
        Platform.init(this)
        Browser.init(this)
        Browser.loadTexts()
        delegate.localNightMode = Browser.nightMode
        super.onCreate(savedInstanceState)
        Browser.Lists.start()
        k = Tokens(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !k.dark
            isAppearanceLightNavigationBars = !k.dark
        }
        build()
        Browser.onChange = onChange
        if (BrowserTabs.all().isEmpty()) restoreTabs()
        val asked = intent.getStringExtra(Browser.EXTRA_URL)
        when {
            asked != null -> openTab(asked, false, null).also { show(it) }
            BrowserTabs.current != null -> show(BrowserTabs.current!!)
            else -> show(openTab(Browser.home, false, null))
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = back()
        })
        showAsked(intent)
    }

    private fun showAsked(intent: Intent?) {
        val what = intent?.getStringExtra(Browser.EXTRA_SHOW) ?: return
        intent.removeExtra(Browser.EXTRA_SHOW)
        if (what == "icons" && BuildConfig.DEBUG) {
            iconsPage()
            return
        }
        if (overlays.none { it.tag == "settings" }) settingsPage()
        if (what == "clear") confirmClear()
    }

    private fun iconsPage() {
        val grid = GridLayout(this).apply { columnCount = 4; setPadding(k.dp(8), k.dp(8), k.dp(8), k.dp(8)) }
        for (kind in Glyph.Kind.entries) {
            grid.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, k.dp(8), 0, k.dp(8))
                addView(ImageView(context).apply { setImageDrawable(Glyph(kind, k.text, k.dp(48))) })
                addView(ImageView(context).apply { setImageDrawable(Glyph(kind, k.muted, k.dp(24))) }, LinearLayout.LayoutParams(k.dp(24), k.dp(24)).apply { topMargin = k.dp(4) })
                addView(k.label(kind.name.lowercase(), 11f, k.muted).apply { gravity = Gravity.CENTER })
            }, GridLayout.LayoutParams().apply { width = 0; columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f) })
        }
        overlay(page("Icons", emptyList(), grid), "icons")
    }

    private fun confirmClear() {
        sheet { s ->
            s.addView(k.label(tr("Clear cookies and site data"), 22f).apply { setPaddingRelative(k.dp(24), 0, k.dp(24), k.dp(8)) })
            s.addView(k.label(tr("Signs you out of sites, and forgets the history and the open tabs' pages."), 14f, k.muted).apply { setPaddingRelative(k.dp(24), 0, k.dp(24), k.dp(16)) })
            val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; setPaddingRelative(k.dp(24), 0, k.dp(24), 0) }
            buttons.addView(pillButton(tr("Cancel"), k.grid, k.text) { (s.tag as? Dialog)?.dismiss() })
            buttons.addView(pillButton(tr("OK"), k.accent, k.onAccent) {
                (s.tag as? Dialog)?.dismiss()
                Browser.clearData()
                snackbar(tr("Cleared"), null, null)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = k.dp(8) })
            s.addView(buttons, k.matchWrap())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(Browser.EXTRA_URL)?.let { show(openTab(it, false, null)) }
        showAsked(intent)
    }

    override fun onResume() {
        super.onResume()
        Browser.loadTexts()
        if (delegate.localNightMode != Browser.nightMode) delegate.localNightMode = Browser.nightMode
        BrowserTabs.current?.web?.let {
            it.resumeTimers()
            it.onResume()
        }
        if (::snack.isInitialized) {
            BrowserNative.nativeNotice()?.let { snackbar(it, tr("View")) { toApp("downloads") } }
        }
    }

    override fun onPause() {
        BrowserTabs.all().forEach { it.web?.onPause() }
        BrowserTabs.current?.web?.pauseTimers()
        if (BrowserTabs.webViewInitialized) {
            Thread({
                runCatching { android.webkit.CookieManager.getInstance().flush() }
            }, "vdm-cookie-flush").apply { isDaemon = true }.start()
        }
        saveTabs()
        super.onPause()
    }

    override fun onDestroy() {
        if (::root.isInitialized) {
            if (Browser.onChange === onChange) Browser.onChange = null
            for (t in BrowserTabs.all()) {
                if (t.screen === this) t.screen = null
                t.detach(this, applicationContext)
            }
        }
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val current = BrowserTabs.current
        BrowserTabs.all().forEach { it.detach(applicationContext) }
        k = Tokens(this)
        overlays.clear()
        build()
        current?.let { show(it) }
    }

    private fun build() {
        barsHidden = false
        root = FrameLayout(this)
        root.layoutDirection = if (Browser.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        root.setBackgroundColor(k.window)
        column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, k.frameMatch())

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(k.surface)
            minimumHeight = k.dp(64)
            setPaddingRelative(k.dp(4), k.dp(8), k.dp(4), k.dp(8))
        }
        security = k.iconButton(Glyph.Kind.LOCK, tr("Connection is secure"), k.muted) { securityInfo() }
        top.addView(security)
        address = EditText(this).apply {
            hint = tr("Search or type an address")
            setSingleLine()
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(k.text)
            setHintTextColor(k.muted)
            background = k.round(k.field, 24f)
            setPaddingRelative(k.dp(16), k.dp(10), k.dp(16), k.dp(10))
            minHeight = k.dp(48)
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_CLASS_TEXT
            textDirection = View.TEXT_DIRECTION_LTR
            setSelectAllOnFocus(true)
            setOnEditorActionListener { _, action, event ->
                if (action == EditorInfo.IME_ACTION_GO || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                    go(text.toString())
                    true
                } else false
            }
            setOnFocusChangeListener { _, has ->
                val t = BrowserTabs.current
                if (has) setText(if (t?.url == Browser.START_PAGE_URL) "" else t?.url.orEmpty()) else showAddress(t)
                if (has) selectAll()
            }
        }
        top.addView(address, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        shield = TextView(this).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, Glyph(Glyph.Kind.SHIELD, k.accent, k.dp(24)), null, null)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f)
            setTextColor(k.accentText)
            gravity = Gravity.CENTER
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.END
            minWidth = k.dp(48)
            maxWidth = k.dp(88)
            minHeight = k.dp(48)
            background = k.ripple(null, GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(-1) })
            setOnClickListener { shieldSheet() }
        }
        top.addView(shield, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = k.dp(4)
        })
        column.addView(top, k.matchWrap())

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(k.accent)
            progressBackgroundTintList = ColorStateList.valueOf(k.grid)
            visibility = View.GONE
        }
        progressGate = LoaderGate(progress)
        column.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, k.dp(4)))

        privateBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(k.secondary)
            setPaddingRelative(k.dp(16), k.dp(4), k.dp(8), k.dp(4))
            visibility = View.GONE
            addView(ImageView(context).apply { setImageDrawable(Glyph(Glyph.Kind.PRIVATE, k.text, k.dp(20))) })
            addView(k.label(tr("Private"), 14f, k.text, bold = true).apply { setPaddingRelative(k.dp(8), 0, 0, 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(pillButton(tr("Close private tabs"), k.surface, k.text) { closePrivate() }.apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(Glyph(Glyph.Kind.CLOSE, k.text, k.dp(18)), null, null, null)
                compoundDrawablePadding = k.dp(6)
                setPaddingRelative(k.dp(12), k.dp(8), k.dp(16), k.dp(8))
            })
        }
        column.addView(privateBar, k.matchWrap())

        findBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(k.surface)
            setPaddingRelative(k.dp(12), 0, k.dp(4), 0)
            visibility = View.GONE
        }
        findField = EditText(this).apply {
            hint = tr("Find in page")
            setSingleLine()
            setTextColor(k.text)
            setHintTextColor(k.muted)
            background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    BrowserTabs.current?.web?.findAllAsync(s?.toString().orEmpty())
                }
            })
        }
        findCount = k.label("", 14f, k.muted)
        findBar.addView(findField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        findBar.addView(findCount)
        findBar.addView(k.iconButton(Glyph.Kind.UP, tr("Previous")) { BrowserTabs.current?.web?.findNext(false) })
        findBar.addView(k.iconButton(Glyph.Kind.DOWN, tr("Next")) { BrowserTabs.current?.web?.findNext(true) })
        findBar.addView(k.iconButton(Glyph.Kind.CLOSE, tr("Close")) { closeFind() })
        column.addView(findBar, k.matchWrap())

        pageHolder = FrameLayout(this)
        val content = FrameLayout(this)
        content.addView(pageHolder, k.frameMatch())
        errorView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(k.window)
            setPadding(k.dp(32), k.dp(32), k.dp(32), k.dp(32))
            visibility = View.GONE
            addView(ImageView(context).apply { setImageDrawable(Glyph(Glyph.Kind.WARN, k.muted, k.dp(72))) })
            errorText = k.label("", 16f).apply { gravity = Gravity.CENTER; setPadding(0, k.dp(16), 0, k.dp(16)) }
            addView(errorText)
            addView(pillButton(tr("Try again"), k.accent, k.onAccent) {
                val t = BrowserTabs.current ?: return@pillButton
                t.error = null
                t.web?.reload()
                tabChanged(t)
            })
        }
        content.addView(errorView, k.frameMatch())
        pull = FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(k.sheet) }
            elevation = k.dp(6).toFloat()
            visibility = View.GONE
            addView(ProgressBar(context).apply { indeterminateTintList = ColorStateList.valueOf(k.accent) },
                FrameLayout.LayoutParams(k.dp(28), k.dp(28), Gravity.CENTER))
        }
        content.addView(pull, FrameLayout.LayoutParams(k.dp(44), k.dp(44), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = k.dp(8) })
        chip = TextView(this).apply {
            text = tr("Video found")
            setTextColor(k.onGo)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setCompoundDrawablesRelativeWithIntrinsicBounds(Glyph(Glyph.Kind.VIDEO, k.onGo, k.dp(20)), null, null, null)
            compoundDrawablePadding = k.dp(8)
            background = k.ripple(k.round(k.go, 24f), k.round(-1, 24f))
            setPaddingRelative(k.dp(16), k.dp(12), k.dp(20), k.dp(12))
            minHeight = k.dp(48)
            elevation = k.dp(4).toFloat()
            visibility = View.GONE
            setOnClickListener { video() }
        }
        content.addView(chip, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            setMargins(k.dp(16), k.dp(16), k.dp(16), k.dp(16))
        })
        snack = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = k.round(if (k.dark) 0xFFE6E9F0.toInt() else 0xFF2B2B2B.toInt(), 8f)
            setPaddingRelative(k.dp(16), k.dp(6), k.dp(8), k.dp(6))
            minimumHeight = k.dp(48)
            elevation = k.dp(6).toFloat()
            visibility = View.GONE
        }
        content.addView(snack, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(k.dp(12), k.dp(12), k.dp(12), k.dp(12))
        })
        column.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(k.surface)
            minimumHeight = k.dp(56)
        }
        fun cell(v: View) = bottom.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        backButton = k.iconButton(Glyph.Kind.BACK, tr("Back")) { BrowserTabs.current?.web?.takeIf { it.canGoBack() }?.goBack() }
        forwardButton = k.iconButton(Glyph.Kind.FORWARD, tr("Forward")) { BrowserTabs.current?.web?.takeIf { it.canGoForward() }?.goForward() }
        reloadButton = k.iconButton(Glyph.Kind.RELOAD, tr("Reload")) {
            val t = BrowserTabs.current ?: return@iconButton
            if (t.loading) {
                t.web?.stopLoading()
            } else if (t.url == Browser.START_PAGE_URL) {
                t.loadStartPage(t.view(this), this)
            } else {
                t.error = null
                t.web?.reload() ?: show(t)
            }
        }
        val tabsCell = FrameLayout(this)
        tabsButton = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(k.text)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = k.ripple(Glyph(Glyph.Kind.TABS, k.text, k.dp(24)).let { g ->
                android.graphics.drawable.InsetDrawable(g, k.dp(12))
            }, GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(-1) })
            contentDescription = tr("Tabs")
            setOnClickListener { withPicture { tabSwitcher(BrowserTabs.current?.private ?: false, push = true) } }
        }
        tabsCell.addView(tabsButton, FrameLayout.LayoutParams(k.dp(48), k.dp(48), Gravity.CENTER))
        privateBadge = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(k.accent) }
            visibility = View.GONE
        }
        tabsCell.addView(privateBadge, FrameLayout.LayoutParams(k.dp(8), k.dp(8), Gravity.CENTER).apply {
            setMargins(k.dp(28), 0, 0, k.dp(28))
        })
        cell(backButton); cell(forwardButton); cell(reloadButton); cell(tabsCell)
        cell(k.iconButton(Glyph.Kind.MENU, tr("Menu")) { menuSheet() })
        bars = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(k.surface) }
        bars.addView(bottom, k.matchWrap())
        nav = navBar()
        bars.addView(nav, k.matchWrap())
        column.addView(bars, k.matchWrap())
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val barsInsets = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            if (fullView == null) {
                val typing = ime.bottom > barsInsets.bottom
                v.setPadding(barsInsets.left, barsInsets.top, barsInsets.right, if (typing) ime.bottom else 0)
                nav.visibility = if (typing) View.GONE else View.VISIBLE
                nav.setPadding(0, 0, 0, barsInsets.bottom)
                top.setBackgroundColor(k.surface)
            }
            WindowInsetsCompat.CONSUMED
        }
        root.setBackgroundColor(k.surface)
        setContentView(root)
    }

    private fun navBar(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setBackgroundColor(k.sheet)
        minimumHeight = k.dp(80)
        val dests = listOf(
            Triple(Glyph.Kind.DOWNLOAD, tr("Downloads"), "downloads"),
            Triple(Glyph.Kind.GLOBE, tr("Browser"), null),
            Triple(Glyph.Kind.QUEUES, tr("Queues"), "queues"),
            Triple(Glyph.Kind.SLIDERS, tr("Settings"), "settings"),
        )
        for ((glyph, label, tab) in dests) {
            val on = tab == null
            val ink = if (on) k.text else k.muted
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, k.dp(12), 0, k.dp(12))
                contentDescription = label
                isSelected = on
                if (!on) {
                    background = k.ripple(null)
                    setOnClickListener { toApp(tab!!) }
                }
            }
            cell.addView(ImageView(context).apply {
                setImageDrawable(Glyph(glyph, ink, k.dp(24)))
                scaleType = ImageView.ScaleType.CENTER
                if (on) background = k.round(k.secondary, 16f)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(k.dp(64), k.dp(32)))
            cell.addView(k.label(label, 12f, ink, bold = true).apply {
                gravity = Gravity.CENTER
                textAlignment = View.TEXT_ALIGNMENT_CENTER
                setSingleLine()
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(k.dp(2), k.dp(4), k.dp(2), 0)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, k.matchWrap())
            addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun toApp(tab: String) {
        BrowserNative.nativeShowTab(tab)
        toMdm(Motion.SECTION)
    }

    private fun closePrivate() {
        BrowserTabs.removeAll(true)
        val next = BrowserTabs.of(false).lastOrNull() ?: openTab(Browser.home, false, null)
        show(next)
        snackbar(tr("Private tabs closed"), null, null)
        refresh()
    }

    private fun pageScrolled(dy: Int, y: Int) {
        if (dy > k.dp(6) && !barsHidden && y > k.dp(64)) barsShown(false)
        else if ((dy < -k.dp(6) || y <= 0) && barsHidden) barsShown(true)
    }

    private fun barsShown(on: Boolean, animate: Boolean = true) {
        barsHidden = !on
        bars.animate().cancel()
        if (!animate) {
            bars.translationY = 0f
            bars.visibility = if (on) View.VISIBLE else View.GONE
            return
        }
        if (on) {
            bars.visibility = View.VISIBLE
            bars.translationY = bars.height.toFloat()
            bars.animate().translationY(0f).setDuration(180).start()
        } else {
            bars.animate().translationY(bars.height.toFloat()).setDuration(180)
                .withEndAction { if (barsHidden) bars.visibility = View.GONE }.start()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun pulled(w: WebView, e: android.view.MotionEvent) {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                pullFrom = if (!w.canScrollVertically(-1)) e.rawY else -1f
                pullArmed = false
            }
            android.view.MotionEvent.ACTION_MOVE -> if (pullFrom >= 0) {
                val d = e.rawY - pullFrom
                if (w.canScrollVertically(-1) || d < 0) {
                    pullFrom = -1f
                    pull.visibility = View.GONE
                } else if (d > k.dp(24)) {
                    pull.visibility = View.VISIBLE
                    pull.translationY = minOf(d / 2f, k.dp(96).toFloat())
                    pullArmed = d > k.dp(150)
                    pull.alpha = if (pullArmed) 1f else 0.5f
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                if (pullArmed && e.actionMasked == android.view.MotionEvent.ACTION_UP) {
                    BrowserTabs.current?.let { t -> t.error = null; t.web?.reload() }
                }
                pullFrom = -1f
                pullArmed = false
                pull.animate().alpha(0f).setDuration(150).withEndAction { pull.visibility = View.GONE; pull.alpha = 1f }.start()
            }
        }
    }

    private fun pillButton(label: String, fill: Int, ink: Int, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextColor(ink)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        gravity = Gravity.CENTER
        minHeight = k.dp(40)
        minWidth = k.dp(48)
        setPaddingRelative(k.dp(24), k.dp(10), k.dp(24), k.dp(10))
        background = k.ripple(k.round(fill, 20f), k.round(-1, 20f))
        setOnClickListener { onClick() }
    }

    private fun showAddress(t: BrowserTab?) {
        if (address.hasFocus()) return
        val u = t?.url.orEmpty()
        if (u == Browser.START_PAGE_URL) {
            address.setText("")
            return
        }
        address.setText(u.removePrefix("https://").removePrefix("http://").removeSuffix("/"))
    }

    private fun go(typed: String) {
        val text = typed.trim()
        if (text.isEmpty()) return
        val rawUrl = address(text) ?: Browser.engine.search.replace("{q}", URLEncoder.encode(text, "UTF-8"))
        val t = BrowserTabs.current ?: openTab(rawUrl, false, null)
        address.clearFocus()
        hideKeyboard()
        load(t, rawUrl)
    }

    private fun load(t: BrowserTab, url: String) {
        if (url == Browser.START_PAGE_URL) {
            t.error = null
            t.loadStartPage(t.view(this), this)
            if (t.web?.parent == null) show(t)
            return
        }
        if (AdultContentBlocker.isBlocked(url)) {
            t.error = null
            val w = t.view(this)
            w.loadDataWithBaseURL(
                "https://vdm-blocked.invalid/",
                AdultContentBlocker.buildBlockedHtmlPage(Browser.rtl),
                "text/html",
                "utf-8",
                null,
            )
            snackbar(tr("Website blocked by VDM protection"), null, null)
            tabChanged(t)
            return
        }
        val safeUrl = AdultContentBlocker.enforceSafeSearch(url)
        t.url = safeUrl
        t.error = null
        val w = t.web
        if (w == null) show(t) else w.loadUrl(safeUrl)
        tabChanged(t)
    }

    override fun isDarkTheme(): Boolean = k.dark

    override fun startPageSearch(tab: BrowserTab, query: String) {
        go(query)
    }

    override fun startPageAddShortcut() {
        showShortcutEditorDialog(null)
    }

    override fun startPageMenuShortcut(id: String) {
        val item = BrowserShortcuts.list(this).firstOrNull { it.id == id } ?: return
        sheet { s ->
            s.addView(
                k.label(item.name, 20f, bold = true).apply {
                    setPaddingRelative(k.dp(24), 0, k.dp(24), k.dp(2))
                },
            )
            s.addView(
                k.label(item.url, 13f, k.muted).apply {
                    setPaddingRelative(k.dp(24), 0, k.dp(24), k.dp(10))
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    textDirection = View.TEXT_DIRECTION_LTR
                },
            )
            sheetRow(s, Glyph.Kind.SETTINGS, getString(R.string.browser_edit_site)) {
                showShortcutEditorDialog(item)
            }
            sheetRow(s, Glyph.Kind.CLOSE, getString(R.string.browser_delete_site)) {
                BrowserShortcuts.delete(this, item.id)
                refreshOpenStartPages()
                snackbar(getString(R.string.browser_shortcut_deleted), null, null)
            }
        }
    }

    private fun refreshOpenStartPages() {
        for (tab in BrowserTabs.all()) {
            val w = tab.web ?: continue
            if (tab.url == Browser.START_PAGE_URL) {
                tab.loadStartPage(w, this)
            }
        }
    }

    private fun showShortcutEditorDialog(existing: BrowserShortcut?) {
        val titleText = getString(if (existing == null) R.string.browser_add_site else R.string.browser_edit_site)
        val nameField = EditText(this).apply {
            hint = getString(R.string.browser_site_name_label)
            setText(existing?.name.orEmpty())
            setSingleLine()
            setTextColor(k.text)
            setHintTextColor(k.muted)
            background = k.round(k.field, 14f)
            setPaddingRelative(k.dp(14), k.dp(12), k.dp(14), k.dp(12))
            minHeight = k.dp(48)
        }
        val urlField = EditText(this).apply {
            hint = "https://example.com"
            setText(existing?.url.orEmpty())
            setSingleLine()
            inputType = InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_CLASS_TEXT
            setTextColor(k.text)
            setHintTextColor(k.muted)
            background = k.round(k.field, 14f)
            setPaddingRelative(k.dp(14), k.dp(12), k.dp(14), k.dp(12))
            minHeight = k.dp(48)
            textDirection = View.TEXT_DIRECTION_LTR
        }
        val errorLabel = k.label("", 13f, k.warn).apply {
            visibility = View.GONE
            setPaddingRelative(k.dp(24), k.dp(4), k.dp(24), k.dp(4))
        }
        sheet { s ->
            s.addView(k.label(titleText, 22f, bold = true).apply { setPaddingRelative(k.dp(24), k.dp(4), k.dp(24), k.dp(14)) })
            s.addView(k.label(getString(R.string.browser_site_name_label), 13f, k.muted).apply { setPaddingRelative(k.dp(24), 0, k.dp(24), k.dp(4)) })
            s.addView(nameField, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(k.dp(24), 0, k.dp(24), k.dp(12)) })
            s.addView(k.label(getString(R.string.browser_site_url_label), 13f, k.muted).apply { setPaddingRelative(k.dp(24), 0, k.dp(24), k.dp(4)) })
            s.addView(urlField, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(k.dp(24), 0, k.dp(24), k.dp(8)) })
            s.addView(errorLabel, k.matchWrap())
            val buttons = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPaddingRelative(k.dp(24), k.dp(10), k.dp(24), k.dp(8))
            }
            buttons.addView(pillButton(tr("Cancel"), k.grid, k.text) { (s.tag as? Dialog)?.dismiss() })
            buttons.addView(
                pillButton(getString(R.string.btn_save), k.accent, k.onAccent) {
                    val cleanName = nameField.text.toString().trim()
                    if (cleanName.isEmpty()) {
                        errorLabel.text = getString(R.string.browser_err_name_required)
                        errorLabel.visibility = View.VISIBLE
                        return@pillButton
                    }
                    val normalizedUrl = BrowserShortcuts.normalizeAndValidateUrl(urlField.text.toString())
                    if (normalizedUrl == null || AdultContentBlocker.isBlocked(normalizedUrl)) {
                        errorLabel.text = getString(R.string.browser_err_url_invalid)
                        errorLabel.visibility = View.VISIBLE
                        return@pillButton
                    }
                    if (existing == null) {
                        BrowserShortcuts.add(this, cleanName, normalizedUrl)
                    } else {
                        BrowserShortcuts.update(this, existing.id, cleanName, normalizedUrl)
                    }
                    (s.tag as? Dialog)?.dismiss()
                    refreshOpenStartPages()
                    snackbar(getString(R.string.browser_shortcut_saved), null, null)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = k.dp(8) },
            )
            s.addView(buttons, k.matchWrap())
        }
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(address.windowToken, 0)
    }

    override fun openTab(url: String, private: Boolean, from: BrowserTab?): BrowserTab {
        val t = BrowserTab(private, url)
        BrowserTabs.add(t, from)
        if (from != null) show(t)
        return t
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show(t: BrowserTab) {
        BrowserTabs.current?.let { old ->
            if (old !== t) {
                if (old.thumb == null) old.thumb = snapshot(old)
                old.web?.onPause()
            }
        }
        BrowserTabs.select(t)
        t.screen = this
        pageHolder.removeAllViews()
        val w = t.view(this)
        (w.parent as? ViewGroup)?.removeView(w)
        pageHolder.addView(w, k.frameMatch())
        w.setOnScrollChangeListener { _, _, y, _, oldY -> pageScrolled(y - oldY, y) }
        w.setOnTouchListener { v, e -> pulled(v as WebView, e); false }
        if (barsHidden) barsShown(true, animate = false)
        w.onResume()
        if (t.url.isEmpty() && t.private) privateIntro()
        tabChanged(t)
    }

    private fun privateIntro() {
        snackbar(tr("Private tab: what you see here isn't kept in the history, and its cookies are forgotten when the last private tab closes."), null, null)
    }

    private fun withPicture(then: () -> Unit) {
        val t = BrowserTabs.current
        val w = t?.web
        if (t == null || w == null || w.width == 0 || w.height == 0 || android.os.Build.VERSION.SDK_INT < 26) {
            then()
            return
        }
        try {
            val at = IntArray(2)
            w.getLocationInWindow(at)
            val full = Bitmap.createBitmap(w.width, w.height, Bitmap.Config.ARGB_8888)
            android.view.PixelCopy.request(
                window,
                android.graphics.Rect(at[0], at[1], at[0] + w.width, at[1] + w.height),
                full,
                { result ->
                    if (result == android.view.PixelCopy.SUCCESS) {
                        t.thumb = Bitmap.createScaledBitmap(full, maxOf(1, (w.width * 0.35f).toInt()), maxOf(1, (w.height * 0.35f).toInt()), true)
                    }
                    full.recycle()
                    then()
                },
                android.os.Handler(mainLooper),
            )
        } catch (e: Exception) {
            then()
        }
    }

    private fun snapshot(t: BrowserTab): Bitmap? {
        val w = t.web ?: return t.thumb
        if (w.width == 0 || w.height == 0) return t.thumb
        return try {
            val scale = 0.35f
            val b = Bitmap.createBitmap((w.width * scale).toInt().coerceAtLeast(1), (w.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.RGB_565)
            val c = Canvas(b)
            c.scale(scale, scale)
            c.translate(-w.scrollX.toFloat(), -w.scrollY.toFloat())
            w.draw(c)
            b
        } catch (e: Throwable) {
            t.thumb
        }
    }

    override fun closeTab(tab: BrowserTab) {
        BrowserTabs.remove(tab)
        val next = BrowserTabs.current
        if (next != null) show(next) else if (overlays.isEmpty()) show(openTab(Browser.home, false, null))
        refresh()
    }

    override fun tabChanged(tab: BrowserTab) {
        if (tab !== BrowserTabs.current || !::root.isInitialized) return
        if (tab.web == null && tab.screen === this && pageHolder.childCount == 0) {
            show(tab)
            return
        }
        showAddress(tab)
        val https = tab.url.startsWith("https://")
        val plain = tab.url.startsWith("http://")
        security.setImageDrawable(
            Glyph(
                when {
                    tab.certError -> Glyph.Kind.WARN
                    https -> Glyph.Kind.LOCK
                    plain -> Glyph.Kind.UNLOCKED
                    else -> Glyph.Kind.SEARCH
                },
                if (tab.certError || plain) k.warn else k.muted,
                k.dp(24),
            ),
        )
        security.contentDescription = if (https && !tab.certError) tr("Connection is secure") else tr("Connection is not secure")
        progress.progress = tab.progress
        progressGate.set(tab.loading && tab.progress < 100)
        reloadButton.setImageDrawable(Glyph(if (tab.loading) Glyph.Kind.STOP else Glyph.Kind.RELOAD, k.text, k.dp(24)))
        reloadButton.contentDescription = if (tab.loading) tr("Stop") else tr("Reload")
        val w = tab.web
        backButton.isEnabled = w?.canGoBack() == true
        backButton.alpha = if (backButton.isEnabled) 1f else 0.38f
        forwardButton.isEnabled = w?.canGoForward() == true
        forwardButton.alpha = if (forwardButton.isEnabled) 1f else 0.38f
        val count = BrowserTabs.of(tab.private).size
        tabsButton.text = if (count > 99) "99+" else count.toString()
        privateBadge.visibility = if (tab.private) View.VISIBLE else View.GONE
        privateBar.visibility = if (tab.private) View.VISIBLE else View.GONE
        val host = Browser.host(tab.url)
        val on = Browser.adBlock && Browser.shieldUp(host)
        val up = on && Browser.Lists.ready
        shield.setCompoundDrawablesRelativeWithIntrinsicBounds(
            null, Glyph(if (on) Glyph.Kind.SHIELD else Glyph.Kind.SHIELD_OFF, if (up) k.accent else k.muted, k.dp(24)), null, null,
        )
        val n = tab.blocked.get()
        shield.text = if (up && n > 0) tr("{n} blocked", "n" to n) else ""
        shield.setPaddingRelative(k.dp(8), if (shield.text.isEmpty()) k.dp(12) else k.dp(3), k.dp(8), 0)
        shield.contentDescription = if (up) tr("Shield up: {n} blocked on this page", "n" to n) else if (on) tr("Ad blocking starts soon") else tr("Shield down for this site")
        errorView.visibility = if (tab.error != null) View.VISIBLE else View.GONE
        errorText.text = tab.error.orEmpty()
        val found = tab.player || tab.media.isNotEmpty()
        chip.visibility = if (found && offered(tab.url) && tab.media.all { offered(it) }) View.VISIBLE else View.GONE
    }

    private fun offered(url: String): Boolean = url.isEmpty() || BrowserNative.nativeRefused(url) == null

    private fun refresh() {
        BrowserTabs.current?.let { tabChanged(it) }
        overlays.lastOrNull()?.let { top ->
            when (top.tag) {
                "settings" -> { closeOverlay(); settingsPage() }
                "history" -> { closeOverlay(); historyPage() }
            }
        }
    }

    private fun back() {
        when {
            fullView != null -> fullScreen(null, null)
            overlays.isNotEmpty() -> closeOverlay(back = true)
            findBar.visibility == View.VISIBLE -> closeFind()
            address.hasFocus() -> { address.clearFocus(); hideKeyboard() }
            BrowserTabs.current?.web?.canGoBack() == true -> BrowserTabs.current?.web?.goBack()
            else -> Browser.entry.finish(this, Browser.rtl)
        }
    }

    private fun overlay(v: View, tag: String, push: Boolean = false) {
        v.tag = tag
        v.isClickable = true
        root.addView(v, k.frameMatch())
        overlays += v
        address.clearFocus()
        hideKeyboard()
        if (push) {
            v.alpha = 0f
            v.translationX = side() * 0.25f * root.width
            v.animate().alpha(1f).translationX(0f).setDuration(300)
                .setInterpolator(android.view.animation.AnimationUtils.loadInterpolator(this, android.R.interpolator.linear_out_slow_in))
                .start()
        }
    }

    private fun closeOverlay(back: Boolean = false) {
        val v = overlays.removeLastOrNull() ?: return
        if (back) {
            v.animate().cancel()
            v.animate().alpha(0f).translationX(side() * 0.25f * root.width).setDuration(200)
                .setInterpolator(android.view.animation.AnimationUtils.loadInterpolator(this, android.R.interpolator.fast_out_linear_in))
                .withEndAction { root.removeView(v) }
                .start()
        } else {
            root.removeView(v)
        }
        if (BrowserTabs.current == null) show(openTab(Browser.home, false, null))
    }

    private fun side(): Float = if (root.layoutDirection == View.LAYOUT_DIRECTION_RTL) -1f else 1f

    private fun page(title: String, actions: List<View>, body: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(k.window)
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(k.surface)
            minimumHeight = k.dp(64)
            setPaddingRelative(k.dp(4), 0, k.dp(4), 0)
        }
        bar.addView(k.iconButton(Glyph.Kind.BACK, tr("Back")) { closeOverlay(back = true) })
        bar.addView(k.label(title, 22f).apply { setSingleLine() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = k.dp(8) })
        actions.forEach { bar.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = k.dp(8) }) }
        addView(bar, k.matchWrap())
        addView(ScrollView(context).apply { isFillViewport = true; addView(body) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun tabSwitcher(private: Boolean, push: Boolean = false) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(k.dp(8), k.dp(8), k.dp(8), k.dp(88)) }
        val tabs = BrowserTabs.of(private)
        val grid = Browser.tabLayoutGrid
        if (tabs.isEmpty()) {
            body.addView(k.label(tr("No tabs"), 16f, k.muted).apply { gravity = Gravity.CENTER; setPadding(0, k.dp(64), 0, 0) }, k.matchWrap())
        } else if (grid) {
            val g = GridLayout(this).apply { columnCount = if (resources.configuration.screenWidthDp >= 600) 3 else 2 }
            tabs.forEach { t -> g.addView(tabCard(t), GridLayout.LayoutParams().apply {
                width = 0
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(k.dp(6), k.dp(6), k.dp(6), k.dp(6))
            }) }
            body.addView(g, k.matchWrap())
        } else {
            tabs.forEach { t -> body.addView(tabRow(t), k.matchWrap()) }
        }
        val segment = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun seg(label: String, on: Boolean, glyph: Glyph.Kind, open: Boolean) = TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(if (on) k.onAccent else k.text)
            setCompoundDrawablesRelativeWithIntrinsicBounds(Glyph(glyph, if (on) k.onAccent else k.text, k.dp(18)), null, null, null)
            compoundDrawablePadding = k.dp(6)
            gravity = Gravity.CENTER
            minHeight = k.dp(40)
            setPaddingRelative(k.dp(14), k.dp(8), k.dp(14), k.dp(8))
            background = k.ripple(k.round(if (on) k.accent else k.grid, 20f), k.round(-1, 20f))
            setOnClickListener { if (!on) { closeOverlay(); tabSwitcher(open) } }
        }
        segment.addView(seg(tr("Tabs"), !private, Glyph.Kind.TABS, false))
        segment.addView(seg(tr("Private"), private, Glyph.Kind.PRIVATE, true), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = k.dp(8) })
        val actions = listOf<View>(
            pillButton(if (grid) tr("List") else tr("Grid"), k.grid, k.text) {
                Browser.tabLayoutGrid = !grid
                closeOverlay(); tabSwitcher(private)
            },
            pillButton(if (private) tr("Close private tabs") else tr("Close all"), k.grid, k.text) {
                BrowserTabs.removeAll(private)
                closeOverlay(); tabSwitcher(private)
                refresh()
            },
        )
        val p = page(tr("Tabs"), actions, body)
        p.addView(HorizontalScrollView(this).apply {
            setBackgroundColor(k.surface)
            setPaddingRelative(k.dp(16), 0, k.dp(16), k.dp(8))
            addView(segment)
        }, 1, k.matchWrap())
        val frame = FrameLayout(this)
        frame.addView(p, k.frameMatch())
        frame.addView(pillButton(if (private) tr("New private tab") else tr("New tab"), k.go, k.onGo) {
            closeOverlay(back = true)
            val t = openTab(if (private) "" else Browser.home, private, null)
            show(t)
            if (private) { address.requestFocus(); getSystemService(InputMethodManager::class.java)?.showSoftInput(address, 0) }
        }.apply {
            minHeight = k.dp(56)
            setCompoundDrawablesRelativeWithIntrinsicBounds(Glyph(Glyph.Kind.ADD, k.onGo, k.dp(24)), null, null, null)
            compoundDrawablePadding = k.dp(8)
            elevation = k.dp(6).toFloat()
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            setMargins(k.dp(16), k.dp(16), k.dp(16), k.dp(16))
        })
        overlay(frame, "tabs", push)
    }

    private fun pickTab(t: BrowserTab) {
        closeOverlay(back = true)
        show(t)
    }

    private fun tabCard(t: BrowserTab): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val chosen = t === BrowserTabs.current
        background = k.ripple(k.round(k.surface, 16f, if (chosen) k.accent else k.line), k.round(-1, 16f))
        setPadding(k.dp(2), k.dp(2), k.dp(2), k.dp(2))
        clipToOutline = true
        setOnClickListener { pickTab(t) }
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPaddingRelative(k.dp(10), 0, 0, 0) }
        head.addView(k.label(t.title.ifBlank { Browser.host(t.url) ?: tr("New tab") }, 13f).apply { setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(k.iconButton(Glyph.Kind.CLOSE, tr("Close tab")) { closeTab(t); closeOverlay(); tabSwitcher(t.private) })
        addView(head, k.matchWrap())
        val b = t.thumb ?: if (t === BrowserTabs.current) snapshot(t) else null
        val host = Browser.host(t.url)
        if (b != null) {
            addView(ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(b)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, k.dp(140)))
        } else {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(k.grid)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                addView(ImageView(context).apply { setImageDrawable(Glyph(if (t.private) Glyph.Kind.PRIVATE else Glyph.Kind.GLOBE, k.muted, k.dp(40))) })
                addView(k.label(host ?: tr("New tab"), 13f, k.muted).apply { gravity = Gravity.CENTER; setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(k.dp(8), k.dp(8), k.dp(8), 0); textDirection = View.TEXT_DIRECTION_LTR })
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, k.dp(140)))
        }
        val displayUrl = if (t.url == Browser.START_PAGE_URL) getString(R.string.browser_start_title) else t.url.removePrefix("https://").removePrefix("http://").ifBlank { tr("New tab") }
        addView(k.label(displayUrl, 12f, k.muted).apply {
            setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END
            setPaddingRelative(k.dp(10), k.dp(6), k.dp(10), k.dp(8))
            textDirection = if (t.url == Browser.START_PAGE_URL) View.TEXT_DIRECTION_LOCALE else View.TEXT_DIRECTION_LTR
        }, k.matchWrap())
        contentDescription = t.title.ifBlank { host ?: "" }
    }

    private fun tabRow(t: BrowserTab): View = k.row(
        if (t.private) Glyph.Kind.PRIVATE else Glyph.Kind.TABS,
        t.title.ifBlank { if (t.url == Browser.START_PAGE_URL) getString(R.string.browser_start_title) else Browser.host(t.url) ?: tr("New tab") },
        if (t.url == Browser.START_PAGE_URL) getString(R.string.browser_start_title) else t.url.ifBlank { null },
        k.iconButton(Glyph.Kind.CLOSE, tr("Close tab")) { closeTab(t); closeOverlay(); tabSwitcher(t.private) },
    ) { pickTab(t) }.apply {
        if (t === BrowserTabs.current) background = k.ripple(k.round(k.grid, 12f))
    }

    private fun historyPage(push: Boolean = false) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val list = Browser.History.list()
        if (list.isEmpty()) {
            body.addView(k.label(tr("No pages yet"), 16f, k.muted).apply { gravity = Gravity.CENTER; setPadding(0, k.dp(64), 0, 0) }, k.matchWrap())
        }
        for (e in list.take(300)) {
            body.addView(k.row(Glyph.Kind.HISTORY, e.title.ifBlank { e.url }, DateUtils.getRelativeTimeSpanString(e.at).toString() + "  " + (Browser.host(e.url) ?: "")) {
                closeOverlay(back = true)
                val t = BrowserTabs.current
                if (t == null || t.private) show(openTab(e.url, false, null)) else load(t, e.url)
            }, k.matchWrap())
        }
        overlay(page(tr("History"), listOf(k.iconButton(Glyph.Kind.CLOSE, tr("Clear history")) { Browser.History.clear() }), body), "history", push)
    }

    @SuppressLint("UseSwitchCompatOrMaterialCode")
    private fun settingsPage(push: Boolean = false) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, k.dp(8), 0, k.dp(24)) }
        fun header(s: String) = body.addView(k.label(s, 14f, k.accentText, bold = true).apply { setPaddingRelative(k.dp(16), k.dp(24), k.dp(16), k.dp(8)) }, k.matchWrap())
        val sw = k.switchView(Browser.adBlock)
        body.addView(k.row(Glyph.Kind.SHIELD, tr("Block ads and trackers"), tr("With the EasyList and EasyPrivacy lists. Each site's shield turns it off for that site."), sw) {
            Browser.set("adblock", if (Browser.adBlock) "0" else "1")
        }, k.matchWrap())
        body.addView(
            k.row(
                Glyph.Kind.LOCK,
                tr("SafeSearch & adult protection"),
                tr("Always active across all sites and searches"),
                checkView(),
                null,
            ),
            k.matchWrap(),
        )
        val updated = Browser.get("listsUpdated")?.toLongOrNull()
        val rules = Browser.get("listRules")
        val listsLine = when {
            !Browser.Lists.ready -> tr("Ad blocking starts once its lists have downloaded.") + when {
                Browser.Lists.updating -> " " + tr("Updating…")
                Browser.Lists.failed -> " " + tr("The block lists couldn't be downloaded. They are tried again later.")
                else -> ""
            }
            Browser.Lists.updating -> tr("Updating…")
            updated != null -> tr("Updated {when}, {n} rules", "when" to DateUtils.getRelativeTimeSpanString(updated * 1000), "n" to (rules ?: "0"))
            else -> tr("Not downloaded yet")
        }
        val now = if (Browser.Lists.updating) null else pillButton(tr("Update now"), k.grid, k.text) { Browser.Lists.update(force = true) }
        body.addView(k.row(Glyph.Kind.RELOAD, tr("Update block lists"), listsLine, now) { Browser.Lists.update(force = true) }, k.matchWrap())
        header(tr("Search engine"))
        for (e in Browser.engines) {
            val on = e.id == Browser.engine.id
            body.addView(k.row(null, e.name, null, if (on) checkView() else null) {
                Browser.set("search", e.id)
            }.apply { if (on) contentDescription = "${e.name} ✓" }, k.matchWrap())
        }
        header(tr("Home page"))
        val custom = Browser.get("home").orEmpty()
        body.addView(k.row(null, getString(R.string.browser_start_title), getString(R.string.browser_shortcuts_section), if (custom.isEmpty()) checkView() else null) { Browser.set("home", "") }, k.matchWrap())
        body.addView(k.row(null, tr("An address"), custom.ifEmpty { null }, if (custom.isNotEmpty()) checkView() else null) { homeDialog(custom) }, k.matchWrap())
        header(tr("History"))
        body.addView(k.row(Glyph.Kind.HISTORY, tr("Clear history"), null) {
            Browser.History.clear()
            snackbar(tr("Cleared"), null, null)
        }, k.matchWrap())
        body.addView(k.row(Glyph.Kind.CLOSE, tr("Clear cookies and site data"), tr("Signs you out of sites, and forgets the history and the open tabs' pages.")) {
            confirmClear()
        }, k.matchWrap())
        body.addView(k.label(tr("The block lists are EasyList and EasyPrivacy (easylist.to), downloaded by VDM."), 12f, k.muted).apply {
            setPaddingRelative(k.dp(16), k.dp(24), k.dp(16), 0)
        }, k.matchWrap())
        overlay(page(tr("Browser settings"), emptyList(), body), "settings", push)
    }

    private fun checkMark() = Glyph(Glyph.Kind.CHECK, k.accent, k.dp(24))
    private fun checkView() = ImageView(this).apply { setImageDrawable(checkMark()) }

    private fun homeDialog(current: String) {
        val field = EditText(this).apply {
            setText(current.ifEmpty { "https://" })
            setSingleLine()
            inputType = InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_CLASS_TEXT
            setTextColor(k.text)
            textDirection = View.TEXT_DIRECTION_LTR
        }
        sheet { s ->
            s.addView(k.label(tr("Home page"), 22f).apply { setPaddingRelative(k.dp(24), k.dp(8), k.dp(24), k.dp(16)) })
            s.addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(k.dp(24), 0, k.dp(24), k.dp(16)) })
            val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; setPaddingRelative(k.dp(24), 0, k.dp(24), k.dp(8)) }
            buttons.addView(pillButton(tr("Cancel"), k.grid, k.text) { s.tag.let { (it as? Dialog)?.dismiss() } })
            buttons.addView(pillButton(tr("OK"), k.accent, k.onAccent) {
                val v = field.text.toString().trim()
                val u = if (v.isEmpty() || v == "https://") "" else (address(v) ?: "")
                Browser.set("home", u)
                (s.tag as? Dialog)?.dismiss()
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = k.dp(8) })
            s.addView(buttons, k.matchWrap())
        }
    }

    private fun sheet(fill: (LinearLayout) -> Unit): Dialog {
        val d = Dialog(this)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = root.layoutDirection
            background = GradientDrawable().apply {
                setColor(k.sheet)
                val r = k.dp(28).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            setPadding(0, k.dp(8), 0, k.dp(16))
            tag = d
        }
        body.addView(View(this).apply { background = k.round(k.handle, 2f) }, LinearLayout.LayoutParams(k.dp(32), k.dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, k.dp(14), 0, k.dp(14))
        })
        fill(body)
        val scroll = ScrollView(this).apply { addView(body) }
        d.setContentView(scroll)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            setDimAmount(0.32f)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            WindowCompat.setDecorFitsSystemWindows(this, false)
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { _, insets ->
            val barsInsets = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            body.setPadding(0, k.dp(8), 0, k.dp(16) + barsInsets.bottom)
            insets
        }
        d.show()
        return d
    }

    private fun sheetRow(s: LinearLayout, glyph: Glyph.Kind, label: String, end: View? = null, action: () -> Unit) {
        s.addView(k.row(glyph, label, null, end) {
            (s.tag as? Dialog)?.dismiss()
            action()
        }, k.matchWrap())
    }

    private fun menuSheet() {
        val t = BrowserTabs.current
        val url = t?.url.orEmpty()
        val web = url.startsWith("http://") || url.startsWith("https://")
        sheet { s ->
            sheetRow(s, Glyph.Kind.ADD, tr("New tab")) { show(openTab(Browser.home, false, null)) }
            sheetRow(s, Glyph.Kind.PRIVATE, tr("New private tab")) { show(openTab("", true, null)); address.requestFocus() }
            sheetRow(s, Glyph.Kind.HOME, tr("Home")) { t?.let { load(it, Browser.home) } }
            if (web) {
                sheetRow(s, Glyph.Kind.SHARE, tr("Share")) { share(url, t?.title) }
                sheetRow(s, Glyph.Kind.FIND, tr("Find in page")) { openFind() }
                val sw = k.switchView(t?.desktop == true)
                sheetRow(s, Glyph.Kind.DESKTOP, tr("Desktop site"), sw) { t?.let { it.useDesktop(!it.desktop) } }
                sheetRow(s, Glyph.Kind.EXTERNAL, tr("Open in another app")) { openElsewhere(url) }
                sheetRow(s, Glyph.Kind.COPY, tr("Copy address")) { copy(url) }
                if (offered(url)) sheetRow(s, Glyph.Kind.MDM, tr("Add to VDM")) {
                    BrowserNative.nativeAddLink(url)
                    toMdm()
                }
            }
            sheetRow(s, Glyph.Kind.HISTORY, tr("History")) { historyPage(push = true) }
            sheetRow(s, Glyph.Kind.SETTINGS, tr("Settings")) { settingsPage(push = true) }
        }
    }

    private fun shieldSheet() {
        val t = BrowserTabs.current ?: return
        val host = Browser.host(t.url) ?: return
        sheet { s ->
            s.addView(k.label(host, 22f).apply { setPaddingRelative(k.dp(24), 0, k.dp(24), k.dp(8)); textDirection = View.TEXT_DIRECTION_LTR })
            when {
                !Browser.adBlock -> s.addView(k.label(tr("Ad blocking is off in Settings."), 14f, k.muted).apply { setPaddingRelative(k.dp(24), 0, k.dp(24), k.dp(8)) })
                !Browser.Lists.ready -> {
                    val why = if (Browser.Lists.updating) tr("Updating…") else if (Browser.Lists.failed) tr("The block lists couldn't be downloaded. They are tried again later.") else null
                    s.addView(k.label(tr("Ad blocking starts once its lists have downloaded.") + (why?.let { " $it" } ?: ""), 14f, if (Browser.Lists.failed && !Browser.Lists.updating) k.warn else k.muted).apply { setPaddingRelative(k.dp(24), 0, k.dp(24), k.dp(8)) })
                    if (!Browser.Lists.updating) sheetRow(s, Glyph.Kind.RELOAD, tr("Update now")) { Browser.Lists.update(force = true) }
                }
            }
            val up = Browser.shieldUp(host)
            val sw = k.switchView(up && Browser.adBlock, Browser.adBlock)
            s.addView(k.row(if (up) Glyph.Kind.SHIELD else Glyph.Kind.SHIELD_OFF, tr("Block ads and trackers on this site"), null, sw) {
                if (!Browser.adBlock) { (s.tag as? Dialog)?.dismiss(); settingsPage(push = true); return@row }
                Browser.setShield(host, !up)
                (s.tag as? Dialog)?.dismiss()
                t.web?.reload()
            }, k.matchWrap())
            val blockedLine = if (Browser.adBlock && !Browser.Lists.ready) tr("Lists not downloaded yet") else tr("Ads and trackers blocked: {ads}", "ads" to t.blocked.get())
            s.addView(k.label(blockedLine, 16f).apply { setPaddingRelative(k.dp(24), k.dp(8), k.dp(24), 0) })
            s.addView(k.label(tr("Requests on this page: {n}", "n" to t.requests.get()), 14f, k.muted).apply { setPaddingRelative(k.dp(24), k.dp(4), k.dp(24), 0) })
        }
    }

    private fun securityInfo() {
        val t = BrowserTabs.current ?: return
        val https = t.url.startsWith("https://")
        val plain = t.url.startsWith("http://")
        if (!https && !plain && !t.certError) return
        val uri = Uri.parse(t.url)
        val host = uri.host ?: return
        val error = t.sslError
        val cert = error?.certificate ?: t.web?.certificate?.takeIf { https }
        sheet { s ->
            s.addView(k.label(host, 22f).apply {
                setPaddingRelative(k.dp(24), 0, k.dp(24), k.dp(8))
                textDirection = View.TEXT_DIRECTION_LTR
            }, k.matchWrap())
            val (glyph, ink, line, why) = when {
                t.certError -> Status(Glyph.Kind.WARN, k.warn, tr("This site's certificate isn't valid. The page wasn't loaded."), certProblem(error))
                https -> Status(Glyph.Kind.LOCK, k.text, tr("Connection is secure"), tr("What you send and see here is encrypted on its way to and from this site."))
                else -> Status(Glyph.Kind.UNLOCKED, k.warn, tr("Connection is not secure"), tr("What you send and see here can be read or changed on its way: don't type a password or a card number on this site."))
            }
            s.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPaddingRelative(k.dp(24), k.dp(8), k.dp(24), k.dp(8))
                addView(ImageView(context).apply {
                    setImageDrawable(Glyph(glyph, ink, k.dp(24)))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(k.dp(24), k.dp(24)).apply { marginEnd = k.dp(16) })
                val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                texts.addView(k.label(line, 16f, ink, bold = true))
                texts.addView(k.label(why, 14f, k.muted).apply { setPadding(0, k.dp(2), 0, 0) })
                addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }, k.matchWrap())
            if (cert == null) return@sheet
            val c = BrowserCerts.of(cert)
            certHeader(s, tr("Certificate"))
            certFields(s, c)
            if (!https || t.certError) return@sheet
            val protocol = certField(s, tr("Connection"), tr("Checking…"))
            val chain = k.row(Glyph.Kind.LIST, tr("Certificate chain"), tr("Checking…"), null, null)
            chain.alpha = 0.38f
            s.addView(chain, k.matchWrap())
            BrowserCerts.probe(host, if (uri.port > 0) uri.port else 443) { probe ->
                runOnUiThread {
                    if ((s.tag as? Dialog)?.isShowing != true) return@runOnUiThread
                    protocol.text = probe?.let { "${it.protocol} · ${it.cipher}" } ?: tr("Unknown")
                    val summary = (chain.getChildAt(chain.childCount - 1) as? LinearLayout)?.getChildAt(1) as? TextView
                    if (probe == null || probe.chain.isEmpty()) {
                        summary?.text = tr("The chain couldn't be read.")
                        return@runOnUiThread
                    }
                    summary?.text = tr("Certificates: {n}", "n" to probe.chain.size)
                    chain.alpha = 1f
                    chain.background = k.ripple(null)
                    chain.setOnClickListener {
                        (s.tag as? Dialog)?.dismiss()
                        chainPage(host, probe, c.sha256)
                    }
                }
            }
        }
    }

    private data class Status(val glyph: Glyph.Kind, val ink: Int, val line: String, val why: String)

    private fun certProblem(error: android.net.http.SslError?): String = when (error?.primaryError) {
        android.net.http.SslError.SSL_DATE_INVALID -> {
            val now = java.util.Date()
            val c = error.certificate
            when {
                c?.validNotAfterDate?.before(now) == true -> tr("The certificate has expired.")
                c?.validNotBeforeDate?.after(now) == true -> tr("The certificate isn't valid yet.")
                else -> tr("The certificate's dates aren't valid.")
            }
        }
        android.net.http.SslError.SSL_EXPIRED -> tr("The certificate has expired.")
        android.net.http.SslError.SSL_NOTYETVALID -> tr("The certificate isn't valid yet.")
        android.net.http.SslError.SSL_IDMISMATCH -> tr("The certificate is for another site.")
        android.net.http.SslError.SSL_UNTRUSTED -> tr("The certificate isn't from an authority this phone trusts.")
        else -> tr("The certificate isn't valid.")
    }

    private fun certHeader(s: LinearLayout, title: String) =
        s.addView(k.label(title, 14f, k.accentText, bold = true).apply { setPaddingRelative(k.dp(24), k.dp(16), k.dp(24), k.dp(4)) }, k.matchWrap())

    private fun certFields(s: LinearLayout, c: BrowserCerts.Cert) {
        val dates = java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG, Browser.locale)
        certField(s, tr("Issued to"), c.subject.ifEmpty { tr("Unknown") })
        certField(s, tr("Issued by"), c.issuer.ifEmpty { tr("Unknown") })
        certField(s, tr("Valid from"), c.from?.let { dates.format(it) } ?: tr("Unknown"))
        certField(s, tr("Valid until"), c.until?.let { dates.format(it) } ?: tr("Unknown"))
        val sha = c.sha256?.split(':')?.chunked(8)?.joinToString("\n") { it.joinToString(":") }
        certField(s, tr("SHA-256 fingerprint"), sha ?: tr("Unknown"), mono = true)
    }

    private fun certField(s: LinearLayout, label: String, value: String, mono: Boolean = false): TextView {
        val v = k.label(value, if (mono) 13f else 16f).apply {
            textDirection = View.TEXT_DIRECTION_LTR
            setTextIsSelectable(true)
            if (mono) typeface = android.graphics.Typeface.MONOSPACE
        }
        s.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(k.dp(24), k.dp(8), k.dp(24), k.dp(8))
            contentDescription = "$label: $value"
            addView(k.label(label, 14f, k.muted))
            addView(v)
        }, k.matchWrap())
        return v
    }

    private fun chainPage(host: String, probe: BrowserCerts.Probe, pageSha256: String?) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, k.dp(8), 0, k.dp(24)) }
        body.addView(k.label(tr("As {host} sent it just now, the site's own certificate first.", "host" to host), 14f, k.muted).apply {
            setPaddingRelative(k.dp(24), k.dp(8), k.dp(24), k.dp(8))
        }, k.matchWrap())
        certField(body, tr("Connection"), "${probe.protocol} · ${probe.cipher}")
        if (pageSha256 != null && probe.chain.firstOrNull()?.sha256 != pageSha256) {
            body.addView(k.label(tr("The site answered this check with another certificate than the page's: sites with several certificates do."), 14f, k.muted).apply {
                setPaddingRelative(k.dp(24), 0, k.dp(24), k.dp(8))
            }, k.matchWrap())
        }
        probe.chain.forEachIndexed { i, c ->
            certHeader(body, "${i + 1}. ${c.subject.ifEmpty { tr("Unknown") }}")
            certFields(body, c)
        }
        overlay(page(tr("Certificate chain"), emptyList(), body), "chain")
    }

    override fun linkMenu(tab: BrowserTab, link: String?, image: String?) {
        val target = link ?: image ?: return
        sheet { s ->
            s.addView(k.label(target, 14f, k.muted).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setPaddingRelative(k.dp(24), 0, k.dp(24), k.dp(8)); textDirection = View.TEXT_DIRECTION_LTR })
            if (link != null) {
                sheetRow(s, Glyph.Kind.ADD, tr("Open in new tab")) { openTab(link, tab.private, tab); show(BrowserTabs.current!!) }
                sheetRow(s, Glyph.Kind.PRIVATE, tr("Open in private tab")) { show(openTab(link, true, null)) }
                sheetRow(s, Glyph.Kind.COPY, tr("Copy link")) { copy(link) }
                sheetRow(s, Glyph.Kind.SHARE, tr("Share link")) { share(link, null) }
                if (offered(link) && offered(tab.url)) sheetRow(s, Glyph.Kind.DOWNLOAD, tr("Download link")) {
                    download(tab, link, tab.userAgent(), null, null, -1)
                }
            }
            if (image != null && (image.startsWith("http://") || image.startsWith("https://")) && offered(tab.url)) {
                sheetRow(s, Glyph.Kind.DOWNLOAD, tr("Download image")) { download(tab, image, tab.userAgent(), null, null, -1) }
            }
        }
    }

    override fun download(tab: BrowserTab, url: String, userAgent: String?, disposition: String?, mime: String?, length: Long) {
        val why = BrowserNative.nativeRefused(url) ?: BrowserNative.nativeRefused(tab.url)
        if (why != null) {
            snackbar(why, null, null)
            return
        }
        val name = BrowserTab.fileName(url, disposition, mime)
        val json = JSONObject()
            .put("url", url)
            .put("name", name)
            .put("mime", mime ?: JSONObject.NULL)
            .put("size", length)
            .put("page", tab.url)
            .put("cookies", tab.cookies(url) ?: JSONObject.NULL)
            .put("user_agent", userAgent ?: tab.userAgent())
            .put("private", tab.private)
            .put("ask", true)
        val err = BrowserNative.nativeDownload(json.toString())
        if (err != null) snackbar(err, null, null) else toMdm()
    }

    private fun video() {
        val t = BrowserTabs.current ?: return
        val files = t.media.filter { directFile(it) && offered(it) }.sorted().take(3)
        if (files.isEmpty()) {
            videoPage(t)
            return
        }
        sheet { s ->
            s.addView(k.label(tr("Video found"), 22f).apply { setPaddingRelative(k.dp(24), 0, k.dp(24), k.dp(8)) })
            for (url in files) {
                val name = BrowserTab.fileName(url, null, null)
                s.addView(k.row(Glyph.Kind.DOWNLOAD, tr("Download this file"), name, null) {
                    (s.tag as? Dialog)?.dismiss()
                    downloadNow(t, url, name)
                }, k.matchWrap())
            }
            s.addView(k.row(Glyph.Kind.VIDEO, tr("More qualities and formats"), null, null) {
                (s.tag as? Dialog)?.dismiss()
                videoPage(t)
            }, k.matchWrap())
        }
    }

    private fun directFile(url: String): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        val path = Uri.parse(url).path?.lowercase() ?: return false
        return listOf(".mp4", ".webm", ".mov", ".m4v", ".mkv").any { path.endsWith(it) }
    }

    private fun downloadNow(tab: BrowserTab, url: String, name: String) {
        val json = JSONObject()
            .put("url", url)
            .put("name", name)
            .put("mime", JSONObject.NULL)
            .put("size", -1L)
            .put("page", tab.url)
            .put("cookies", tab.cookies(url) ?: JSONObject.NULL)
            .put("user_agent", tab.userAgent())
            .put("private", tab.private)
        val err = BrowserNative.nativeDownload(json.toString())
        if (err != null) snackbar(err, null, null) else snackbar(tr("Downloading {name}", "name" to name), tr("View")) { toApp("downloads") }
    }

    private fun videoPage(t: BrowserTab) {
        val stream = t.streams.firstOrNull { offered(it) }
        val json = JSONObject()
            .put("page", t.url)
            .put("stream", stream ?: JSONObject.NULL)
            .put("title", t.title)
            .put("cookies", t.cookies(stream ?: t.url) ?: JSONObject.NULL)
            .put("user_agent", t.userAgent())
            .put("private", t.private)
        val err = BrowserNative.nativeVideo(json.toString())
        if (err != null) snackbar(err, null, null) else toMdm()
    }

    private fun toMdm(motion: Motion = Motion.PUSH) {
        saveTabs()
        if (isTaskRoot) {
            startActivity(
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                motion.options(this, Browser.rtl),
            )
        } else {
            motion.reveal(this, Browser.rtl)
        }
    }

    private fun snackbar(text: String, action: String?, onAction: (() -> Unit)?) {
        snack.removeAllViews()
        val ink = if (k.dark) 0xFF1A1A1A.toInt() else 0xFFF2F2F2.toInt()
        snack.addView(k.label(text, 14f, ink).apply { maxLines = 3 }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(0, k.dp(8), 0, k.dp(8)) })
        if (action != null && onAction != null) {
            snack.addView(TextView(this).apply {
                this.text = action
                setTextColor(if (k.dark) 0xFF0067C0.toInt() else 0xFF60CDFF.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(k.dp(12), k.dp(12), k.dp(12), k.dp(12))
                minHeight = k.dp(48)
                gravity = Gravity.CENTER
                background = k.ripple(null)
                setOnClickListener { snack.visibility = View.GONE; onAction() }
            })
        }
        snack.visibility = View.VISIBLE
        snack.removeCallbacks(hideSnack)
        snack.postDelayed(hideSnack, if (action != null) 6000 else 4000)
    }

    private val hideSnack = Runnable { snack.visibility = View.GONE }

    private fun openFind() {
        findBar.visibility = View.VISIBLE
        findField.setText("")
        findField.requestFocus()
        getSystemService(InputMethodManager::class.java)?.showSoftInput(findField, 0)
        BrowserTabs.current?.web?.setFindListener { active, count, done ->
            if (done) findCount.text = if (count == 0) tr("No matches") else tr("{i} of {n}", "i" to active + 1, "n" to count)
        }
    }

    private fun closeFind() {
        findBar.visibility = View.GONE
        BrowserTabs.current?.web?.clearMatches()
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(findField.windowToken, 0)
    }

    private fun share(url: String, title: String?) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
        if (title != null) send.putExtra(Intent.EXTRA_SUBJECT, title)
        startActivity(Intent.createChooser(send, null))
    }

    private fun copy(text: String) {
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(text, text))
        if (android.os.Build.VERSION.SDK_INT < 33) snackbar(tr("Copied"), null, null)
    }

    private fun openElsewhere(url: String) {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
        val chooser = Intent.createChooser(view, null)
        chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, MainActivity::class.java)))
        try {
            startActivity(chooser)
        } catch (e: ActivityNotFoundException) {
            Log.w(Browser.TAG, "no other app opens it")
        }
    }

    override fun openOutside(url: String): Boolean {
        try {
            val i = if (url.startsWith("intent:")) Intent.parseUri(url, Intent.URI_INTENT_SCHEME) else Intent(Intent.ACTION_VIEW, Uri.parse(url))
            i.addCategory(Intent.CATEGORY_BROWSABLE)
            i.component = null
            i.selector = null
            startActivity(i)
            return true
        } catch (e: ActivityNotFoundException) {
            return false
        } catch (e: Exception) {
            Log.w(Browser.TAG, "a link to another app", e)
            return false
        }
    }

    override fun fullScreen(view: View?, done: WebChromeClient.CustomViewCallback?) {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        if (view != null) {
            fullView = view
            fullDone = done
            root.addView(view, k.frameMatch())
            root.setPadding(0, 0, 0, 0)
            c.hide(WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            fullView?.let { root.removeView(it) }
            fullView = null
            fullDone?.onCustomViewHidden()
            fullDone = null
            c.show(WindowInsetsCompat.Type.systemBars())
            ViewCompat.requestApplyInsets(root)
        }
    }

    override fun pickFiles(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
        fileCallback?.onReceiveValue(null)
        fileCallback = callback
        return try {
            files.launch(params.createIntent())
            true
        } catch (e: ActivityNotFoundException) {
            fileCallback = null
            false
        }
    }

    private fun saveTabs() {
        getSharedPreferences("browser", MODE_PRIVATE).edit().putString("tabs", BrowserTabs.saved()).apply()
    }

    private fun restoreTabs() {
        val saved = getSharedPreferences("browser", MODE_PRIVATE).getString("tabs", null) ?: return
        try {
            val a = JSONArray(saved)
            var current: BrowserTab? = null
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val t = BrowserTab(false, o.getString("u"), o.optString("t"))
                BrowserTabs.add(t, null)
                if (o.optBoolean("c")) current = t
            }
            (current ?: BrowserTabs.all().lastOrNull())?.let { BrowserTabs.select(it) }
        } catch (e: Exception) {
            Log.w(Browser.TAG, "the saved tabs", e)
        }
    }

    companion object {
        fun address(text: String): String? {
            val t = text.trim()
            if (t.contains(' ')) return null
            val lower = t.lowercase()
            if (lower.startsWith("http://") || lower.startsWith("https://")) return t
            if (lower.startsWith("about:")) return t
            val host = lower.substringBefore('/').substringBefore('?')
            val local = host.startsWith("localhost") || Regex("^\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?$").matches(host)
            if (local) return "http://$t"
            if (Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+(:\\d+)?$").matches(host) && !host.endsWith(".")) return "https://$t"
            return null
        }
    }
}

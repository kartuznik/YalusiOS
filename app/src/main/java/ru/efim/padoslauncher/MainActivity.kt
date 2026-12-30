package ru.efim.padoslauncher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.PendingIntent
import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.ContentUris
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.wifi.WifiManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.CalendarContract
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewStub
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnLayout
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

class MainActivity : AppCompatActivity() {

    private val app get() = application as PadOSApp
    private val main = Handler(Looper.getMainLooper())
    private val ru = Locale("ru")
    private val dateFormat = SimpleDateFormat("EEE, d MMM", ru)
    private val insets = Rect()
    private val decelerate = DecelerateInterpolator()
    private val accelerate = AccelerateInterpolator()

    private var apps: List<AppInfo> = emptyList()
    private var byPkg: Map<String, AppInfo> = emptyMap()
    private var filtered: List<AppInfo> = emptyList()

    private lateinit var content: View
    private lateinit var clock: TextView
    private lateinit var greeting: TextView
    private lateinit var weatherIcon: ImageView
    private lateinit var weatherText: TextView
    private lateinit var dateText: TextView
    private lateinit var batteryText: TextView
    private lateinit var batteryGlyph: BatteryGlyph
    private lateinit var statusBar: View
    private lateinit var statusBattery: BatteryGlyph
    private lateinit var statusWifi: WifiGlyph
    private lateinit var statusIcons: StatusIconsView
    private lateinit var statusMonitor: StatusMonitor
    private lateinit var dock: LinearLayout
    private lateinit var favList: RecyclerView
    private lateinit var homeAdapter: HomeAdapter
    private lateinit var dragHelper: ItemTouchHelper
    private lateinit var dragLayer: DragLayer
    private lateinit var dockDrag: DockDragController
    private val dockCells = ArrayList<DockDragController.Cell>()
    /** A dock rebuild asked for while a drag had it in flux; done once the drag settles. */
    private var dockRebindPending = false
    private var editMode = false
    private var editDone: TextView? = null

    private lateinit var monthView: MonthView
    private lateinit var tabCalendar: TextView
    private lateinit var tabNote: TextView
    private lateinit var segPill: View
    private lateinit var noteText: TextView
    private lateinit var noteEditor: View
    private lateinit var noteInput: EditText
    private lateinit var noteEditorTitle: TextView
    private lateinit var noteClear: TextView
    private lateinit var tabTasks: TextView
    private lateinit var taskPanel: View
    private lateinit var taskList: LinearLayout
    private lateinit var taskClear: TextView
    /** What the shared note editor writes to on close. */
    private var editTarget: EditTarget? = null
    private var taskItems: MutableList<TaskItem> = mutableListOf()
    private var pillAnimator: ValueAnimator? = null
    private var accentAnim: ValueAnimator? = null

    private var library: View? = null
    /** The library or search panel an icon was lifted from, until the drag settles (see [beginExternalDrag]). */
    private var dragOrigin: View? = null
    private var libraryAdapter: AppAdapter? = null
    private var libraryPanel: LibraryController? = null
    private var librarySearch: EditText? = null
    /** Folder an app is being dragged out of, until the drop settles or the gesture is cancelled. */
    private var dragFolder: HomeItem.Folder? = null
    private var dragFolderApp: String? = null

    private var search: View? = null
    private var searchInput: EditText? = null
    private var searchAdapter: AppAdapter? = null
    private var searchHits: List<AppInfo> = emptyList()

    private var controlView: View? = null
    private var control: ControlCenter? = null
    private var folders: FolderController? = null
    /** The one compact sheet on screen (settings, appearance, clock or hidden apps) and its kind. */
    private var sheet: GlassSheet? = null
    private var sheetView: View? = null
    private var sheetKind: String? = null
    private var pendingSheet: String? = null
    private var pendingSheetScroll = 0
    private var pendingLibrary = false
    private var pendingLibraryCategory: String? = null
    private var pendingLibraryQuery = ""
    private var weatherSheet: WeatherSheet? = null
    private var weatherView: View? = null
    private var nc: NotificationCenter? = null
    private var ncView: View? = null

    /** Glass island under the status bar with the notification count; hidden at zero and in edit mode. */
    private lateinit var notifPill: View
    private lateinit var notifPillCount: TextView
    private var pillShown = false
    private var badgeCounts: Map<String, Int> = emptyMap()
    private val dockBadges = ArrayList<Pair<String, TextView>>()
    private val notifyObserver: () -> Unit = { applyBadges() }

    /** Recently used apps shown in the dock after the pinned ones. */
    private var recentPkgs: List<String> = emptyList()
    private val backdropListener: () -> Unit = {
        if (Backdrop.current == null) coverHome(false)
        invalidateGlass()
    }
    /** Views of the home screen that are not drawn now (see [coverHome]). */
    private val covered = ArrayList<View>()

    /** The long-press context menu, drawn inside this window (see [GlassMenu]). */
    private lateinit var menu: GlassMenu
    private var returningFromApp = false
    private var resumed = false
    /** The next resume follows a start or another app, not a plain unlock: only then the caches are worth a trim. */
    private var trimOnResume = true

    private val noteEditorOpen: Boolean get() = noteEditor.visibility == View.VISIBLE
    private val libraryOpen: Boolean get() = library?.visibility == View.VISIBLE
    private val searchOpen: Boolean get() = search?.visibility == View.VISIBLE
    private val controlOpen: Boolean get() = controlView?.visibility == View.VISIBLE
    private val folderOpen: Boolean get() = folders?.isOpen == true
    private val sheetOpen: Boolean get() = sheet?.isOpen == true
    private val weatherOpen: Boolean get() = weatherSheet?.isOpen == true
    private val ncOpen: Boolean get() = nc?.isOpen == true
    private val anyOverlayOpen: Boolean
        get() = noteEditorOpen || libraryOpen || searchOpen || controlOpen || folderOpen || sheetOpen || weatherOpen ||
            ncOpen

    // Home-screen swipe and empty-space long-press tracking (see dispatchTouchEvent).
    private val swipeMin by lazy { resources.getDimension(R.dimen.swipe_min) }
    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }
    /** Our status bar plus some slack: a pull from here opens the Control Center (right) or notifications. */
    private val edgeBand get() = insets.top + resources.getDimension(R.dimen.edge_band_slack)
    private var longPressInGesture = false
    private var swipeTracking = false
    private var editExitTap = false
    private var swipeFired = false
    private var emptyPressFired = false
    private var downX = 0f
    private var downY = 0f
    private val doubleTapTimeout by lazy { ViewConfiguration.getDoubleTapTimeout().toLong() }
    /** Finger jitter still counts as a tap; a swipe is recognised separately from 30 dp. */
    private val doubleTapStill by lazy { 24f * resources.displayMetrics.density }
    private val doubleTapNear by lazy { 48f * resources.displayMetrics.density }
    private var lastEmptyTapAt = 0L
    private var lastEmptyTapX = 0f
    private var lastEmptyTapY = 0f

    private val tickReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            updateDate()
            updateTimeOfDay()
            monthView.invalidate()
            nc?.refreshTimes()
            refreshWeather(force = false)
            app.weather.cached()?.let(::showWeather)
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = updateBattery(intent)
    }

    private val wifiReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = updateWifi()
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val pkg = intent.data?.schemeSpecificPart
            pkg?.let { app.icons.evictPackage(it) }
            reloadApps(changedPkg = pkg)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = app.layoutPrefs
        Accent.index = prefs.accent
        app.icons.tintColor = Accent.color
        app.icons.style = prefs.iconStyle
        GlassDrawable.level = prefs.glassLevel
        GlassDrawable.tone = DayTone.tone(prefs.warmTone)
        Point().also { windowManager.defaultDisplay.getRealSize(it) }.let {
            Backdrop.screenW = it.x
            Backdrop.screenH = it.y
        }
        setupWindow()
        setContentView(R.layout.activity_main)
        menu = GlassMenu(this, findViewById(R.id.root)) { scheduleRenderTrim() }
        applyWallpaperMode()
        app.onBackdropChanged = backdropListener
        app.loadBackdrop()

        content = findViewById(R.id.content)
        clock = findViewById(R.id.clock)
        greeting = findViewById(R.id.greeting)
        ClockStyle.apply(clock, prefs.clockStyle)
        weatherIcon = findViewById(R.id.weather_icon)
        weatherText = findViewById(R.id.weather_text)
        dateText = findViewById(R.id.date_text)
        batteryText = findViewById(R.id.battery_text)
        val density = resources.displayMetrics.density
        batteryGlyph = BatteryGlyph(this, density)
        findViewById<ImageView>(R.id.battery_glyph).setImageDrawable(batteryGlyph)
        statusBar = findViewById(R.id.status_bar)
        statusBattery = BatteryGlyph(this, density, showPercentInside = true)
        findViewById<ImageView>(R.id.status_battery).setImageDrawable(statusBattery)
        statusWifi = WifiGlyph(density)
        findViewById<ImageView>(R.id.status_wifi).setImageDrawable(statusWifi)
        statusIcons = findViewById(R.id.status_icons)
        statusMonitor = StatusMonitor(this) { statusIcons.set(it) }
        dock = findViewById(R.id.dock)
        favList = findViewById(R.id.fav_list)
        monthView = findViewById(R.id.month_view)
        tabCalendar = findViewById(R.id.tab_calendar)
        tabNote = findViewById(R.id.tab_note)
        tabTasks = findViewById(R.id.tab_tasks)
        segPill = findViewById(R.id.seg_pill)
        noteText = findViewById(R.id.note_text)
        noteEditor = findViewById(R.id.note_editor)
        noteInput = findViewById(R.id.note_input)
        noteEditorTitle = findViewById(R.id.note_editor_title)
        noteClear = findViewById(R.id.note_clear)
        taskPanel = findViewById(R.id.task_panel)
        taskList = findViewById(R.id.task_list)
        taskClear = findViewById(R.id.task_clear)
        Accent.links(taskClear)
        taskItems = app.tasks.load()

        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        monthView.rowFactor = if (landscape) 0.85f else 0.70f

        Accent.fill(findViewById(R.id.note_done))
        Accent.input(noteInput)
        findViewById<View>(R.id.info_card).background =
            GlassDrawable.light(this, resources.getDimension(R.dimen.card_radius) / density)
        findViewById<View>(R.id.info_chip).background =
            GlassDrawable.light(this, resources.getDimension(R.dimen.chip_radius) / density)
        findViewById<View>(R.id.note_panel).background = GlassDrawable.panel(this, 28f)
        dock.background = GlassDrawable.light(this, 30f)
        @Suppress("DEPRECATION")
        window.decorView.setOnSystemUiVisibilityChangeListener(::onSystemUiChanged)

        notifPill = findViewById(R.id.notif_pill)
        notifPillCount = findViewById(R.id.notif_pill_count)
        notifPill.background = GradientDrawable().apply {
            cornerRadius = 15 * density
            setColor(0x8C181C22.toInt())
            setStroke(density.toInt().coerceAtLeast(1), 0x3DFFFFFF)
        }
        notifPill.setOnClickListener { openNotifications() }
        PressSpring.attach(notifPill, notifPill, PressSpring.TILE)

        monthView.onDayClick = { y, m, d -> if (!editMode) openDayEditor(y, m, d) }
        monthView.onTitleLongPress = {
            if (!editMode) {
                Haptics.longPress(this)
                openCalendar()
            }
        }
        monthView.hasNote = { app.dateNotes.has(it) }
        tabCalendar.setOnClickListener { setCardMode(LayoutPrefs.MODE_CALENDAR) }
        tabNote.setOnClickListener { setCardMode(LayoutPrefs.MODE_NOTE) }
        tabTasks.setOnClickListener { setCardMode(LayoutPrefs.MODE_TASKS) }
        findViewById<View>(R.id.task_add).setOnClickListener { if (!editMode) openTaskEditor(null) }
        taskClear.setOnClickListener { clearDoneTasks() }
        noteClear.setOnClickListener {
            noteInput.setText("")
            closeNoteEditor()
        }
        findViewById<View>(R.id.cc_entry).setOnClickListener { openControlCenter() }
        findViewById<View>(R.id.info_card).setOnClickListener {
            if (app.layoutPrefs.cardMode == LayoutPrefs.MODE_NOTE) openNoteEditor()
        }
        noteEditor.setOnClickListener { closeNoteEditor() }
        findViewById<View>(R.id.note_panel).setOnClickListener { /* swallow taps inside the panel */ }
        findViewById<View>(R.id.note_done).setOnClickListener { closeNoteEditor() }

        homeAdapter = HomeAdapter(
            app.icons, { byPkg[it] }, homeCallbacks,
            resources.getDimensionPixelSize(R.dimen.home_item_vpad_top), resources.getDimensionPixelSize(R.dimen.home_item_vpad),
        )
        homeAdapter.showLabels = app.layoutPrefs.showLabels
        favList.apply {
            // The home grid never scrolls; a scrollable layout manager would steal moves from icons and drags.
            layoutManager = object : GridLayoutManager(this@MainActivity, resources.getInteger(R.integer.fav_span)) {
                override fun canScrollVertically() = false
            }
            adapter = homeAdapter
            itemAnimator = DefaultItemAnimator().apply { supportsChangeAnimations = false }
            clipChildren = false
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateHomeRowPadding() }
        }
        val root = findViewById<FrameLayout>(R.id.root)
        dragLayer = DragLayer(root)
        dockDrag = DockDragController(dock, favList, homeAdapter, dragLayer, root, dockHost)
        dragHelper = ItemTouchHelper(HomeDragCallback(homeAdapter, root, dragLayer, dockDrag, ::mergeHomeItems) { dragging ->
            if (dragging) {
                Haptics.tick(this)
            } else {
                app.layoutPrefs.home = homeAdapter.items.toList()
                if (dockRebindPending) bindDock()
            }
        })
        dragHelper.attachToRecyclerView(favList)
        findViewById<View>(R.id.info_chip).setOnClickListener { openWeather() }
        val openClock = View.OnClickListener { if (!editMode) openSheet(GlassSheet.CLOCK) }
        clock.setOnClickListener(openClock)
        greeting.setOnClickListener(openClock)

        findViewById<View>(R.id.root).setOnApplyWindowInsetsListener { _, wi ->
            // Immersive mode hides the status bar; the stable top inset keeps the layout where it was.
            insets.set(
                wi.systemWindowInsetLeft, maxOf(wi.systemWindowInsetTop, wi.stableInsetTop),
                wi.systemWindowInsetRight, wi.systemWindowInsetBottom,
            )
            content.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            placeStatusBar()
            listOfNotNull(library, search, controlView, sheetView, weatherView, ncView).forEach(::applyInsets)
            editDone?.let(::placeEditDone)
            placePill()
            wi
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    menu.isOpen -> menu.dismiss()
                    noteEditorOpen -> closeNoteEditor()
                    sheetOpen -> sheet?.close()
                    weatherOpen -> weatherSheet?.close()
                    ncOpen -> closeNotifications()
                    folderOpen -> folders?.close()
                    controlOpen -> closeControlCenter()
                    searchOpen -> closeSearch()
                    libraryOpen && libraryPanel?.onBack() == true -> Unit
                    editMode -> setEditMode(false)
                    else -> closeLibrary()
                }
            }
        })

        registerReceiver(packageReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        })
        app.notify.observe(notifyObserver)

        applyCardMode(app.layoutPrefs.cardMode, animate = false)
        app.weather.cached()?.let(::showWeather)
        updateTimeOfDay()
        if (savedInstanceState?.getBoolean(STATE_EDIT) == true) setEditMode(true)
        pendingSheet = savedInstanceState?.getString(STATE_SHEET)
        pendingSheetScroll = savedInstanceState?.getInt(STATE_SHEET_SCROLL) ?: 0
        pendingLibrary = savedInstanceState?.getBoolean(STATE_LIBRARY) == true
        pendingLibraryCategory = savedInstanceState?.getString(STATE_LIBRARY_CATEGORY)
        pendingLibraryQuery = savedInstanceState?.getString(STATE_LIBRARY_QUERY).orEmpty()
        app.appList?.let { list ->
            setApps(list)
            if (prefs.dockRecents) recentPkgs = app.recentList.take(recentCount())
            bindHome()
        }
        if (pendingLibrary) {
            if (app.appList != null) {
                pendingLibrary = false
                openLibrary(
                    animate = false,
                    category = pendingLibraryCategory,
                    query = pendingLibraryQuery,
                )
            } else {
                content.animate().cancel()
                content.alpha = 0f
                content.visibility = View.INVISIBLE
            }
        }
        reloadApps()
        applyBadges()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (sheetOpen) {
            outState.putString(STATE_SHEET, sheetKind)
            outState.putInt(STATE_SHEET_SCROLL, sheet?.scrollY ?: 0)
        }
        outState.putBoolean(STATE_EDIT, editMode)
        if (libraryOpen) {
            outState.putBoolean(STATE_LIBRARY, true)
            outState.putString(STATE_LIBRARY_CATEGORY, libraryPanel?.openedCategory?.name)
            outState.putString(STATE_LIBRARY_QUERY, librarySearch?.text?.toString().orEmpty())
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        registerReceiver(tickReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        })
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::updateBattery)
        registerReceiver(wifiReceiver, IntentFilter().apply {
            addAction(WifiManager.RSSI_CHANGED_ACTION)
            addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
        })
        statusMonitor.start()
        updateWifi()
        setupWindow()
        updateDate()
        updateTimeOfDay()
        monthView.resetToCurrent()
        monthView.invalidate()
        refreshWeather(force = false)
        updateRecents()
        centerWallpaper()
        if (returningFromApp) {
            returningFromApp = false
            if (!anyOverlayOpen) flyInIcons()
        }
        if (trimOnResume) {
            trimOnResume = false
            scheduleRenderTrim()
        }
        // Пауза снимается всегда: иначе после любого ухода сетка и папка больше не качаются.
        homeAdapter.resumeWiggle()
        folders?.resumeWiggle()
        if (editMode) applyDockEdit()
        if (LockController.shouldShow(this) && getSystemService(PowerManager::class.java).isInteractive) {
            coverHome()
            LockController.show(this, charge = false)
        } else {
            revealHome()
            if (intent.getBooleanExtra(LockController.EXTRA_NOTE, false)) {
                intent.removeExtra(LockController.EXTRA_NOTE)
                setCardMode(LayoutPrefs.MODE_NOTE)
                openNoteEditor()
            }
        }
    }

    /** Сон гасит главный экран раньше SCREEN_OFF. Блокировка ставится сразу, без ожидания рассылки. */
    private fun coverForSleep() {
        if (LockController.bypassed(this) || !sleeping()) return
        coverHome()
        LockController.lockForSleep(this)
    }

    private fun sleeping(): Boolean {
        if (getSystemService(PowerManager::class.java)?.isInteractive == false) return true
        val state = windowManager.defaultDisplay.state
        return state == android.view.Display.STATE_OFF ||
            state == android.view.Display.STATE_DOZE ||
            state == android.view.Display.STATE_DOZE_SUSPEND
    }

    private var lockRevealTries = 0

    private fun coverHome() {
        findViewById<View>(R.id.root)?.visibility = View.INVISIBLE
        lockRevealTries = 0
        main.removeCallbacks(revealIfUnlocked)
        main.postDelayed(revealIfUnlocked, 700)
    }

    private fun revealHome() {
        main.removeCallbacks(revealIfUnlocked)
        lockRevealTries = 0
        findViewById<View>(R.id.root)?.visibility = View.VISIBLE
    }

    /** Если блокировка не поднялась, пустой экран не должен остаться. После разблокировки содержимое возвращается. */
    private val revealIfUnlocked = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            if (LockController.shouldShow(this@MainActivity) &&
                getSystemService(PowerManager::class.java).isInteractive
            ) {
                if (LockController.lockOnTop) return
                // Блокировка есть, но её перекрыли, либо она так и не вышла наверх.
                LockController.markCovered()
                LockController.show(this@MainActivity, charge = false)
                lockRevealTries++
                if (lockRevealTries < 3) main.postDelayed(this, 700)
                else revealHome()
                return
            }
            if (!LockController.shouldShow(this@MainActivity)) revealHome()
        }
    }

    override fun onStart() {
        super.onStart()
        main.removeCallbacks(fullTrim)
    }

    override fun onStop() {
        super.onStop()
        coverForSleep()
        if (isChangingConfigurations || !otherAppInFront()) return
        trimOnResume = true
        main.postDelayed(fullTrim, FULL_TRIM_DELAY_MS)
    }

    /** For a stopped home: the screen is on and our lock is not the thing covering it. */
    private fun otherAppInFront() = getSystemService(PowerManager::class.java).isInteractive &&
        !LockController.shouldShow(this) &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    override fun onPause() {
        resumed = false
        dragLayer.finish()
        dockDrag.cancel()
        main.removeCallbacks(releaseHiddenOrigin)
        releaseHiddenOrigin.run()
        homeAdapter.pauseWiggle()
        dockCells.forEach(::stopDockWiggle)
        folders?.pauseWiggle()
        unregisterReceiver(tickReceiver)
        unregisterReceiver(batteryReceiver)
        unregisterReceiver(wifiReceiver)
        statusMonitor.stop()
        menu.dismiss(animate = false)
        closeNoteEditor()
        coverForSleep()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        menu.dismiss(animate = false)
        closeNoteEditor()
        sheet?.close(animate = false)
        weatherSheet?.close(animate = false)
        closeNotifications(animate = false)
        folders?.close(animate = false)
        if (editMode) setEditMode(false)
        closeControlCenter(animate = false)
        closeSearch(animate = false)
        closeLibrary()
        if (LockController.shouldShow(this) && getSystemService(PowerManager::class.java).isInteractive) {
            coverHome()
            if (!LockController.lockOnTop) LockController.markCovered()
            LockController.show(this, charge = false)
        } else if (intent.getBooleanExtra(LockController.EXTRA_NOTE, false)) {
            intent.removeExtra(LockController.EXTRA_NOTE)
            setCardMode(LayoutPrefs.MODE_NOTE)
            openNoteEditor()
        }
    }

    override fun onDestroy() {
        main.removeCallbacks(reimmerse)
        main.removeCallbacks(fullTrim)
        main.removeCallbacks(releaseHiddenOrigin)
        main.removeCallbacks(revealIfUnlocked)
        unregisterReceiver(packageReceiver)
        app.notify.unobserve(notifyObserver)
        control?.stop()
        nc?.release()
        nc = null
        ncView = null
        if (app.onBackdropChanged === backdropListener) app.onBackdropChanged = null
        super.onDestroy()
    }

    /**
     * Plain (non-sticky) immersive: when the system status bar is pulled in, the flags drop and
     * [onSystemUiChanged] hears about it. Sticky mode showed the system bar over ours without telling anyone.
     */
    @Suppress("DEPRECATION")
    private fun setupWindow() {
        window.decorView.systemUiVisibility = IMMERSIVE_FLAGS
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
    }

    /**
     * The system status bar is on screen: ours goes away in the same frame, so the two never overlap, and the
     * system one is hidden again after [REIMMERSE_MS]. Ours comes back when the flags are set again.
     */
    @Suppress("DEPRECATION")
    private fun onSystemUiChanged(visibility: Int) {
        if (visibility and View.SYSTEM_UI_FLAG_FULLSCREEN == 0) {
            statusBar.visibility = View.INVISIBLE
            main.removeCallbacks(reimmerse)
            main.postDelayed(reimmerse, REIMMERSE_MS)
        } else {
            statusBar.visibility = View.VISIBLE
        }
    }

    /** Only while home is in front and focused; a later focus or resume brings the flags back anyway. */
    private val reimmerse = Runnable { if (resumed && hasWindowFocus() && !isDestroyed) setupWindow() }

    /**
     * Dialogs, the system shade and other windows drop the immersive flags; they come back shortly after the
     * focus returns (not at once: the closing window's animation would race the flags).
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        // «Домой» мог оставить главный экран сверху, пока LockActivity ещё существует.
        if (LockController.shouldShow(this) &&
            getSystemService(PowerManager::class.java).isInteractive &&
            !LockController.lockOnTop
        ) {
            coverHome()
            LockController.markCovered()
            LockController.show(this, charge = false)
        }
        main.removeCallbacks(reimmerse)
        main.postDelayed(reimmerse, REFOCUS_MS)
    }

    private fun placeStatusBar() {
        val lp = statusBar.layoutParams
        if (lp.height != insets.top) {
            lp.height = insets.top
            statusBar.layoutParams = lp
        }
        val side = resources.getDimensionPixelSize(R.dimen.side_margin)
        statusBar.setPadding(insets.left + side, 0, insets.right + side, 0)
    }

    /** Pulls down the system notification shade (EXPAND_STATUS_BAR, a normal permission). */
    @android.annotation.SuppressLint("WrongConstant")
    private fun openSystemShade() {
        try {
            val sbm = getSystemService("statusbar") ?: return
            sbm.javaClass.getMethod("expandNotificationsPanel").invoke(sbm)
        } catch (_: Throwable) {
        }
    }

    private fun applyInsets(v: View) = v.setPadding(insets.left, insets.top, insets.right, insets.bottom)

    // ---------- wallpaper, glass and time of day ----------

    /**
     * A PadOS preset is painted by the home window itself; the system wallpaper is then not composited
     * under it at all. The system wallpaper file is never touched.
     */
    private fun applyWallpaperMode() {
        val root = findViewById<View>(R.id.root)
        val preset = WallPreset.byId(app.layoutPrefs.wallpaper)
        if (preset != null) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            root.background = WallPresetDrawable(preset)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            root.background = null
        }
    }

    /** Fixed centred offsets, so the blurred copy under the glass lines up with what ImageWallpaper shows. */
    private fun centerWallpaper() {
        if (WallPreset.byId(app.layoutPrefs.wallpaper) != null) return
        window.decorView.post {
            val token = window.decorView.windowToken ?: return@post
            try {
                WallpaperManager.getInstance(this).setWallpaperOffsets(token, 0.5f, 0.5f)
            } catch (_: Exception) {
            }
        }
    }

    /** Glass drawables re-read the backdrop and tone on draw; every view is invalidated once to get there. */
    private fun invalidateGlass() {
        fun walk(v: View) {
            v.invalidate()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(window.decorView)
    }

    private fun updateTimeOfDay() {
        val prefs = app.layoutPrefs
        greeting.visibility = if (prefs.greeting) View.VISIBLE else View.GONE
        if (prefs.greeting) greeting.text = DayTone.greeting(this, DayTone.period(), prefs.greetingName)
        val tone = DayTone.tone(prefs.warmTone)
        if (tone != GlassDrawable.tone) {
            GlassDrawable.tone = tone
            invalidateGlass()
        }
    }

    // ---------- home-screen gestures ----------

    /**
     * Vertical swipes on the home screen: down on the right top → Control Center, down elsewhere → search,
     * up from the lower part → App Library. Once a swipe is recognised the children get ACTION_CANCEL,
     * so icons never launch or long-press from the same gesture.
     *
     * A finger that already opened the long-press menu keeps drifting as it lifts; swipes are off for the
     * rest of that gesture, otherwise the opening search/library would dismiss the menu right away.
     *
     * A still finger on empty home space (no icon, card, pill, dock or clock under it) opens «Оформление»
     * after the long-press timeout; any move beyond the touch slop cancels it before a swipe can start.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // A drag from the dock owns the rest of the gesture: its cell leaves the dock while the finger is down.
        if (dockDrag.active) {
            dockDrag.onTouch(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                main.post(releaseHiddenOrigin)
            }
            return true
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                longPressInGesture = false
                swipeTracking = !anyOverlayOpen && !editMode && !menu.isOpen
                swipeFired = false
                emptyPressFired = false
                downX = ev.x
                downY = ev.y
                main.removeCallbacks(emptyLongPress)
                if (swipeTracking && isEmptyHomeSpot(ev.x, ev.y)) {
                    main.postDelayed(emptyLongPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN ->
                main.removeCallbacks(emptyLongPress)
        }
        if (ev.actionMasked == MotionEvent.ACTION_MOVE &&
            abs(ev.x - downX) + abs(ev.y - downY) > touchSlop
        ) {
            main.removeCallbacks(emptyLongPress)
            editExitTap = false
        }
        if (ev.actionMasked == MotionEvent.ACTION_MOVE &&
            hypot(ev.x - downX, ev.y - downY) > doubleTapStill
        ) {
            lastEmptyTapAt = 0L
        }
        if (editMode) trackEditExitTap(ev)
        if (emptyPressFired) return true
        when (ev.actionMasked) {
            // Once the calendar follows the finger sideways, the rest of the gesture is its own.
            MotionEvent.ACTION_MOVE -> if (swipeTracking && !swipeFired && !longPressInGesture && !monthView.dragging) {
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (abs(dy) > swipeMin && abs(dy) > abs(dx) * 1.5f) {
                    val w = window.decorView.width
                    val h = window.decorView.height
                    val open: (() -> Unit)? = when {
                        dy > 0 && downY < edgeBand -> if (downX > w * 0.6f) ::openControlCenter else ::openNotifications
                        dy > 0 && downX > w * 0.6f && downY < h * 0.5f -> ::openControlCenter
                        dy > 0 && downX < w * 0.4f && downY < h * 0.4f -> ::openNotifications
                        dy > 0 -> ::openSearch
                        downY > h * 0.4f -> ::openLibrary
                        else -> null
                    }
                    if (open != null) {
                        swipeFired = true
                        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                        open()
                        return true
                    }
                }
            }
        }
        if (swipeFired) {
            lastEmptyTapAt = 0L
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_UP) considerDoubleTap(ev)
        if (ev.actionMasked == MotionEvent.ACTION_CANCEL || ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            lastEmptyTapAt = 0L
        }
        return super.dispatchTouchEvent(ev)
    }

    /** Second still tap on the same empty spot turns the screen off. The first tap does nothing. */
    private fun considerDoubleTap(ev: MotionEvent) {
        val eligible = app.layoutPrefs.doubleTapLock && swipeTracking && !swipeFired &&
            !emptyPressFired && !longPressInGesture && !anyOverlayOpen && !editMode && !menu.isOpen &&
            hypot(ev.x - downX, ev.y - downY) <= doubleTapStill &&
            isEmptyHomeSpot(downX, downY) && isEmptyHomeSpot(ev.x, ev.y)
        if (!eligible) {
            lastEmptyTapAt = 0L
            return
        }
        val now = android.os.SystemClock.uptimeMillis()
        val near = hypot(ev.x - lastEmptyTapX, ev.y - lastEmptyTapY) <= doubleTapNear
        if (lastEmptyTapAt != 0L && now - lastEmptyTapAt <= doubleTapTimeout && near) {
            lastEmptyTapAt = 0L
            if (app.layoutPrefs.standbyCharge) StandByController.openFromGesture(this)
            else if (LockController.adminActive(this)) LockController.lockScreen(this)
            else LockController.requestAdmin(this)
            return
        }
        lastEmptyTapAt = now
        lastEmptyTapX = ev.x
        lastEmptyTapY = ev.y
    }

    /** In edit mode a still tap anywhere but a grid cell, the dock or «Готово» leaves it, as on iPad. */
    private fun trackEditExitTap(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> editExitTap = !anyOverlayOpen && !menu.isOpen && isEditExitSpot(ev.x, ev.y)
            MotionEvent.ACTION_UP -> if (editExitTap) {
                editExitTap = false
                main.post { if (editMode && !anyOverlayOpen) setEditMode(false) }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> editExitTap = false
        }
    }

    private fun isEditExitSpot(x: Float, y: Float): Boolean {
        if (y > window.decorView.height - insets.bottom) return false
        if (listOfNotNull<View>(dock, editDone).any { hits(it, x, y) }) return false
        if (hits(favList, x, y)) {
            val loc = IntArray(2).also(favList::getLocationInWindow)
            if (favList.findChildViewUnder(x - loc[0], y - loc[1]) != null) return false
        }
        return true
    }

    private val emptyLongPress = Runnable {
        if (!swipeTracking || swipeFired || longPressInGesture || anyOverlayOpen || editMode || isDestroyed) return@Runnable
        emptyPressFired = true
        longPressInGesture = true
        val now = android.os.SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
        Haptics.longPress(this)
        openSheet(GlassSheet.APPEARANCE)
    }

    /** True when nothing interactive is under the window point: no grid cell, card, pill, dock, clock or greeting. */
    private fun isEmptyHomeSpot(x: Float, y: Float): Boolean {
        if (y > window.decorView.height - insets.bottom || y < edgeBand) return false
        val blockers = listOfNotNull<View>(
            clock, greeting, dock, editDone, notifPill,
            findViewById(R.id.info_card), findViewById(R.id.info_chip),
        )
        if (blockers.any { hits(it, x, y) }) return false
        if (hits(favList, x, y)) {
            val loc = IntArray(2).also(favList::getLocationInWindow)
            if (favList.findChildViewUnder(x - loc[0], y - loc[1]) != null) return false
        }
        return true
    }

    private fun hits(v: View, x: Float, y: Float): Boolean {
        if (!v.isShown) return false
        val loc = IntArray(2).also(v::getLocationInWindow)
        return x >= loc[0] && x < loc[0] + v.width && y >= loc[1] && y < loc[1] + v.height
    }

    // ---------- apps ----------

    private fun setApps(list: List<AppInfo>) {
        apps = list
        byPkg = LinkedHashMap<String, AppInfo>().apply { list.forEach { putIfAbsent(it.pkg, it) } }
    }

    /**
     * Reads the app list again; the grid and the dock are rebuilt only when it differs from what they show.
     * [changedPkg] was installed, updated or removed: its icon may be new even if the list is the same.
     */
    private fun reloadApps(changedPkg: String? = null) {
        app.io.execute {
            val list = app.appRepo.load()
            main.post {
                app.appList = list
                if (isDestroyed) return@post
                if (list != apps || (changedPkg != null && changedPkg in byPkg)) {
                    setApps(list)
                    if (!editMode || homeAdapter.items.isEmpty()) bindHome() else bindDock()
                    if (library != null) filterLibrary(librarySearch?.text?.toString().orEmpty())
                    if (searchOpen) filterSearch(searchInput?.text?.toString().orEmpty())
                    folders?.refresh()
                }
                updateRecents()
                pendingSheet?.let {
                    pendingSheet = null
                    openSheet(it, animate = false, scrollTo = pendingSheetScroll)
                }
                if (pendingLibrary) {
                    pendingLibrary = false
                    openLibrary(
                        animate = false,
                        category = pendingLibraryCategory,
                        query = pendingLibraryQuery,
                    )
                }
            }
        }
    }

    private fun bindHome() {
        homeAdapter.submit(normalized(app.layoutPrefs.home))
        bindDock()
    }

    /** Drops uninstalled apps; a folder left with one app turns back into that app, an empty one disappears. */
    private fun normalized(items: List<HomeItem>): List<HomeItem> = items.mapNotNull { item ->
        when (item) {
            is HomeItem.App -> item.takeIf { byPkg.containsKey(it.pkg) }
            is HomeItem.Folder -> {
                item.apps.retainAll { byPkg.containsKey(it) }
                when (item.apps.size) {
                    0 -> null
                    1 -> HomeItem.App(item.apps[0])
                    else -> item
                }
            }
        }
    }

    private fun homeContains(pkg: String) = homeAdapter.items.any {
        (it is HomeItem.App && it.pkg == pkg) || (it is HomeItem.Folder && pkg in it.apps)
    }

    /** Applies a home grid change: normalises, shows and saves right away (also in edit mode, so a rotation keeps it). */
    private fun commitHome(items: List<HomeItem> = homeAdapter.items.toList()) {
        val clean = normalized(items)
        homeAdapter.submit(clean)
        app.layoutPrefs.home = clean
    }

    // ---------- home edit mode, folders ----------

    private val homeCallbacks = object : HomeAdapter.Callbacks {
        override fun onAppClick(info: AppInfo, from: View) = launch(info, from)
        override fun onFolderClick(folder: HomeItem.Folder, from: View) = openFolder(folder)
        override fun onItemLongPress(item: HomeItem, anchor: View) {
            longPressInGesture = true
            when (item) {
                is HomeItem.App -> byPkg[item.pkg]?.let { showMenu(it, anchor, MENU_FROM_HOME) }
                is HomeItem.Folder -> showFolderMenu(item, anchor)
            }
        }
        override fun onLongPressEdit(holder: HomeAdapter.Holder) {
            longPressInGesture = true
            setEditMode(true)
        }
        override fun onRemove(item: HomeItem) {
            Haptics.tick(this@MainActivity)
            when (item) {
                is HomeItem.App -> commitHome(homeAdapter.items - item)
                is HomeItem.Folder -> dissolveFolder(item)
            }
        }
        override fun onStartDrag(holder: HomeAdapter.Holder) {
            longPressInGesture = true
            dragHelper.startDrag(holder)
        }
        override fun onLongPressDrag(holder: HomeAdapter.Holder) {
            longPressInGesture = true
            setEditMode(true)
            dragHelper.startDrag(holder)
        }
    }

    /**
     * Turning it on drops the menu, the badges and the pill in this frame (no fade): a long press flows from
     * the menu straight into editing. «−» shows at once too; the wiggle starts with the rebind.
     */
    private fun setEditMode(on: Boolean) {
        if (editMode == on) {
            menu.dismiss(animate = false)
            return
        }
        editMode = on
        menu.dismiss(animate = false)
        homeAdapter.editMode = on
        folders?.editMode = on
        if (on) {
            homeAdapter.showEditNow()
            Haptics.longPress(this)
            showEditDone()
        } else {
            editDone?.let { v -> v.animate().alpha(0f).setDuration(150).withEndAction { v.visibility = View.GONE }.start() }
            if (homeAdapter.items.isNotEmpty()) app.layoutPrefs.home = homeAdapter.items.toList()
        }
        applyDockEdit()
        bindDockBadges()
        updatePill(animate = !on)
    }

    /**
     * In landscape the pill sits at the top centre, between the clock and the info card. In portrait the card
     * reaches the centre, so the pill moves down into the free band above the dock.
     */
    private fun placeEditDone(v: View) {
        val density = resources.displayMetrics.density
        val portrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val lp = v.layoutParams as FrameLayout.LayoutParams
        lp.gravity = (if (portrait) Gravity.BOTTOM else Gravity.TOP) or Gravity.CENTER_HORIZONTAL
        v.layoutParams = lp
        if (!portrait) {
            v.translationY = insets.top + 6 * density
            return
        }
        dock.post {
            val root = findViewById<View>(R.id.root)
            val dockTop = IntArray(2).also(dock::getLocationInWindow)[1]
            v.translationY = -(root.height - dockTop + 20 * density)
        }
    }

    private fun showEditDone() {
        val v = editDone ?: TextView(this).apply {
            setText(R.string.note_done)
            setTextColor(getColor(R.color.white))
            textSize = 16f
            typeface = resources.getFont(R.font.inter_medium)
            gravity = Gravity.CENTER
            val padH = (26 * resources.displayMetrics.density).toInt()
            setPadding(padH, 0, padH, 0)
            background = GlassDrawable.light(this@MainActivity, 22f)
            setOnClickListener { setEditMode(false) }
            this@MainActivity.findViewById<FrameLayout>(R.id.root).addView(
                this,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (44 * resources.displayMetrics.density).toInt())
                    .apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL },
            )
            editDone = this
        }
        placeEditDone(v)
        v.visibility = View.VISIBLE
        v.alpha = 0f
        v.animate().alpha(1f).setDuration(180).start()
    }

    /**
     * Drop of an app onto another cell: two apps become a folder, an app onto a folder joins it.
     * Dropping an app onto a folder that already holds it changes nothing, the dragged cell stays.
     */
    private fun mergeHomeItems(from: Int, to: Int) {
        val items = homeAdapter.items.toMutableList()
        val src = items.getOrNull(from) as? HomeItem.App ?: return
        when (val target = items.getOrNull(to)) {
            is HomeItem.App -> items[to] = HomeItem.Folder(
                System.currentTimeMillis(), getString(R.string.folder_default), mutableListOf(target.pkg, src.pkg),
            )
            is HomeItem.Folder -> if (src.pkg in target.apps) return else target.apps += src.pkg
            null -> return
        }
        items.removeAt(from)
        Haptics.longPress(this)
        commitHome(items)
    }

    /** An app dragged out of an open folder. The folder itself stays until the drop succeeds. */
    private fun beginFolderDrag(folder: HomeItem.Folder, info: AppInfo, icon: View, x: Float, y: Float) {
        val iv = icon as? ImageView ?: return
        if (dockDrag.active || dockDrag.busy) return
        menu.dismiss(animate = false)
        if (!editMode) setEditMode(true)
        dragFolder = folder
        dragFolderApp = info.pkg
        folders?.hideForDrag()
        dockDrag.startExternal(
            DockDragController.Cell(info.pkg, false, iv, iv, null, external = true, fromFolder = folder.id),
            x, y,
        )
    }

    private fun cancelFolderDrag() {
        val folder = dragFolder ?: return
        dragFolder = null
        dragFolderApp = null
        folders?.restoreAfterDrag(folder, editMode)
    }

    /** Removes [pkg] from the folder it was dragged out of. A folder left with one app becomes that app. */
    private fun leaveFolder(pkg: String, folderId: Long, pinned: Boolean) {
        val folder = dragFolder?.takeIf { it.id == folderId } ?: homeAdapter.items.filterIsInstance<HomeItem.Folder>().find { it.id == folderId }
        dragFolder = null
        dragFolderApp = null
        if (folder != null) folder.apps.remove(pkg)
        commitHome(homeAdapter.items.toList())
        if (pinned) commitDock(visiblePinned() - pkg) else bindDock()
    }

    /**
     * Drop onto a folder or onto another app. The dragged app leaves its previous home cell or folder,
     * so it still lives in one place. A full screen accepts this: the cell count does not grow.
     */
    private fun mergeExternal(pkg: String, index: Int, fromFolder: Long, pinned: Boolean) {
        val items = homeAdapter.items.toMutableList()
        val target = items.getOrNull(index) ?: return cancelFolderDrag()
        if (fromFolder != 0L) {
            items.filterIsInstance<HomeItem.Folder>().find { it.id == fromFolder }?.apps?.remove(pkg)
        } else {
            val at = items.indexOfFirst { it is HomeItem.App && it.pkg == pkg }
            if (at >= 0) items.removeAt(at)
            items.filterIsInstance<HomeItem.Folder>().forEach { if (pkg in it.apps && it !== target) it.apps.remove(pkg) }
        }
        val liveTarget = items.firstOrNull { it === target } ?: target
        val targetIndex = items.indexOf(liveTarget)
        if (targetIndex < 0) return cancelFolderDrag()
        when (liveTarget) {
            is HomeItem.App -> if (liveTarget.pkg != pkg) {
                items[targetIndex] = HomeItem.Folder(
                    System.currentTimeMillis(), getString(R.string.folder_default), mutableListOf(liveTarget.pkg, pkg),
                )
            }
            is HomeItem.Folder -> if (pkg !in liveTarget.apps) liveTarget.apps += pkg
        }
        dragFolder = null
        dragFolderApp = null
        Haptics.longPress(this)
        commitHome(items)
        if (pinned) commitDock(visiblePinned() - pkg) else bindDock()
    }

    /** Free home cells; a folder being emptied keeps its own cell, so only the extra apps need room. */
    private fun homeRoom() = LayoutPrefs.HOME_MAX - homeAdapter.items.size

    /**
     * Puts a folder's apps back on the home screen in its place. If they don't all fit into
     * [LayoutPrefs.HOME_MAX], as many as fit come out and the rest stays in the folder.
     */
    private fun dissolveFolder(folder: HomeItem.Folder) {
        val items = homeAdapter.items.toMutableList()
        val at = items.indexOf(folder)
        if (at < 0) return
        val room = homeRoom()
        if (folder.apps.size - 1 <= room) {
            items.removeAt(at)
            items.addAll(at, folder.apps.map { HomeItem.App(it) })
        } else {
            val out = folder.apps.take(room)
            folder.apps.removeAll(out)
            items.addAll(at, out.map { HomeItem.App(it) })
            toast(getString(R.string.folder_partly_dissolved, folder.apps.size, folder.title))
        }
        commitHome(items)
    }

    /** Takes an app out of a folder: next to the folder when the home screen has room, otherwise only into the library. */
    private fun removeFromFolder(folder: HomeItem.Folder, info: AppInfo) {
        if (!folder.apps.remove(info.pkg)) return
        val items = homeAdapter.items.toMutableList()
        if (homeRoom() > 0) {
            items.add(items.indexOf(folder) + 1, HomeItem.App(info.pkg))
        } else {
            toast(getString(R.string.folder_app_to_library))
        }
        commitHome(items)
        folders?.refresh()
    }

    private fun openFolder(folder: HomeItem.Folder) {
        menu.dismiss(animate = false)
        val f = folders ?: FolderController(
            this, inflateStub(R.id.folder_stub), app.icons, { byPkg[it] }, { visibleApps() },
            dockTop = { IntArray(2).also(dock::getLocationInWindow)[1] },
            callbacks = object : FolderController.Callbacks {
                override fun onFolderLaunch(info: AppInfo, from: View) = launch(info, from)
                override fun onFolderAppLongPress(folder: HomeItem.Folder, info: AppInfo, anchor: View) =
                    showFolderAppMenu(folder, info, anchor)
                override fun onFolderAppEdit() {
                    longPressInGesture = true
                    setEditMode(true)
                }
                override fun onFolderAppRemove(folder: HomeItem.Folder, info: AppInfo) {
                    Haptics.tick(this@MainActivity)
                    removeFromFolder(folder, info)
                }
                override fun onFolderChanged(folder: HomeItem.Folder) = onFolderEdited(folder)
                override fun onFolderEditExit() {
                    if (editMode) setEditMode(false)
                }
                override fun onFolderAppDragOut(folder: HomeItem.Folder, info: AppInfo, icon: View, x: Float, y: Float) {
                    beginFolderDrag(folder, info, icon, x, y)
                }
            },
            layer = dragLayer,
        ).also { folders = it }
        f.badges = badgeCounts
        f.open(folder, editMode)
    }

    /** An app lives in one place on the home screen: adding it to a folder removes its other copies. */
    private fun onFolderEdited(folder: HomeItem.Folder) {
        if (homeAdapter.items.none { it === folder }) return
        val items = homeAdapter.items.mapNotNull { item ->
            when {
                item === folder -> item
                item is HomeItem.App && item.pkg in folder.apps -> null
                item is HomeItem.Folder -> item.apply { apps.removeAll(folder.apps) }
                else -> item
            }
        }
        commitHome(items)
        folders?.refresh()
    }

    private fun showFolderMenu(folder: HomeItem.Folder, anchor: View) = menu.show(
        anchor,
        listOf(
            GlassMenu.Item(R.string.menu_folder_rename, R.drawable.ic_menu_rename) {
                openFolder(folder)
                folders?.editTitle()
            },
            GlassMenu.Item(R.string.menu_edit_home, R.drawable.ic_menu_edit) { setEditMode(true) },
            GlassMenu.Item(R.string.menu_folder_dissolve, R.drawable.ic_menu_remove, destructive = true) { dissolveFolder(folder) },
        ),
        insets.top, insets.bottom,
    )

    private fun showFolderAppMenu(folder: HomeItem.Folder, info: AppInfo, anchor: View) = menu.show(
        anchor,
        listOf(
            GlassMenu.Item(R.string.menu_folder_remove, R.drawable.ic_menu_remove, destructive = true) { removeFromFolder(folder, info) },
            GlassMenu.Item(R.string.menu_about, R.drawable.ic_menu_info) { openAppDetails(info.pkg) },
        ),
        insets.top, insets.bottom,
        side = true,
    )

    // ---------- PadOS settings ----------

    private fun openSettings() = openSheet(GlassSheet.SETTINGS)

    /**
     * Shows one compact sheet, replacing whichever is open. Sheets are inflated on each open and removed
     * on close; kept around they would hold their rows and icons.
     */
    private fun openSheet(kind: String, animate: Boolean = true, scrollTo: Int = 0) {
        if (isDestroyed) return
        menu.dismiss(animate = false)
        closeControlCenter(animate = false)
        closeLibrary(animate = false)
        weatherSheet?.close(animate = false)
        sheet?.close(animate = false)
        val root = findViewById<FrameLayout>(R.id.root)
        val layout = when (kind) {
            GlassSheet.APPEARANCE -> R.layout.appearance_sheet
            GlassSheet.CLOCK -> R.layout.clock_sheet
            GlassSheet.HIDDEN -> R.layout.hidden_sheet
            GlassSheet.LOCK_LEFT, GlassSheet.LOCK_RIGHT -> R.layout.lock_pick_sheet
            GlassSheet.STANDBY -> R.layout.standby_sheet
            else -> R.layout.settings_overlay
        }
        val view = layoutInflater.inflate(layout, root, false)
        root.addView(view)
        applyInsets(view)
        val onClosed = {
            root.removeView(view)
            if (sheetView === view) {
                sheetView = null
                sheet = null
                sheetKind = null
            }
            scheduleRenderTrim()
        }
        val prefs = app.layoutPrefs
        val s = when (kind) {
            GlassSheet.APPEARANCE ->
                AppearanceSheet(this, view, prefs, app.icons, { byPkg[it] }, app::systemThumb, sheetHost, onClosed)
            GlassSheet.CLOCK -> ClockSheet(this, view, prefs, sheetHost, onClosed)
            GlassSheet.HIDDEN -> HiddenSheet(this, view, prefs, app.icons, { apps }, sheetHost, onClosed)
            GlassSheet.LOCK_LEFT -> LockPickSheet(this, view, prefs, app.icons, true, { apps }, onClosed)
            GlassSheet.LOCK_RIGHT -> LockPickSheet(this, view, prefs, app.icons, false, { apps }, onClosed)
            GlassSheet.STANDBY -> StandBySheet(this, view, prefs, onClosed)
            else -> SettingsController(this, view, prefs, sheetHost, onClosed)
        }
        sheet = s
        sheetView = view
        sheetKind = kind
        s.open(animate, scrollTo)
    }

    private val sheetHost = object : SheetHost {
        private val prefs get() = app.layoutPrefs

        override fun onLabelsChanged(show: Boolean) {
            prefs.showLabels = show
            homeAdapter.showLabels = show
        }
        override fun onRecentsChanged(show: Boolean) {
            prefs.dockRecents = show
            updateRecents()
        }
        override fun onBadgesChanged(show: Boolean) {
            prefs.notifBadges = show
            applyBadges()
        }
        override fun onEditHome() = setEditMode(true)
        override fun onGlassChanged(level: Int) {
            prefs.glassLevel = level
            GlassDrawable.level = level
            invalidateGlass()
        }
        override fun onAccentChanged(index: Int) {
            prefs.accent = index
            blendAccent(index)
        }
        override fun onClockStyleChanged(style: Int) {
            prefs.clockStyle = style
            ClockStyle.apply(clock, style)
        }
        override fun onIconStyleChanged(style: Int) {
            prefs.iconStyle = style
            app.icons.style = style
            refreshIcons()
        }
        override fun onGreetingChanged() = updateTimeOfDay()
        override fun onWarmToneChanged(on: Boolean) {
            prefs.warmTone = on
            updateTimeOfDay()
        }
        override fun onWallpaperChanged(id: String) {
            prefs.wallpaper = id
            applyWallpaperMode()
            app.loadBackdrop()
            centerWallpaper()
        }
        override fun onHiddenChanged() {
            if (library != null) filterLibrary(librarySearch?.text?.toString().orEmpty())
        }
        override fun onResetLayout() {
            prefs.resetLayout()
            bindHome()
        }
        override fun openSheet(kind: String) = this@MainActivity.openSheet(kind)
    }

    /** The old accent blends into the new one over 200 ms on everything that shows it; no re-create. */
    private fun blendAccent(index: Int) {
        val fromColor = Accent.color
        val fromLink = Accent.link
        accentAnim?.cancel()
        Accent.index = index
        val toColor = Accent.color
        val toLink = Accent.link
        val argb = ArgbEvaluator()
        accentAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 200
            interpolator = decelerate
            addUpdateListener { a ->
                val f = a.animatedFraction
                Accent.blend = (argb.evaluate(f, fromColor, toColor) as Int) to (argb.evaluate(f, fromLink, toLink) as Int)
                applyAccent(final = false)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    Accent.blend = null
                    if (accentAnim === animation) accentAnim = null
                    applyAccent(final = true)
                }
            })
            start()
        }
    }

    /** Per frame: calendar today, «Готово» fills and links, the open sheet. At the end: carets and tinted icons. */
    private fun applyAccent(final: Boolean) {
        if (isDestroyed) return
        monthView.invalidate()
        Accent.fill(findViewById(R.id.note_done))
        sheet?.refreshAccent()
        if (!final) return
        listOfNotNull(noteInput, searchInput, librarySearch).forEach(Accent::input)
        folders?.refreshAccent()
        app.icons.tintColor = Accent.color
        if (app.icons.style == IconCache.STYLE_TINTED) refreshIcons()
    }

    /** Icon style or tint changed: every icon on screen crossfades in place; hidden lists rebind on their own. */
    @android.annotation.SuppressLint("NotifyDataSetChanged")
    private fun refreshIcons() {
        val byKey = apps.associateBy { it.component.flattenToShortString() }
        app.icons.refreshShown(window.decorView) { byKey[it] }
        if (libraryOpen.not()) libraryAdapter?.notifyDataSetChanged()
        if (searchOpen.not()) searchAdapter?.notifyDataSetChanged()
    }

    // ---------- weather forecast ----------

    /** Inflated on each open and dropped on close, like the settings. */
    private fun openWeather() {
        menu.dismiss(animate = false)
        if (weatherOpen || editMode) return
        val root = findViewById<FrameLayout>(R.id.root)
        val view = layoutInflater.inflate(R.layout.weather_sheet, root, false)
        root.addView(view)
        applyInsets(view)
        weatherView = view
        weatherSheet = WeatherSheet(this, view, app.weather, onUpdated = ::showWeather) {
            if (weatherView === view) {
                root.removeView(view)
                weatherView = null
                weatherSheet = null
            }
            scheduleRenderTrim()
        }.also { it.open() }
    }

    /**
     * After an overlay closes or home comes back from another app, hwui keeps every icon it uploaded as a texture (~25 MB of
     * GL memory on this tablet). A moderate trim, as the system sends when an app goes to the background,
     * flushes those caches; the visible home screen just re-uploads the few icons it shows.
     */
    private fun scheduleRenderTrim() {
        main.removeCallbacks(renderTrim)
        main.postDelayed(renderTrim, RENDER_TRIM_DELAY_MS)
    }

    private val renderTrim = Runnable {
        if (isDestroyed || anyOverlayOpen || menu.isOpen || !resumed) return@Runnable
        trimRender(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        window.decorView.invalidate()
    }

    /**
     * Another app has covered home for [FULL_TRIM_DELAY_MS]: the GL context goes too, and with it the memory the
     * driver keeps after its peak. The system never asks for this itself, the notification listener keeps the
     * process at foreground level. Not done with the screen off, so an unlock never has to rebuild the context.
     */
    private val fullTrim = Runnable {
        if (!isDestroyed && otherAppInFront()) trimRender(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
    }

    private fun trimRender(level: Int) {
        try {
            val global = Class.forName("android.view.WindowManagerGlobal")
            val instance = global.getMethod("getInstance").invoke(null)
            global.getMethod("trimMemory", Int::class.javaPrimitiveType).invoke(instance, level)
        } catch (_: Throwable) {
            // Hidden API; without it the caches just stay until the system trims them.
        }
    }

    /** Apps for «Все приложения» and folder pickers: everything except what the user hid. */
    private fun visibleApps(): List<AppInfo> {
        val hidden = app.layoutPrefs.hidden
        return apps.filter { it.pkg !in hidden }
    }

    /** Pinned dock apps that are installed, in dock order (what the dock shows). */
    private fun visiblePinned() = app.layoutPrefs.dock.filter { byPkg.containsKey(it) }

    /** Saves a new pinned order (uninstalled pins keep their place at the end) and rebuilds the dock. */
    private fun commitDock(pinned: List<String>) {
        app.layoutPrefs.dock = pinned + app.layoutPrefs.dock.filter { !byPkg.containsKey(it) }
        bindDock()
        updateRecents()
    }

    private val dockHost = object : DockDragController.Host {
        override fun visiblePinned() = this@MainActivity.visiblePinned()
        override fun homeHas(pkg: String) = homeContains(pkg)
        override fun homeFull() = homeAdapter.items.size >= LayoutPrefs.HOME_MAX
        override fun commitDock(pinned: List<String>) = this@MainActivity.commitDock(pinned)
        override fun saveHome() {
            app.layoutPrefs.home = homeAdapter.items.toList()
        }
        override fun rebuildDock() = bindDock()
        override fun showOrigin() = this@MainActivity.showOrigin()
        override fun mergeDrop(pkg: String, index: Int, fromFolder: Long, pinned: Boolean) =
            mergeExternal(pkg, index, fromFolder, pinned)
        override fun leftFolder(pkg: String, folderId: Long, pinned: Boolean) = leaveFolder(pkg, folderId, pinned)
        override fun folderDragCancelled() = cancelFolderDrag()
    }

    private fun startDockDrag(cell: DockDragController.Cell, x: Float, y: Float) {
        longPressInGesture = true
        menu.dismiss(animate = false)
        dockDrag.start(cell, x, y)
    }

    /** Edit mode in the dock: pinned icons get «−», every app icon wiggles like the grid. */
    private fun applyDockEdit() = dockCells.forEachIndexed { i, c ->
        c.minus?.visibility = if (editMode) View.VISIBLE else View.GONE
        if (editMode) {
            if (c.wiggle == null) {
                c.wiggle = ObjectAnimator.ofFloat(c.box, View.ROTATION, -HomeAdapter.WIGGLE_DEG, HomeAdapter.WIGGLE_DEG).apply {
                    duration = 118L + (i % 3) * 14L
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    startDelay = ((i + 2) % 4) * 30L
                    start()
                }
            }
        } else {
            stopDockWiggle(c)
        }
    }

    private fun stopDockWiggle(c: DockDragController.Cell) {
        c.wiggle?.cancel()
        c.wiggle = null
        c.box.rotation = 0f
    }

    private fun bindDock() {
        if (dockDrag.busy) {
            dockRebindPending = true
            return
        }
        dockRebindPending = false
        dockCells.forEach(::stopDockWiggle)
        dockCells.clear()
        dock.removeAllViews()
        dockBadges.clear()
        val baseSize = resources.getDimensionPixelSize(R.dimen.dock_icon)
        val gap = resources.getDimensionPixelSize(R.dimen.dock_gap)
        val density = resources.displayMetrics.density
        val pinnedList = app.layoutPrefs.dock.mapNotNull { byPkg[it] }
        val recentList = recentPkgs.filter { it !in app.layoutPrefs.dock }.mapNotNull { byPkg[it] }
        val size = if (resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
            val cells = pinnedList.size + recentList.size + 1
            val divs = (if (pinnedList.isNotEmpty() && recentList.isNotEmpty()) 1 else 0) +
                (if (pinnedList.isNotEmpty() || recentList.isNotEmpty()) 1 else 0)
            val pad = resources.getDimensionPixelSize(R.dimen.dock_padding)
            val divW = resources.getDimensionPixelSize(R.dimen.divider)
            val avail = resources.displayMetrics.widthPixels - 2 * pad - (16 * density).toInt()
            val fixed = divs * (divW + 2 * gap) + cells * gap
            minOf(baseSize, ((avail - fixed) / cells).coerceAtLeast((48 * density).toInt()))
        } else {
            baseSize
        }
        dockDrag.setCellSize(size)

        // The badge hangs past the cell's top-right corner: neither the cell nor the dock may clip it.
        fun cell(): FrameLayout = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginStart = gap / 2
                marginEnd = gap / 2
            }
            clipChildren = false
            clipToPadding = false
        }

        fun appCell(info: AppInfo, pinned: Boolean) {
            val iv = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = info.label
            }
            val box = cell()
            box.addView(iv, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            // «−» unpins only: the app stays in «Все приложения» and wherever it is on the home screen.
            val minus = if (!pinned) null else ImageView(this).apply {
                setImageResource(R.drawable.ic_badge_remove)
                contentDescription = getString(R.string.menu_dock_remove)
                visibility = View.GONE
                setOnClickListener {
                    Haptics.tick(this@MainActivity)
                    commitDock(visiblePinned() - info.pkg)
                }
            }
            val c = DockDragController.Cell(info.pkg, pinned, box, iv, minus)
            box.tag = c
            box.setOnClickListener { if (!editMode) launch(info, iv) }

            var downX = 0f
            var downY = 0f
            var lastX = 0f
            var lastY = 0f
            // In edit mode a short still hold picks the icon up, as in the grid.
            val pickup = Runnable {
                if (editMode && !dockDrag.active) {
                    Haptics.longPress(this)
                    startDockDrag(c, lastX, lastY)
                }
            }
            val press = TwoPhasePress(
                box,
                onMenu = {
                    PressSpring.release(iv)
                    showMenu(info, iv, MENU_FROM_DOCK)
                },
                onEdit = { moved ->
                    longPressInGesture = true
                    if (!editMode) setEditMode(true)
                    if (moved) startDockDrag(c, lastX, lastY)
                },
            )
            PressSpring.attach(box, iv, onTouch = { e ->
                if (dockDrag.active) {
                    true
                } else {
                    lastX = e.rawX
                    lastY = e.rawY
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = e.rawX
                            downY = e.rawY
                            box.removeCallbacks(pickup)
                            if (editMode) box.postDelayed(pickup, HomeAdapter.EDIT_PICKUP_MS) else press.down(e)
                            false
                        }
                        MotionEvent.ACTION_MOVE -> when {
                            press.phase == TwoPhasePress.MENU -> press.handle(e)
                            editMode && hypot(e.rawX - downX, e.rawY - downY) > touchSlop -> {
                                box.removeCallbacks(pickup)
                                startDockDrag(c, e.rawX, e.rawY)
                                true
                            }
                            else -> press.handle(e)
                        }
                        else -> {
                            box.removeCallbacks(pickup)
                            press.handle(e)
                        }
                    }
                }
            })
            app.icons.load(info, iv)
            val badge = layoutInflater.inflate(R.layout.notif_badge, box, false) as TextView
            box.addView(badge)
            Badges.bind(badge, badgeCounts[info.pkg] ?: 0, hidden = editMode)
            dockBadges += info.pkg to badge
            if (minus != null) {
                val m = (24 * density).toInt()
                box.addView(minus, FrameLayout.LayoutParams(m, m).apply {
                    marginStart = -(4 * density).toInt()
                    topMargin = -(4 * density).toInt()
                })
            }
            dockCells += c
            dock.addView(box)
        }

        fun divider() = dock.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(resources.getDimensionPixelSize(R.dimen.divider), size * 2 / 3).apply {
                marginStart = gap
                marginEnd = gap
            }
            setBackgroundColor(getColor(R.color.divider))
        })

        val pinned = app.layoutPrefs.dock
        pinned.mapNotNull { byPkg[it] }.forEach { appCell(it, pinned = true) }
        val recent = recentPkgs.filter { it !in pinned }.mapNotNull { byPkg[it] }
        if (recent.isNotEmpty()) {
            if (dock.childCount > 0) divider()
            recent.forEach { appCell(it, pinned = false) }
        }
        if (dock.childCount > 0) divider()

        // The tile keeps the same inset as icon bitmaps (shadow margin) so it lines up with them.
        val shadow = resources.getDimensionPixelSize(R.dimen.icon_shadow)
        val tile = ImageView(this).apply {
            setBackgroundResource(R.drawable.all_apps_tile)
            setImageResource(R.drawable.ic_grid)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = getString(R.string.all_apps)
        }
        val box = cell()
        box.addView(tile, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
            setMargins(shadow, shadow, shadow, shadow)
        })
        box.setOnClickListener { openLibrary() }
        PressSpring.attach(box, tile)
        dock.addView(box)
        applyDockEdit()
    }

    /**
     * Refreshes the dock's «Недавние»: two in landscape, one in portrait (the dock has to fit 800 px).
     * The dock is rebuilt only when the list actually changed.
     */
    private fun updateRecents() {
        if (!app.layoutPrefs.dockRecents) {
            if (recentPkgs.isNotEmpty()) {
                recentPkgs = emptyList()
                bindDock()
            }
            return
        }
        val known = byPkg
        if (known.isEmpty()) return
        val pinned = app.layoutPrefs.dock.toSet()
        app.io.execute {
            val found = app.recents.query(RECENTS_LANDSCAPE, pinned) { it in known }
            main.post {
                app.recentList = found
                val list = found.take(recentCount())
                if (isDestroyed || list == recentPkgs || !app.layoutPrefs.dockRecents) return@post
                recentPkgs = list
                bindDock()
            }
        }
    }

    private fun recentCount() =
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) RECENTS_LANDSCAPE else 1

    private fun launch(info: AppInfo, from: View) {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(info.component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val options = ActivityOptions.makeClipRevealAnimation(from, 0, 0, from.width, from.height).toBundle()
        try {
            startActivity(intent, options)
            returningFromApp = true
            app.io.execute { app.recents.noteLaunch(info.pkg) }
            main.postDelayed({
                closeSearch(animate = false)
                closeLibrary(animate = false)
            }, 300)
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.launch_failed, info.label), Toast.LENGTH_SHORT).show()
        }
    }

    /** Soft scale + fade for home icons when the user comes back from an app; an unlock shows them as they were. */
    private fun flyInIcons() {
        val views = (0 until favList.childCount).map { favList.getChildAt(it) } +
            (0 until dock.childCount).map { dock.getChildAt(it) }
        views.forEachIndexed { i, v ->
            v.animate().cancel()
            v.alpha = 0f
            v.scaleX = 0.92f
            v.scaleY = 0.92f
            v.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setStartDelay(i * 12L).setDuration(220).setInterpolator(decelerate).start()
        }
    }

    // ---------- long-press menu ----------

    /**
     * Home grid: exactly «Изменить главный экран», «Убрать с экрана», «О приложении».
     * Dock: dock remove (or add, for a recent), «Изменить главный экран», «О приложении».
     * App Library and search keep the full set: dock, home screen and «О приложении».
     */
    private fun showMenu(info: AppInfo, anchor: View, from: Int = MENU_FROM_LIBRARY) {
        longPressInGesture = true
        val prefs = app.layoutPrefs
        val dockList = prefs.dock
        val editHome = GlassMenu.Item(R.string.menu_edit_home, R.drawable.ic_menu_edit) { setEditMode(true) }
        val about = GlassMenu.Item(R.string.menu_about, R.drawable.ic_menu_info) { openAppDetails(info.pkg) }
        val dockItem = if (info.pkg in dockList) {
            GlassMenu.Item(R.string.menu_dock_remove, R.drawable.ic_menu_dock) { prefs.dock = dockList - info.pkg; bindDock() }
        } else {
            GlassMenu.Item(R.string.menu_dock_add, R.drawable.ic_menu_dock, enabled = visiblePinned().size < LayoutPrefs.DOCK_MAX) {
                prefs.dock = dockList + info.pkg
                bindDock()
            }
        }
        val removeHome = GlassMenu.Item(R.string.menu_home_remove, R.drawable.ic_menu_remove, destructive = true) {
            commitHome(homeAdapter.items.filterNot { it is HomeItem.App && it.pkg == info.pkg })
        }
        val items = when (from) {
            MENU_FROM_HOME -> listOf(editHome, removeHome, about)
            MENU_FROM_DOCK -> listOf(dockItem, editHome, about)
            else -> buildList {
                add(dockItem)
                if (homeAdapter.items.any { it is HomeItem.App && it.pkg == info.pkg }) {
                    add(removeHome)
                    add(editHome)
                } else if (!homeContains(info.pkg)) {
                    add(GlassMenu.Item(R.string.menu_home_add, R.drawable.ic_menu_add, enabled = homeAdapter.items.size < LayoutPrefs.HOME_MAX) {
                        commitHome(homeAdapter.items + HomeItem.App(info.pkg))
                    })
                }
                // Only the user's own installs can be removed from here; system apps get no such item.
                if (!isSystemApp(info.pkg)) {
                    add(GlassMenu.Item(R.string.menu_uninstall, R.drawable.ic_menu_trash, destructive = true) { uninstall(info.pkg) })
                }
                add(about)
            }
        }
        menu.show(anchor, items, insets.top, insets.bottom, center = from == MENU_FROM_DOCK)
    }

    private fun isSystemApp(pkg: String): Boolean = try {
        (packageManager.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM) != 0
    } catch (e: PackageManager.NameNotFoundException) {
        true
    }

    /** Hands removal to the system dialog (no permission of ours is needed on this API level); the package receiver refreshes the grid. */
    private fun uninstall(pkg: String) {
        try {
            startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")))
        } catch (e: ActivityNotFoundException) {
            toast(getString(R.string.uninstall_failed))
        }
    }

    private fun openAppDetails(pkg: String) = startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
    // ---------- info card (calendar / note) ----------

    private fun setCardMode(mode: String) {
        if (mode == app.layoutPrefs.cardMode) return
        app.layoutPrefs.cardMode = mode
        applyCardMode(mode, animate = true)
    }

    private fun applyCardMode(mode: String, animate: Boolean) {
        val isNote = mode == LayoutPrefs.MODE_NOTE
        val isTasks = mode == LayoutPrefs.MODE_TASKS
        val isCalendar = !isNote && !isTasks
        monthView.visibility = if (isCalendar) View.VISIBLE else View.GONE
        noteText.visibility = if (isNote) View.VISIBLE else View.GONE
        taskPanel.visibility = if (isTasks) View.VISIBLE else View.GONE
        tabCalendar.setTextColor(getColor(if (isCalendar) R.color.white else R.color.chip_dim))
        tabNote.setTextColor(getColor(if (isNote) R.color.white else R.color.chip_dim))
        tabTasks.setTextColor(getColor(if (isTasks) R.color.white else R.color.chip_dim))
        movePill(
            when {
                isNote -> tabNote
                isTasks -> tabTasks
                else -> tabCalendar
            },
            animate,
        )
        when {
            isNote -> noteText.text = app.layoutPrefs.note
            isTasks -> renderTasks()
            else -> monthView.invalidate()
        }
    }

    /**
     * Slides the selected-tab pill under [target]; tabs share the pill's parent origin.
     * The pill is sized from code: a match_parent View inside the wrap_content track would grow the whole card.
     */
    private fun movePill(target: View, animate: Boolean) {
        if (target.width == 0) {
            target.doOnLayout { movePill(target, animate = false) }
            return
        }
        pillAnimator?.cancel()
        val lp = segPill.layoutParams
        val endX = target.left.toFloat()
        val endW = target.width
        if (!animate || lp.width == 0) {
            segPill.translationX = endX
            lp.width = endW
            lp.height = target.height
            segPill.layoutParams = lp
            return
        }
        val startX = segPill.translationX
        val startW = lp.width
        pillAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                val f = it.animatedValue as Float
                segPill.translationX = startX + (endX - startX) * f
                lp.width = (startW + (endW - startW) * f).toInt()
                segPill.layoutParams = lp
            }
            start()
        }
    }

    private fun openNoteEditor() = openEditor(
        EditTarget.Note, getString(R.string.note_editor_title), app.layoutPrefs.note,
        LayoutPrefs.NOTE_MAX, multiline = true, clearLabel = null,
    )

    private fun openDayEditor(year: Int, month: Int, day: Int) {
        val key = DateNotes.key(year, month, day)
        openEditor(
            EditTarget.Day(key), dayTitle(year, month, day), app.dateNotes.get(key),
            DateNotes.MAX, multiline = true,
            clearLabel = if (app.dateNotes.has(key)) getString(R.string.note_clear) else null,
        )
    }

    private fun openTaskEditor(id: Long?) {
        val item = id?.let { wanted -> taskItems.firstOrNull { it.id == wanted } }
        openEditor(
            EditTarget.Task(item?.id),
            getString(if (item != null) R.string.tasks_title else R.string.tasks_new),
            item?.text.orEmpty(), Tasks.TEXT_MAX, multiline = false,
            clearLabel = if (item != null) getString(R.string.task_delete) else null,
        )
    }

    /** The one glass editor for notes, day notes and tasks; [clearLabel] shows the left button when set. */
    private fun openEditor(
        target: EditTarget,
        title: String,
        text: String,
        maxLength: Int,
        multiline: Boolean,
        clearLabel: String?,
    ) {
        editTarget = target
        noteEditorTitle.text = title
        noteInput.filters = arrayOf<InputFilter>(InputFilter.LengthFilter(maxLength))
        noteInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
            (if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
        noteInput.minLines = if (multiline) 4 else 1
        noteInput.maxLines = if (multiline) 6 else 1
        noteInput.setText(text)
        noteInput.setSelection(noteInput.text.length)
        noteClear.text = clearLabel.orEmpty()
        noteClear.visibility = if (clearLabel != null) View.VISIBLE else View.GONE
        noteEditor.alpha = 0f
        noteEditor.visibility = View.VISIBLE
        noteEditor.animate().alpha(1f).setDuration(150).start()
        noteInput.requestFocus()
        showKeyboard(noteInput)
    }

    /** Saves what the editor holds into its target: an empty text removes a day note or a task. */
    private fun closeNoteEditor() {
        if (!noteEditorOpen) return
        val text = noteInput.text.toString().trim()
        when (val target = editTarget) {
            EditTarget.Note -> app.layoutPrefs.note = text
            is EditTarget.Day -> {
                app.dateNotes.set(target.key, text)
                monthView.invalidate()
            }
            is EditTarget.Task -> commitTask(target.id, text)
            null -> Unit
        }
        editTarget = null
        hideKeyboard(noteInput)
        noteEditor.visibility = View.GONE
        when (app.layoutPrefs.cardMode) {
            LayoutPrefs.MODE_NOTE -> noteText.text = app.layoutPrefs.note
            LayoutPrefs.MODE_TASKS -> renderTasks()
            else -> Unit
        }
    }

    private fun dayTitle(year: Int, month: Int, day: Int): String {
        val pattern = if (year == Calendar.getInstance(ru).get(Calendar.YEAR)) "d MMMM" else "d MMMM yyyy"
        val date = Calendar.getInstance(ru).apply {
            clear()
            set(year, month - 1, day)
        }
        return SimpleDateFormat(pattern, ru).format(date.time)
    }

    // ---------- «Дела» checklist ----------

    private fun commitTask(id: Long?, text: String) {
        if (id == null) {
            if (text.isEmpty() || taskItems.size >= Tasks.MAX_ITEMS) return
            taskItems.add(TaskItem(System.currentTimeMillis(), text, false))
        } else {
            val idx = taskItems.indexOfFirst { it.id == id }
            if (idx < 0) return
            if (text.isEmpty()) taskItems.removeAt(idx) else taskItems[idx] = taskItems[idx].copy(text = text)
        }
        app.tasks.save(taskItems)
    }

    private fun toggleTask(id: Long) {
        val idx = taskItems.indexOfFirst { it.id == id }
        if (idx < 0) return
        taskItems[idx] = taskItems[idx].copy(done = !taskItems[idx].done)
        app.tasks.save(taskItems)
        Haptics.tick(this)
        renderTasks()
    }

    private fun clearDoneTasks() {
        if (taskItems.none { it.done }) return
        taskItems.removeAll { it.done }
        app.tasks.save(taskItems)
        renderTasks()
    }

    private fun renderTasks() {
        taskList.removeAllViews()
        taskItems.forEachIndexed { i, item ->
            if (i > 0) {
                taskList.addView(
                    View(this).apply { setBackgroundColor(getColor(R.color.divider_soft)) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dpPx(1f)).apply { marginStart = dpPx(40f) },
                )
            }
            taskList.addView(taskRow(item))
        }
        taskClear.visibility = if (taskItems.any { it.done }) View.VISIBLE else View.GONE
    }

    /** One checklist line: a 40 dp touch box with the circle, then the text (tap edits it). */
    private fun taskRow(item: TaskItem): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val box = FrameLayout(this).apply { setOnClickListener { toggleTask(item.id) } }
        val circle = View(this).apply {
            background = if (item.done) {
                Accent.oval()
            } else {
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setStroke(dpPx(1.7f), 0x8CFFFFFF.toInt())
                }
            }
        }
        box.addView(circle, FrameLayout.LayoutParams(dpPx(22f), dpPx(22f), Gravity.CENTER))
        if (item.done) {
            box.addView(
                ImageView(this).apply { setImageResource(R.drawable.ic_check_mark) },
                FrameLayout.LayoutParams(dpPx(22f), dpPx(22f), Gravity.CENTER),
            )
        }
        row.addView(box, LinearLayout.LayoutParams(dpPx(40f), dpPx(40f)))

        val text = TextView(this).apply {
            this.text = item.text
            typeface = resources.getFont(R.font.inter_regular)
            textSize = 16f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(if (item.done) 0x73FFFFFF else getColor(R.color.white))
            if (item.done) paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            setPadding(dpPx(6f), dpPx(8f), 0, dpPx(8f))
            setOnClickListener { if (!editMode) openTaskEditor(item.id) }
        }
        row.addView(text, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun dpPx(v: Float): Int = (v * resources.displayMetrics.density).toInt()

    // ---------- overlays: shared slide + fade ----------

    private fun showOverlay(v: View, fromDy: Float) {
        v.animate().cancel()
        v.visibility = View.VISIBLE
        v.alpha = 0f
        v.translationY = fromDy
        v.animate().alpha(1f).translationY(0f).setStartDelay(0).setDuration(170).setInterpolator(decelerate).start()
    }

    private fun hideOverlay(v: View, toDy: Float, animate: Boolean, onHidden: (() -> Unit)? = null) {
        v.animate().cancel()
        if (!animate) {
            v.visibility = View.GONE
            onHidden?.invoke()
            return
        }
        v.animate().alpha(0f).translationY(toDy).setStartDelay(0).setDuration(150).setInterpolator(accelerate)
            .withEndAction {
                v.visibility = View.GONE
                onHidden?.invoke()
            }.start()
    }

    private fun inflateStub(id: Int): View = findViewById<ViewStub>(id).inflate().also(::applyInsets)

    /** После первого inflate заглушка исчезает: повторно окно собирается из того же layout. */
    private fun inflateOverlay(stubId: Int, layoutId: Int): View {
        findViewById<ViewStub>(stubId)?.let { return it.inflate().also(::applyInsets) }
        val root = findViewById<ViewGroup>(R.id.root)
        return layoutInflater.inflate(layoutId, root, false).also {
            root.addView(it)
            applyInsets(it)
        }
    }

    // ---------- Control Center ----------

    private fun openControlCenter() {
        if (controlOpen) return
        menu.dismiss(animate = false)
        val v = controlView ?: inflateControlCenter().also { root ->
            root.setOnClickListener { closeControlCenter() }
            controlView = root
            control = ControlCenter(
                this, root, app.notify,
                onSettings = { openSettings() },
                onLeave = { main.postDelayed({ closeControlCenter(animate = false) }, 300) },
            )
        }
        control?.start()
        Haptics.tick(this)
        showOverlay(v, -resources.getDimension(R.dimen.overlay_slide))
    }

    private fun closeControlCenter(animate: Boolean = true) {
        val v = controlView ?: return
        if (v.visibility != View.VISIBLE) return
        control?.stop()
        hideOverlay(v, -resources.getDimension(R.dimen.overlay_slide), animate) { releaseControlCenter(v) }
        scheduleRenderTrim()
    }

    private fun inflateControlCenter(): View {
        if (findViewById<ViewStub>(R.id.cc_stub) != null) return inflateStub(R.id.cc_stub)
        val root = findViewById<FrameLayout>(R.id.root)
        return layoutInflater.inflate(R.layout.control_center, root, false).also {
            root.addView(it)
            applyInsets(it)
        }
    }

    /** Like the library: a closed panel leaves nothing behind; [ControlCenter.stop] has already dropped its listeners. */
    private fun releaseControlCenter(v: View) {
        if (controlView !== v || v.visibility == View.VISIBLE) return
        (v.parent as? ViewGroup)?.removeView(v)
        controlView = null
        control = null
    }

    // ---------- notifications: badges, pill, notification centre ----------

    private fun applyBadges() {
        badgeCounts = if (app.layoutPrefs.notifBadges) app.notify.counts else emptyMap()
        homeAdapter.badges = badgeCounts
        folders?.badges = badgeCounts
        bindDockBadges()
        updatePill()
    }

    private fun bindDockBadges() = dockBadges.forEach { (pkg, tv) -> Badges.bind(tv, badgeCounts[pkg] ?: 0, hidden = editMode) }

    private fun updatePill(animate: Boolean = true) {
        val total = if (app.layoutPrefs.notifBadges) app.notify.total else 0
        val show = total > 0 && !editMode
        if (total > 0) {
            notifPillCount.text = Badges.text(total)
            notifPill.contentDescription = getString(R.string.nc_pill, total)
        }
        if (show == pillShown) return
        pillShown = show
        notifPill.animate().cancel()
        if (show) {
            notifPill.visibility = View.VISIBLE
            notifPill.alpha = 0f
            notifPill.animate().alpha(1f).setDuration(200).setInterpolator(decelerate).start()
        } else if (!animate) {
            notifPill.visibility = View.GONE
        } else {
            notifPill.animate().alpha(0f).setDuration(150)
                .withEndAction { notifPill.visibility = View.GONE }.start()
        }
    }

    private fun placePill() {
        val lp = notifPill.layoutParams as FrameLayout.LayoutParams
        val top = insets.top + resources.getDimensionPixelSize(R.dimen.notif_pill_top)
        if (lp.topMargin == top) return
        lp.topMargin = top
        notifPill.layoutParams = lp
    }

    /** Inflated per open and removed on close, like the sheets: the card list holds icons and text. */
    private fun openNotifications() {
        if (ncOpen || isDestroyed) return
        menu.dismiss(animate = false)
        val root = findViewById<FrameLayout>(R.id.root)
        val v = layoutInflater.inflate(R.layout.notification_center, root, false)
        root.addView(v)
        applyInsets(v)
        ncView = v
        nc = NotificationCenter(
            this, v, app.notify, app.icons, { byPkg[it] }, ::openNotification, ::openSystemShade, ::coverHome,
        ) {
            root.removeView(v)
            if (ncView === v) {
                ncView = null
                nc = null
            }
            scheduleRenderTrim()
        }.also { it.open() }
        Haptics.tick(this)
    }

    /**
     * Over the wallpaper the glass of the notification centre is opaque: while it covers everything, the home screen
     * under it is not drawn. An empty clip changes neither the layout nor the visibility of the views.
     */
    private fun coverHome(on: Boolean) {
        covered.forEach { it.clipBounds = null }
        covered.clear()
        if (!on || Backdrop.current == null) return
        val root = findViewById<FrameLayout>(R.id.root)
        for (i in 0 until root.childCount) {
            val v = root.getChildAt(i)
            if (v === ncView) break
            v.clipBounds = Rect()
            covered += v
        }
    }

    private fun closeNotifications(animate: Boolean = true) = nc?.close(animate)

    private fun openNotification(item: NotifyHub.Item) {
        val opened = try {
            item.intent?.send()
            item.intent != null
        } catch (e: PendingIntent.CanceledException) {
            false
        }
        if (opened) {
            returningFromApp = true
        } else {
            val info = byPkg[item.pkg] ?: return
            launch(info, ncView ?: content)
        }
        if (item.autoCancel && item.clearable) app.notify.cancel(listOf(item.key))
        main.postDelayed({ closeNotifications(animate = false) }, 300)
    }

    // ---------- calendar ----------

    /** The day view of the system calendar, or any app that handles the calendar category. */
    private fun openCalendar() {
        val day = ContentUris.appendId(CalendarContract.CONTENT_URI.buildUpon().appendPath("time"), System.currentTimeMillis())
        val intents = listOf(
            Intent(Intent.ACTION_VIEW, day.build()),
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR),
        )
        val options = ActivityOptions.makeClipRevealAnimation(monthView, 0, 0, monthView.width, monthView.height).toBundle()
        for (intent in intents) {
            try {
                startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
                returningFromApp = true
                return
            } catch (_: ActivityNotFoundException) {
            }
        }
        toast(getString(R.string.calendar_missing))
    }

    // ---------- quick search ----------

    private fun openSearch() {
        if (searchOpen) return
        menu.dismiss(animate = false)
        val v = search ?: inflateSearch()
        searchInput?.setText("")
        filterSearch("")
        showOverlay(v, -resources.getDimension(R.dimen.overlay_slide))
        searchInput?.let {
            it.requestFocus()
            showKeyboard(it)
        }
    }

    private fun inflateSearch(): View {
        val root = inflateOverlay(R.id.search_stub, R.layout.search_overlay)
        root.setOnClickListener { closeSearch() }
        root.findViewById<View>(R.id.search_panel).apply {
            background = GlassDrawable.panel(this@MainActivity, 28f)
            GlassDrawable.clip(this, 28f)
        }
        val adapter = AppAdapter(
            app.icons, ::launch,
            onLongClick = { info, anchor -> showMenu(info, anchor) },
            onDragOut = { info, icon, x, y -> beginExternalDrag(root, info, icon, x, y) },
        )
        root.findViewById<RecyclerView>(R.id.search_results).apply {
            layoutManager = GridLayoutManager(this@MainActivity, resources.getInteger(R.integer.search_span))
            this.adapter = adapter
            itemAnimator = null
        }
        val input = root.findViewById<EditText>(R.id.search_input)
        Accent.input(input)
        input.doAfterTextChanged { filterSearch(it?.toString().orEmpty()) }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_SEARCH) {
                searchHits.firstOrNull()?.let { launch(it, input) }
                true
            } else {
                false
            }
        }
        search = root
        searchInput = input
        searchAdapter = adapter
        return root
    }

    private fun filterSearch(query: String) {
        val root = search ?: return
        val q = query.trim().lowercase(ru)
        searchHits = if (q.isEmpty()) emptyList() else apps.filter { it.label.lowercase(ru).contains(q) }.take(SEARCH_MAX)
        searchAdapter?.submit(searchHits)
        root.findViewById<View>(R.id.search_results).visibility = if (searchHits.isEmpty()) View.GONE else View.VISIBLE
        root.findViewById<View>(R.id.search_nothing).visibility =
            if (q.isNotEmpty() && searchHits.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun closeSearch(animate: Boolean = true) {
        val v = search ?: return
        if (dragOrigin === v && dockDrag.busy) return
        if (v.visibility != View.VISIBLE) {
            releaseSearch(v)
            return
        }
        searchInput?.let {
            hideKeyboard(it)
            it.clearFocus()
        }
        hideOverlay(v, -resources.getDimension(R.dimen.overlay_slide), animate) { releaseSearch(v) }
    }

    private fun releaseSearch(v: View) {
        if (search !== v || v.visibility == View.VISIBLE || dragOrigin === v) return
        v.findViewById<RecyclerView>(R.id.search_results)?.adapter = null
        (v.parent as? ViewGroup)?.removeView(v)
        search = null
        searchInput = null
        searchAdapter = null
        searchHits = emptyList()
        scheduleRenderTrim()
    }

    /**
     * Жест с библиотеки или поиска закончился. Если панель так и осталась скрытой, её окно снимается.
     * Если жест вернул панель на экран, она остаётся до обычного закрытия.
     */
    private val releaseHiddenOrigin = object : Runnable {
        override fun run() {
            if (dockDrag.busy) {
                main.postDelayed(this, 40)
                return
            }
            val origin = dragOrigin ?: return
            dragOrigin = null
            if (origin.visibility == View.VISIBLE) return
            when (origin) {
                library -> releaseLibrary(origin)
                search -> releaseSearch(origin)
            }
        }
    }

    // ---------- App Library ----------

    private fun openLibrary(
        animate: Boolean = true,
        category: String? = null,
        query: String = "",
    ) {
        if (libraryOpen) return
        menu.dismiss(animate = false)
        val lib = library ?: inflateLibrary()
        if (animate) {
            filterLibrary("")
            Haptics.tick(this)
            showOverlay(lib, resources.getDimension(R.dimen.library_slide))
            content.animate().alpha(0f).setDuration(170).withEndAction { content.visibility = View.INVISIBLE }.start()
        } else {
            val opened = category?.let { name -> AppCategory.entries.firstOrNull { it.name == name } }
            librarySearch?.setText(query)
            libraryPanel?.restore(opened, query)
            lib.animate().cancel()
            lib.visibility = View.VISIBLE
            lib.alpha = 1f
            lib.translationY = 0f
            content.animate().cancel()
            content.alpha = 0f
            content.visibility = View.INVISIBLE
        }
    }

    private fun inflateLibrary(): View {
        val lib = if (findViewById<ViewStub>(R.id.library_stub) != null) {
            inflateStub(R.id.library_stub)
        } else {
            val root = findViewById<FrameLayout>(R.id.root)
            layoutInflater.inflate(R.layout.layout_library, root, false).also {
                root.addView(it)
                applyInsets(it)
            }
        }
        lib.setOnClickListener { closeLibrary() }
        lib.findViewById<View>(R.id.library_panel).apply {
            background = GlassDrawable.light(this@MainActivity, 34f)
            GlassDrawable.clip(this, 34f)
        }
        lib.findViewById<View>(R.id.library_settings).setOnClickListener { openSettings() }

        val panel = LibraryController(
            lib, app.icons, ::visibleApps, { apps }, { app.layoutPrefs.launches },
            ::launch,
            { info, anchor -> showMenu(info, anchor) },
            { info, icon, x, y -> beginExternalDrag(lib, info, icon, x, y) },
        )
        libraryPanel = panel

        val input = lib.findViewById<EditText>(R.id.library_search)
        Accent.input(input)
        input.doAfterTextChanged { filterLibrary(it?.toString().orEmpty()) }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_GO) {
                filtered.firstOrNull()?.let { launch(it, input) }
                true
            } else {
                false
            }
        }

        library = lib
        librarySearch = input
        return lib
    }

    private fun filterLibrary(query: String) {
        libraryPanel?.filter(query)
        val q = query.trim().lowercase(ru)
        filtered = if (q.isEmpty()) visibleApps() else apps.filter { it.label.lowercase(ru).contains(q) || it.pkg.contains(q) }
    }

    /**
     * An icon lifted from «Все приложения» or search: the menu closes, the copy is lifted and the origin
     * collapses. The same touch goes on through [dockDrag] over home and dock.
     */
    private fun beginExternalDrag(origin: View, info: AppInfo, icon: View, x: Float, y: Float) {
        val iv = icon as? ImageView ?: return
        if (dockDrag.active || dockDrag.busy) return
        main.removeCallbacks(releaseHiddenOrigin)
        menu.dismiss(animate = false)
        // Edit mode comes on before the copy starts, so the dock and grid are rebuilt before the touch
        // needs their cell positions. It stays on after the drop, until «Готово».
        if (!editMode) setEditMode(true)
        PressSpring.release(iv)
        dragOrigin = origin
        if (origin === search) searchInput?.let { hideKeyboard(it); it.clearFocus() }
        dockDrag.startExternal(DockDragController.Cell(info.pkg, false, iv, iv, null, external = true), x, y)
        origin.animate().cancel()
        origin.animate().alpha(0f).translationY(resources.getDimension(R.dimen.library_slide))
            .setDuration(ORIGIN_COLLAPSE_MS).setInterpolator(accelerate)
            .withEndAction {
                origin.visibility = View.GONE
                origin.alpha = 1f
                origin.translationY = 0f
            }.start()
        if (origin === library) {
            content.animate().cancel()
            content.visibility = View.VISIBLE
            content.animate().alpha(1f).setDuration(ORIGIN_COLLAPSE_MS).start()
        }
    }

    /** A drag from the library ended outside every zone: the library (or search) comes back under the flying copy. */
    private fun showOrigin() {
        val origin = dragOrigin ?: return
        origin.animate().cancel()
        if (origin === library) {
            content.animate().cancel()
            content.animate().alpha(0f).setDuration(ORIGIN_COLLAPSE_MS).withEndAction { content.visibility = View.INVISIBLE }.start()
            showOverlay(origin, resources.getDimension(R.dimen.library_slide))
        } else {
            showOverlay(origin, -resources.getDimension(R.dimen.overlay_slide))
        }
    }

    private fun closeLibrary(animate: Boolean = true) {
        val lib = library ?: return
        if (dragOrigin === lib && dockDrag.busy) return
        if (lib.visibility != View.VISIBLE) {
            releaseLibrary(lib)
            return
        }
        librarySearch?.apply {
            hideKeyboard(this)
            setText("")
            clearFocus()
        }
        content.animate().cancel()
        content.visibility = View.VISIBLE
        hideOverlay(lib, resources.getDimension(R.dimen.library_slide), animate) { releaseLibrary(lib) }
        if (animate) content.animate().alpha(1f).setDuration(170).start() else content.alpha = 1f
        scheduleRenderTrim()
    }

    private fun releaseLibrary(lib: View) {
        if (library !== lib || lib.visibility == View.VISIBLE || dragOrigin === lib) return
        libraryPanel?.release()
        lib.findViewById<RecyclerView>(R.id.library_list)?.adapter = null
        (lib.parent as? ViewGroup)?.removeView(lib)
        library = null
        libraryAdapter = null
        libraryPanel = null
        librarySearch = null
        scheduleRenderTrim()
    }

    private fun updateHomeRowPadding() {
        if (resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT) return
        val h = favList.height
        val count = homeAdapter.itemCount
        if (h <= 0 || count <= 0) return
        val span = resources.getInteger(R.integer.fav_span)
        val rows = (count + span - 1) / span
        val density = resources.displayMetrics.density
        val defaultTop = resources.getDimensionPixelSize(R.dimen.home_item_vpad_top)
        val defaultBottom = resources.getDimensionPixelSize(R.dimen.home_item_vpad)
        val tile = resources.getDimensionPixelSize(R.dimen.home_icon_tile)
        val labelH = if (homeAdapter.showLabels) (20 * density).toInt() else 0
        val minPad = (3 * density).toInt()
        val maxPad = ((h / rows) - (tile + labelH)) / 2
        val top = minOf(defaultTop, maxPad).coerceAtLeast(minPad)
        val bottom = minOf(defaultBottom, maxPad).coerceAtLeast(minPad)
        if (homeAdapter.setVerticalPadding(top, bottom)) {
            for (i in 0 until favList.childCount) {
                val c = favList.getChildAt(i)
                c.setPadding(c.paddingLeft, top, c.paddingRight, bottom)
            }
            favList.requestLayout()
        }
    }

    // ---------- header widgets ----------

    private fun updateDate() {
        dateText.text = dateFormat.format(Date()).replaceFirstChar { it.titlecase(ru) }
    }

    private fun updateBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val pct = level * 100 / scale
        batteryText.text = getString(R.string.battery, pct)
        batteryGlyph.set(pct, charging)
        statusBattery.set(pct, charging)
    }

    @Suppress("DEPRECATION")
    private fun updateWifi() {
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val info = if (wm.isWifiEnabled) wm.connectionInfo else null
        val connected = info != null && info.networkId != -1
        statusWifi.set(if (connected) WifiManager.calculateSignalLevel(info!!.rssi, 4) else -1)
    }

    private fun refreshWeather(force: Boolean) {
        app.weather.refresh(force) { w ->
            if (isDestroyed) return@refresh
            if (w != null) showWeather(w) else if (force) toast(getString(R.string.weather_failed))
        }
    }

    private fun showWeather(w: Weather) {
        val (icon, text) = WeatherRepo.describe(w.code, w.isNightNow)
        if (weatherIcon.tag != icon) {
            weatherIcon.setImageResource(icon)
            weatherIcon.tag = icon
        }
        weatherText.text = getString(R.string.weather_line, WeatherRepo.formatTemp(w.temp), text)
    }

    // ---------- misc ----------

    private fun showKeyboard(v: View) =
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)

    private fun hideKeyboard(v: View) =
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private companion object {
        const val SEARCH_MAX = 12
        /** The origin panel collapses (and returns) in this time; the same as the menu's fade-out feel. */
        const val ORIGIN_COLLAPSE_MS = 180L
        const val STATE_SHEET = "sheet"
        const val STATE_SHEET_SCROLL = "sheet_scroll"
        const val STATE_EDIT = "edit_mode"
        const val STATE_LIBRARY = "library"
        const val STATE_LIBRARY_CATEGORY = "library_category"
        const val STATE_LIBRARY_QUERY = "library_query"
        const val RENDER_TRIM_DELAY_MS = 1500L
        const val FULL_TRIM_DELAY_MS = 30_000L
        const val RECENTS_LANDSCAPE = 2
        const val REIMMERSE_MS = 2800L
        const val REFOCUS_MS = 300L
        const val MENU_FROM_LIBRARY = 0
        const val MENU_FROM_HOME = 1
        const val MENU_FROM_DOCK = 2

        @Suppress("DEPRECATION")
        const val IMMERSIVE_FLAGS = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_IMMERSIVE
    }
}

/** What the shared note editor is writing to. */
private sealed class EditTarget {
    object Note : EditTarget()
    data class Day(val key: String) : EditTarget()
    data class Task(val id: Long?) : EditTarget()
}

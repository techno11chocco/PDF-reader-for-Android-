package com.example.pdfreader

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.os.Build
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.print.PrintManager
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

class MainActivity : AppCompatActivity(), EditorView.Listener {

    private lateinit var recycler: ZoomRecyclerView
    private lateinit var pageLabel: TextView
    private lateinit var emptyView: TextView
    private lateinit var layoutManager: LinearLayoutManager

    private lateinit var editorRoot: View
    private lateinit var editor: EditorView
    private lateinit var editorPageLabel: TextView
    private lateinit var toolBar: LinearLayout
    private lateinit var colorRow: LinearLayout
    private lateinit var toolbar: com.google.android.material.appbar.MaterialToolbar
    private lateinit var bottomNav: LinearLayout
    private lateinit var labelRoot: View
    private lateinit var labelRows: LinearLayout
    private lateinit var labelPreview: android.widget.ImageView
    private val toolButtons = HashMap<Tool, TextView>()
    private lateinit var moreButton: TextView
    private lateinit var btnDelete: View
    private lateinit var btnUndo: View
    private lateinit var searchBar: View
    private lateinit var searchInput: EditText
    private lateinit var searchCount: TextView
    private var searchActive = false
    private lateinit var thumbRoot: View
    private lateinit var thumbList: RecyclerView
    private var thumbAdapter: ThumbAdapter? = null
    private var thumbsOpen = false
    private var previewIndex = 0
    private var search: SearchState? = null
    private var pageTexts: List<PageText>? = null
    private var outline: List<OutlineEntry>? = null
    private var searchJob: kotlinx.coroutines.Job? = null
    private var labelFromEditor = false
    private var labelUseCrop = false
    private var labelPagesText = ""
    private var labelCopies = 1
    private var previewJob: kotlinx.coroutines.Job? = null
    private var markerColor = Color.rgb(255, 214, 0)
    private var penColor = Color.rgb(24, 95, 165)

    private var document: PdfDocument? = null
    private var currentUri: Uri? = null
    private var currentName: String = "document"
    private var session: EditSession? = null
    private var pdDoc: PDDocument? = null
    private var links: List<List<PdfLink>>? = null
    private val pdfExecutor = Executors.newSingleThreadExecutor()
    private val pdfDispatcher = pdfExecutor.asCoroutineDispatcher()
    private lateinit var cropRoot: View
    private lateinit var cropView: CropView
    private lateinit var cropPageLabel: TextView
    /** Выделенная для печати этикетки область: страница + прямоугольник в пунктах. */
    /** Области для печати этикеток: страница → рамка (одна на страницу). */
    private var labelAreas = java.util.TreeMap<Int, RectF>()
    private var cropDraft = java.util.TreeMap<Int, RectF>()
    private var lastCropRect: RectF? = null
    private lateinit var cropCount: TextView
    private var textColor = Color.BLACK
    private var lastTextSize = 12f
    private val prefs by lazy { getSharedPreferences("reader", MODE_PRIVATE) }

    private val pickPdf = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
            openPdf(uri, null)
        }
    }

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) insertImage(uri)
    }

    private val btPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) refreshLabelScreen() else toast(tr("Без доступа к Bluetooth печать на принтер этикеток невозможна", "Label printing needs Bluetooth access"))
    }

    private val saveAs = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) saveTo(uri)
    }

    // ------------------------------------------------------------------ жизненный цикл

    override fun onCreate(savedInstanceState: Bundle?) {
        applyThemePrefs()
        super.onCreate(savedInstanceState)
        Lang.update(this)
        PDFBoxResourceLoader.init(applicationContext)
        EditRenderer.init(this)
        setContentView(R.layout.activity_main)
        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        tintSystemBars()
        bottomNav = findViewById(R.id.bottom_nav)
        searchBar = findViewById(R.id.search_bar)
        thumbRoot = findViewById(R.id.thumb_root)
        thumbList = findViewById(R.id.thumb_list)
        thumbList.layoutManager = LinearLayoutManager(this)
        findViewById<View>(R.id.label_prev).setOnClickListener { previewIndex--; updateLabelPreview() }
        findViewById<View>(R.id.label_next).setOnClickListener { previewIndex++; updateLabelPreview() }
        searchInput = findViewById(R.id.search_input)
        searchCount = findViewById(R.id.search_count)
        findViewById<View>(R.id.search_close).setOnClickListener { closeSearch() }
        findViewById<View>(R.id.search_prev).setOnClickListener { stepSearch(-1) }
        findViewById<View>(R.id.search_next).setOnClickListener { stepSearch(+1) }
        searchInput.setOnEditorActionListener { _, _, _ -> runSearch(searchInput.text.toString()); true }
        colorRow = findViewById(R.id.color_row)
        labelRoot = findViewById(R.id.label_root)
        labelRows = findViewById(R.id.label_rows)
        labelPreview = findViewById(R.id.label_preview)
        findViewById<View>(R.id.label_back).setOnClickListener { closeLabelScreen() }
        findViewById<TextView>(R.id.label_title).text = tr("Печать штрихкодов", "Barcode printing")
        findViewById<TextView>(R.id.label_print).apply {
            text = tr("Печать", "Print")
            setOnClickListener { startLabelPrint() }
        }

        recycler = findViewById(R.id.recycler)
        pageLabel = findViewById(R.id.page_label)
        emptyView = findViewById(R.id.empty)
        editorRoot = findViewById(R.id.editor_root)
        editor = findViewById(R.id.editor)
        editorPageLabel = findViewById(R.id.editor_page)
        toolBar = findViewById(R.id.tool_bar)

        layoutManager = LinearLayoutManager(this)
        recycler.layoutManager = layoutManager
        recycler.setHasFixedSize(true)
        recycler.addItemDecoration(PageGap((8 * resources.displayMetrics.density).toInt()))
        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                updatePageLabel()
                syncThumbs()
            }
        })
        pageLabel.setOnClickListener { showGoToPage() }
        recycler.onTap = { x, y -> handleTap(x, y) }
        emptyView.setOnClickListener { pickPdf.launch(arrayOf("application/pdf")) }

        editor.listener = this
        findViewById<View>(R.id.editor_prev).setOnClickListener { showEditorPage(editor.page - 1) }
        findViewById<View>(R.id.editor_next).setOnClickListener { showEditorPage(editor.page + 1) }
        findViewById<View>(R.id.editor_done).setOnClickListener { exitEditor() }
        btnUndo = findViewById(R.id.editor_undo)
        btnDelete = findViewById(R.id.editor_delete)
        btnUndo.setOnClickListener {
            session?.undo(); editor.select(null); editor.invalidate(); updateEditorButtons()
        }
        btnDelete.setOnClickListener {
            val sel = editor.selected ?: return@setOnClickListener
            session?.remove(sel)
            editor.select(null)
            editor.invalidate()
            updateEditorButtons()
        }
        buildBottomNav()
        buildToolbar()

        cropRoot = findViewById(R.id.crop_root)
        cropView = findViewById(R.id.crop_view)
        cropPageLabel = findViewById(R.id.crop_page)
        cropCount = findViewById(R.id.crop_count)
        cropView.onChanged = { updateCropLabel() }
        findViewById<View>(R.id.crop_prev).setOnClickListener { showCropPage(cropView.page - 1) }
        findViewById<View>(R.id.crop_next).setOnClickListener { showCropPage(cropView.page + 1) }
        findViewById<View>(R.id.crop_cancel).setOnClickListener { closeCrop() }
        findViewById<View>(R.id.crop_whole).setOnClickListener { cropView.selectWholePage() }
        findViewById<View>(R.id.crop_aspect).setOnClickListener {
            val p = getSharedPreferences("label", MODE_PRIVATE)
            cropView.matchAspect(p.getInt("w", 100), p.getInt("h", 150))
        }
        findViewById<View>(R.id.crop_add).setOnClickListener { addCropArea(advance = true) }
        findViewById<View>(R.id.crop_remove).setOnClickListener {
            cropDraft.remove(cropView.page)
            cropView.saved = false
            updateCropLabel()
        }
        findViewById<View>(R.id.crop_all).setOnClickListener { applyCropToAllPages() }
        findViewById<View>(R.id.crop_done).setOnClickListener {
            addCropArea(advance = false)
            labelAreas = java.util.TreeMap(cropDraft)
            labelUseCrop = labelAreas.isNotEmpty()
            closeCrop()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    cropRoot.visibility == View.VISIBLE -> closeCrop()
                    labelRoot.visibility == View.VISIBLE -> closeLabelScreen()
                    editorRoot.visibility == View.VISIBLE -> exitEditor()
                    searchActive -> closeSearch()
                    thumbsOpen -> toggleThumbs()
                    session?.hasChanges == true -> confirmDiscard { finish() }
                    else -> finish()
                }
            }
        })

        val data = intent?.data
        when {
            intent?.action == Intent.ACTION_VIEW && data != null -> openPdf(data, null)
            else -> lastOpenedUri()?.let { openPdf(it, null) }
        }

        if (savedInstanceState == null && Updater.shouldAutoCheck(this)) checkForUpdates(manual = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val data = intent.data
        if (intent.action == Intent.ACTION_VIEW && data != null) confirmDiscard { openPdf(data, null) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Поворот экрана: пересоздаём список под новую ширину, правки остаются в памяти
        val doc = document ?: return
        val page = currentPage()
        recycler.resetZoom()
        recycler.adapter = PageAdapter(doc, lifecycleScope, { session }, { links }, { search })
        layoutManager.scrollToPositionWithOffset(page, 0)
    }

    override fun onPause() {
        super.onPause()
        saveCurrentPage()
    }

    override fun onDestroy() {
        super.onDestroy()
        document?.close()
        document = null
        closePdDoc()
        pdfExecutor.shutdown()
        downloadReceiver?.let { try { unregisterReceiver(it) } catch (_: Exception) { } }
        downloadReceiver = null
    }

    // ------------------------------------------------------------------ просмотр

    private fun openPdf(uri: Uri, page: Int?) {
        lifecycleScope.launch {
            val doc = try {
                withContext(Dispatchers.IO) { PdfDocument.open(applicationContext, uri) }
            } catch (e: PasswordProtectedException) {
                toast(getString(R.string.error_password)); return@launch
            } catch (e: Exception) {
                toast(getString(R.string.error_open)); return@launch
            }
            if (doc.pageCount == 0) {
                doc.close(); toast(getString(R.string.error_empty)); return@launch
            }

            saveCurrentPage()
            document?.close()
            closePdDoc()
            document = doc
            currentUri = uri
            currentName = displayName(uri) ?: getString(R.string.app_name)
            session = EditSession(doc.pageSizes)
            links = null
            pageTexts = null
            thumbAdapter = ThumbAdapter(doc, lifecycleScope, (88 * resources.displayMetrics.density).toInt()) { goToPageFromThumb(it) }
            thumbList.adapter = thumbAdapter
            outline = null
            search = null
            searchJob?.cancel()
            searchActive = false
            labelAreas.clear()
            lastCropRect = null
            labelUseCrop = false
            title = currentName
            showScreen(Screen.VIEWER)
            recycler.resetZoom()

            val startPage = (page ?: prefs.getInt(pageKey(uri), 0)).coerceIn(0, doc.pageCount - 1)
            recycler.adapter = PageAdapter(doc, lifecycleScope, { session }, { links }, { search })
            layoutManager.scrollToPositionWithOffset(startPage, 0)
            updatePageLabel(startPage)
            invalidateOptionsMenu()
            loadLinks(doc)

            if (contentResolver.persistedUriPermissions.any { it.uri == uri }) {
                prefs.edit().putString(KEY_LAST, uri.toString()).apply()
            }
        }
    }

    private fun lastOpenedUri(): Uri? {
        val saved = prefs.getString(KEY_LAST, null)?.let(Uri::parse) ?: return null
        return saved.takeIf { u -> contentResolver.persistedUriPermissions.any { it.uri == u } }
    }

    private fun currentPage(): Int {
        val center = recycler.findChildViewUnder(recycler.width / 2f, recycler.height / 2f)
        val pos = center?.let { recycler.getChildAdapterPosition(it) } ?: RecyclerView.NO_POSITION
        if (pos != RecyclerView.NO_POSITION) return pos
        val first = layoutManager.findFirstVisibleItemPosition()
        return if (first == RecyclerView.NO_POSITION) 0 else first
    }

    private fun updatePageLabel(pos: Int = currentPage()) {
        val doc = document ?: return
        pageLabel.visibility = View.VISIBLE
        pageLabel.text = getString(R.string.page_of, pos + 1, doc.pageCount)
    }

    private fun showGoToPage() {
        val doc = document ?: return
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "1–${doc.pageCount}"
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.action_goto)
            .setView(padded(input))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val n = input.text.toString().toIntOrNull() ?: return@setPositiveButton
                val target = (n - 1).coerceIn(0, doc.pageCount - 1)
                recycler.resetZoom()
                layoutManager.scrollToPositionWithOffset(target, 0)
                updatePageLabel(target)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun displayName(uri: Uri): String? {
        val name = try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }
        return name ?: uri.lastPathSegment
    }

    private fun saveCurrentPage() {
        val uri = currentUri ?: return
        if (document == null || editorRoot.visibility == View.VISIBLE) return
        prefs.edit().putInt(pageKey(uri), currentPage()).apply()
    }

    private fun pageKey(uri: Uri) = "page:$uri"

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val hasDoc = document != null
        menu.findItem(R.id.action_forms)?.isVisible = hasDoc
        menu.findItem(R.id.action_search)?.isVisible = hasDoc
        menu.findItem(R.id.action_thumbs)?.isVisible = hasDoc

        menu.findItem(R.id.action_outline)?.isVisible = hasDoc
        menu.findItem(R.id.action_goto)?.isVisible = hasDoc
        menu.findItem(R.id.action_save)?.isVisible = session?.hasChanges == true
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_open -> { confirmDiscard { pickPdf.launch(arrayOf("application/pdf")) }; true }
        R.id.action_forms -> { showForms(); true }
        R.id.action_save -> { startSave(); true }
        R.id.action_goto -> { showGoToPage(); true }
        R.id.action_update -> { checkForUpdates(manual = true); true }
        R.id.action_language -> { chooseLanguage(); true }
        R.id.action_search -> { openSearch(); true }
        R.id.action_thumbs -> { toggleThumbs(); true }
        R.id.action_theme -> { chooseTheme(); true }
        R.id.action_outline -> { showOutline(); true }
        else -> super.onOptionsItemSelected(item)
    }

    // ------------------------------------------------------------------ миниатюры страниц

    private fun toggleThumbs() {
        if (document == null) return
        thumbsOpen = !thumbsOpen
        showScreen(Screen.VIEWER)
        if (thumbsOpen) {
            val page = currentPage()
            thumbAdapter?.current = page
            (thumbList.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(page, (thumbList.height / 3).coerceAtLeast(0))
        }
    }

    private fun syncThumbs() {
        if (!thumbsOpen) return
        val a = thumbAdapter ?: return
        val page = currentPage()
        if (a.current == page) return
        a.current = page
        val lm = thumbList.layoutManager as? LinearLayoutManager ?: return
        if (page < lm.findFirstVisibleItemPosition() || page > lm.findLastVisibleItemPosition()) {
            lm.scrollToPositionWithOffset(page, (thumbList.height / 3).coerceAtLeast(0))
        }
    }

    private fun goToPageFromThumb(page: Int) {
        recycler.resetZoom()
        layoutManager.scrollToPositionWithOffset(page, 0)
        updatePageLabel(page)
        thumbAdapter?.current = page
    }

    // ------------------------------------------------------------------ поиск

    private fun openSearch() {
        if (document == null) return
        searchActive = true
        showScreen(Screen.VIEWER)
        searchInput.requestFocus()
        searchInput.selectAll()
        getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            ?.showSoftInput(searchInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    private fun closeSearch() {
        hideKeyboard()
        searchJob?.cancel()
        searchActive = false
        search = null
        searchCount.text = ""
        showScreen(Screen.VIEWER)
        recycler.adapter?.notifyDataSetChanged()
    }

    private fun runSearch(query: String) {
        val doc = document ?: return
        if (query.isBlank()) return
        hideKeyboard()
        searchJob?.cancel()
        searchJob = lifecycleScope.launch {
            val pd = ensurePdDoc(silent = false) ?: return@launch
            if (pageTexts == null) {
                searchCount.text = "…"
                toast(tr("Читаю текст документа…", "Reading the document text…"))
                val texts = withContext(pdfDispatcher) { extractText(pd) }
                if (document !== doc) return@launch
                pageTexts = texts
            }
            val texts = pageTexts ?: return@launch
            if (texts.all { it.text.isBlank() }) {
                searchCount.text = ""
                toast(tr("В документе нет текста — похоже, это скан", "The document has no text — it looks like a scan"))
                return@launch
            }
            val hits = withContext(Dispatchers.Default) { searchText(texts, query) }
            if (hits.isEmpty()) {
                search = null
                searchCount.text = "0"
                recycler.adapter?.notifyDataSetChanged()
                toast(tr("Ничего не найдено", "No matches"))
                return@launch
            }
            // начинаем с ближайшего совпадения от текущей страницы
            val here = currentPage()
            val start = hits.indexOfFirst { it.page >= here }.let { if (it < 0) 0 else it }
            search = SearchState(hits, start)
            showHit()
        }
    }

    private fun stepSearch(delta: Int) {
        val st = search
        if (st == null) { runSearch(searchInput.text.toString()); return }
        st.index = (st.index + delta + st.hits.size) % st.hits.size
        showHit()
    }

    private fun showHit() {
        val st = search ?: return
        val doc = document ?: return
        val hit = st.hits[st.index]
        searchCount.text = "${st.index + 1}/${st.hits.size}"
        recycler.resetZoom()
        recycler.adapter?.notifyDataSetChanged()
        val pageWidthPt = doc.pageSizes[hit.page].first.toFloat()
        val k = if (recycler.width > 0) recycler.width / pageWidthPt else 1f
        val topPx = (hit.rects.firstOrNull()?.top ?: 0f) * k
        layoutManager.scrollToPositionWithOffset(hit.page, -(topPx - recycler.height / 3f).toInt().coerceAtLeast(0))
        updatePageLabel(hit.page)
    }

    // ------------------------------------------------------------------ оглавление

    private fun showOutline() {
        val doc = document ?: return
        lifecycleScope.launch {
            val entries = outline ?: run {
                val pd = ensurePdDoc(silent = false) ?: return@launch
                withContext(pdfDispatcher) { readOutline(pd) }.also { if (document === doc) outline = it }
            }
            if (entries.isEmpty()) { toast(tr("В документе нет оглавления", "This document has no contents")); return@launch }
            val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(this@MainActivity)
            val list = android.widget.ListView(this@MainActivity).apply {
                divider = null
                adapter = object : android.widget.BaseAdapter() {
                    override fun getCount() = entries.size
                    override fun getItem(position: Int) = entries[position]
                    override fun getItemId(position: Int) = position.toLong()
                    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                        val e = entries[position]
                        val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            addView(TextView(this@MainActivity).apply {
                                textSize = 15f
                                setTextColor(getColor(R.color.ink))
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            })
                            addView(TextView(this@MainActivity).apply {
                                textSize = 13f
                                setTextColor(getColor(R.color.muted))
                                setPadding((12 * dp).toInt(), 0, 0, 0)
                            })
                        }
                        row.setPadding(((20 + 16 * e.depth.coerceAtMost(4)) * dp).toInt(), (11 * dp).toInt(), (20 * dp).toInt(), (11 * dp).toInt())
                        (row.getChildAt(0) as TextView).apply {
                            text = e.title
                            typeface = androidx.core.content.res.ResourcesCompat.getFont(
                                this@MainActivity, if (e.depth == 0) R.font.onest_medium else R.font.onest_regular)
                        }
                        (row.getChildAt(1) as TextView).text = e.page?.let { (it + 1).toString() } ?: ""
                        return row
                    }
                }
                setOnItemClickListener { _, _, position, _ ->
                    val target = entries[position].page ?: return@setOnItemClickListener
                    sheet.dismiss()
                    recycler.resetZoom()
                    layoutManager.scrollToPositionWithOffset(target.coerceIn(0, doc.pageCount - 1), 0)
                    updatePageLabel(target)
                }
            }
            sheet.setContentView(list)
            sheet.behavior.peekHeight = (resources.displayMetrics.heightPixels * 0.6f).toInt()
            sheet.show()
        }
    }

    // ------------------------------------------------------------------ тема

    private val dynamicAvailable get() = com.google.android.material.color.DynamicColors.isDynamicColorAvailable()

    /** Светлая/тёмная тема и палитра — до создания экрана. */
    private fun applyThemePrefs() {
        val night = prefs.getInt(KEY_NIGHT, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        if (AppCompatDelegate.getDefaultNightMode() != night) AppCompatDelegate.setDefaultNightMode(night)
        val palette = prefs.getString(KEY_PALETTE, if (dynamicAvailable) "system" else "blue") ?: "blue"
        if (palette == "system" && dynamicAvailable) {
            com.google.android.material.color.DynamicColors.applyToActivityIfAvailable(this)
        } else {
            val style = when (palette) {
                "green" -> R.style.ThemeOverlay_PdfReader_Green
                "teal" -> R.style.ThemeOverlay_PdfReader_Teal
                "orange" -> R.style.ThemeOverlay_PdfReader_Orange
                "red" -> R.style.ThemeOverlay_PdfReader_Red
                "purple" -> R.style.ThemeOverlay_PdfReader_Purple
                "pink" -> R.style.ThemeOverlay_PdfReader_Pink
                else -> R.style.ThemeOverlay_PdfReader_Blue
            }
            theme.applyStyle(style, true)
        }
    }

    private fun chooseTheme() {
        var night = prefs.getInt(KEY_NIGHT, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        var palette = prefs.getString(KEY_PALETTE, if (dynamicAvailable) "system" else "blue") ?: "blue"

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(label(tr("Оформление", "Appearance")))
        val modes = listOf(
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM to tr("Как в системе", "System default"),
            AppCompatDelegate.MODE_NIGHT_NO to tr("Светлая", "Light"),
            AppCompatDelegate.MODE_NIGHT_YES to tr("Тёмная", "Dark")
        )
        val group = android.widget.RadioGroup(this)
        modes.forEachIndexed { i, (mode, name) ->
            group.addView(android.widget.RadioButton(this).apply {
                id = 1000 + i
                text = name
                isChecked = mode == night
            })
        }
        group.setOnCheckedChangeListener { _, id -> night = modes[id - 1000].first }
        box.addView(group)

        box.addView(label(tr("Цвет", "Color")))
        val options = (if (dynamicAvailable) listOf("system") else emptyList()) + PALETTES
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (8 * dp).toInt(), 0, (4 * dp).toInt())
        }
        val dots = ArrayList<View>()
        fun swatch(key: String): Int = when (key) {
            "system" -> {
                // цвет, который даст палитра системы
                val ctx = com.google.android.material.color.DynamicColors.wrapContextIfAvailable(this)
                ctx.themeColor(com.google.android.material.R.attr.colorPrimary)
            }
            else -> getColor(resources.getIdentifier("pal_$key", "color", packageName))
        }
        fun paint() {
            options.forEachIndexed { i, key ->
                dots[i].background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(swatch(key))
                    if (key == palette) setStroke((3 * dp).toInt(), getColor(R.color.ink))
                }
            }
        }
        val size = (32 * dp).toInt()
        for (key in options) {
            val dot = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = (10 * dp).toInt() }
                contentDescription = key
                setOnClickListener { palette = key; paint() }
            }
            dots += dot
            row.addView(dot)
        }
        paint()
        box.addView(android.widget.HorizontalScrollView(this).apply { addView(row); isHorizontalScrollBarEnabled = false })
        if (dynamicAvailable) box.addView(TextView(this).apply {
            text = tr("Первый кружок — цвет из темы телефона", "The first dot is your phone theme color")
            textSize = 12f
            setTextColor(getColor(R.color.muted))
            setPadding(0, (4 * dp).toInt(), 0, 0)
        })

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.action_theme))
            .setView(padded(box))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val changed = night != prefs.getInt(KEY_NIGHT, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM) ||
                    palette != prefs.getString(KEY_PALETTE, if (dynamicAvailable) "system" else "blue")
                if (!changed) return@setPositiveButton
                confirmDiscard {
                    prefs.edit().putInt(KEY_NIGHT, night).putString(KEY_PALETTE, palette).apply()
                    AppCompatDelegate.setDefaultNightMode(night)
                    recreate()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ язык

    private fun chooseLanguage() {
        val tags = listOf("", "ru", "en")
        val names = arrayOf(tr("Как в системе", "System default"), "Русский", "English")
        val current = tags.indexOf(Lang.chosen()).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.action_language))
            .setSingleChoiceItems(names, current) { d, i ->
                d.dismiss()
                if (i != current) confirmDiscard { Lang.choose(tags[i]) }
            }
            .show()
    }

    // ------------------------------------------------------------------ обновления

    private fun checkForUpdates(manual: Boolean) {
        if (!Updater.enabled) {
            if (manual) toast(tr("Проверка обновлений работает только в сборке с GitHub", "Update checks only work in the GitHub build"))
            return
        }
        if (manual) toast(tr("Проверяю обновления…", "Checking for updates…"))
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try { Result.success(Updater.check(applicationContext)) } catch (e: Exception) { Result.failure(e) }
            }
            if (isFinishing || isDestroyed) return@launch
            val release = result.getOrElse {
                if (manual) toast(tr("Не удалось проверить: ${it.message ?: it.javaClass.simpleName}", "Could not check: ${it.message ?: it.javaClass.simpleName}"))
                return@launch
            }
            when {
                release == null -> if (manual) toast(tr("У вас последняя версия (0.2.${Updater.currentBuild})", "You have the latest version (0.2.${Updater.currentBuild})"))
                !manual && Updater.isSkipped(this@MainActivity, release.build) -> {}
                else -> AlertDialog.Builder(this@MainActivity)
                    .setTitle(tr("Доступно обновление", "Update available"))
                    .setMessage(buildString {
                        append(tr("${release.name}\nУ вас: 0.2.${Updater.currentBuild}", "${release.name}\nInstalled: 0.2.${Updater.currentBuild}"))
                        val n = release.changes.size
                        if (n > 1) append(tr("\nПропущено версий: $n — ниже все изменения", "\nMissed versions: $n — all changes below"))
                        val notes = Updater.changelogText(release)
                        if (notes.isNotBlank()) append("\n\n").append(notes)
                    })
                    .setPositiveButton(tr("Обновить", "Update")) { _, _ -> downloadUpdate(release) }
                    .setNeutralButton(tr("Пропустить", "Skip")) { _, _ -> Updater.skip(this@MainActivity, release.build) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    private var updateDownloadId = -1L
    private var downloadReceiver: android.content.BroadcastReceiver? = null

    /**
     * Обновление качает системный менеджер загрузок — сразу, без браузера.
     * Ставит APK сам Android по нажатию на уведомление «Загрузка завершена»:
     * приложение не устанавливает обновления само, поэтому Play Защита к нему не придирается.
     */
    private fun downloadUpdate(release: Updater.Release) {
        val dm = getSystemService(android.app.DownloadManager::class.java)
        if (dm == null) { MediaViewer.openExternal(this, release.apkUrl); return }
        val fileName = "PdfReader-0.2.${release.build}.apk"
        val request = android.app.DownloadManager.Request(Uri.parse(release.apkUrl))
            .setTitle("PDF Reader 0.2.${release.build}")
            .setDescription(tr("Нажмите, когда загрузится, чтобы установить", "Tap when finished to install"))
            .setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        if (Build.VERSION.SDK_INT >= 29) {
            request.setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, fileName)
        } else {
            request.setDestinationInExternalFilesDir(this, android.os.Environment.DIRECTORY_DOWNLOADS, fileName)
        }
        updateDownloadId = try { dm.enqueue(request) } catch (e: Exception) {
            MediaViewer.openExternal(this, release.apkUrl); return
        }
        watchDownload()
        toast(tr("Обновление скачивается — прогресс в уведомлениях", "Downloading the update — see notifications"))
    }

    private fun watchDownload() {
        if (downloadReceiver != null) return
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: Intent) {
                val id = intent.getLongExtra(android.app.DownloadManager.EXTRA_DOWNLOAD_ID, -1)
                if (id != updateDownloadId) return
                onUpdateDownloaded(id)
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(
            this, receiver,
            android.content.IntentFilter(android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            androidx.core.content.ContextCompat.RECEIVER_EXPORTED
        )
        downloadReceiver = receiver
    }

    private fun onUpdateDownloaded(id: Long) {
        val dm = getSystemService(android.app.DownloadManager::class.java) ?: return
        var ok = false
        dm.query(android.app.DownloadManager.Query().setFilterById(id))?.use { c ->
            if (c.moveToFirst()) {
                val st = c.getInt(c.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_STATUS))
                ok = st == android.app.DownloadManager.STATUS_SUCCESSFUL
            }
        }
        if (isFinishing || isDestroyed) return
        if (!ok) { toast(tr("Не удалось скачать обновление", "Could not download the update")); return }
        AlertDialog.Builder(this)
            .setTitle(tr("Обновление скачано", "Update downloaded"))
            .setMessage(tr("Нажмите на уведомление «PDF Reader» о завершённой загрузке — Android предложит установить новую версию поверх.\n\nЕсли уведомление уже смахнули, откройте «Загрузки» и нажмите на файл PdfReader.",
                "Tap the finished “PDF Reader” download notification — Android will offer to install the new version.\n\nIf you dismissed it, open Downloads and tap the PdfReader file."))
            .setPositiveButton(tr("Открыть загрузки", "Open downloads")) { _, _ ->
                try { startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)) } catch (_: Exception) { }
            }
            .setNegativeButton(android.R.string.ok, null)
            .show()
    }

    // ------------------------------------------------------------------ ссылки (GIF, сайты, переходы)

    private fun loadLinks(doc: PdfDocument) {
        lifecycleScope.launch {
            val pd = ensurePdDoc(silent = true) ?: return@launch
            val found = withContext(pdfDispatcher) {
                try { readLinks(pd) } catch (_: Throwable) { null }
            } ?: return@launch
            if (document !== doc || found.size != doc.pageCount) return@launch
            links = found
            if (found.any { it.isNotEmpty() }) recycler.adapter?.notifyDataSetChanged()
        }
    }

    private fun handleTap(x: Float, y: Float) {
        val all = links ?: return
        val child = recycler.findChildViewUnder(x, y) as? PageView ?: return
        if (child.width == 0) return
        val k = child.pageWidthPt / child.width
        val px = (x - child.left) * k
        val py = (y - child.top) * k
        val tol = 4f
        val link = all.getOrNull(child.pageIndex).orEmpty().lastOrNull { l ->
            px >= l.rect.left - tol && px <= l.rect.right + tol && py >= l.rect.top - tol && py <= l.rect.bottom + tol
        } ?: return
        when {
            link.uri != null -> MediaViewer.open(this, link.uri)
            link.page != null -> {
                val target = link.page.coerceIn(0, (document?.pageCount ?: 1) - 1)
                recycler.resetZoom()
                layoutManager.scrollToPositionWithOffset(target, 0)
                updatePageLabel(target)
            }
        }
    }

    // ------------------------------------------------------------------ PDFBox-документ для правок

    private suspend fun ensurePdDoc(silent: Boolean = false): PDDocument? {
        pdDoc?.let { return it }
        val uri = currentUri ?: return null
        return try {
            withContext(pdfDispatcher) {
                val d = contentResolver.openInputStream(uri)?.use { PDDocument.load(it) }
                    ?: throw IllegalStateException("no stream")
                if (d.isEncrypted) d.isAllSecurityToBeRemoved = true
                d
            }.also { pdDoc = it }
        } catch (e: Throwable) {
            if (!silent) toast(tr("Не удалось подготовить документ к редактированию: ${e.message ?: e.javaClass.simpleName}", "Could not prepare the document for editing: ${e.message ?: e.javaClass.simpleName}"))
            null
        }
    }

    private fun closePdDoc() {
        val d = pdDoc ?: return
        pdDoc = null
        pdfExecutor.execute { try { d.close() } catch (_: Exception) {} }
    }

    // ------------------------------------------------------------------ редактор

    // --- экраны

    private enum class Screen { VIEWER, EDITOR, CROP, LABEL }

    private fun showScreen(screen: Screen) {
        val viewer = screen == Screen.VIEWER
        toolbar.visibility = if (viewer && !searchActive) View.VISIBLE else View.GONE
        searchBar.visibility = if (viewer && searchActive) View.VISIBLE else View.GONE
        thumbRoot.visibility = if (viewer && thumbsOpen && document != null) View.VISIBLE else View.GONE
        bottomNav.visibility = if (viewer) View.VISIBLE else View.GONE
        recycler.visibility = if (viewer) View.VISIBLE else View.GONE
        emptyView.visibility = if (viewer && document == null) View.VISIBLE else View.GONE
        pageLabel.visibility = if (viewer && document != null) View.VISIBLE else View.GONE
        editorRoot.visibility = if (screen == Screen.EDITOR) View.VISIBLE else View.GONE
        cropRoot.visibility = if (screen == Screen.CROP) View.VISIBLE else View.GONE
        labelRoot.visibility = if (screen == Screen.LABEL) View.VISIBLE else View.GONE
    }

    /** Полоски уведомлений и навигации — цвета фона приложения, значки тёмные или светлые по теме. */
    private fun tintSystemBars() {
        val tv = android.util.TypedValue()
        theme.resolveAttribute(com.google.android.material.R.attr.colorSurface, tv, true)
        val surface = tv.data
        window.statusBarColor = surface
        window.navigationBarColor = surface
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
    }

    private val dp get() = resources.displayMetrics.density

    /** Иконка с подписью снизу — для нижней навигации и инструментов редактора. */
    private fun iconItem(parent: LinearLayout, icon: Int, label: String, onClick: () -> Unit) =
        TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = 11f
            typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.onest_medium)
            setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0)
            compoundDrawablePadding = (2 * dp).toInt()
            setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
            val out = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, out, true)
            setBackgroundResource(out.resourceId)
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            parent.addView(this)
            setItemActive(this, false)
        }

    private fun setItemActive(v: TextView, active: Boolean) {
        val c = ColorStateList.valueOf(if (active) accentColor else getColor(R.color.muted))
        v.setTextColor(c)
        v.compoundDrawableTintList = c
    }

    private fun buildBottomNav() {
        val noDoc = tr("Сначала откройте PDF", "Open a PDF first")
        val read = iconItem(bottomNav, R.drawable.ic_book, tr("Читать", "Read")) {
            if (document == null) pickPdf.launch(arrayOf("application/pdf"))
        }
        setItemActive(read, true)
        iconItem(bottomNav, R.drawable.ic_pencil, tr("Правка", "Edit")) {
            if (document == null) toast(noDoc) else enterEditor(currentPage())
        }
        iconItem(bottomNav, R.drawable.ic_printer, tr("Печать", "Print")) {
            if (document == null) toast(noDoc) else printDocument()
        }
        iconItem(bottomNav, R.drawable.ic_barcode, tr("Штрихкоды", "Barcodes")) {
            if (document == null) toast(noDoc) else printLabels()
        }
    }

    // ------------------------------------------------------------------ редактор

    private fun buildToolbar() {
        fun tool(t: Tool, icon: Int, label: String) { toolButtons[t] = iconItem(toolBar, icon, label) { setTool(t) } }
        tool(Tool.MOVE, R.drawable.ic_hand_move, tr("Двигать", "Move"))
        tool(Tool.PEN, R.drawable.ic_pencil, tr("Ручка", "Pen"))
        tool(Tool.MARKER, R.drawable.ic_highlight, tr("Маркер", "Marker"))
        tool(Tool.TEXT, R.drawable.ic_typography, tr("Текст", "Text"))
        moreButton = iconItem(toolBar, R.drawable.ic_dots, tr("Ещё", "More")) { showMoreSheet() }
        setTool(Tool.MOVE)
    }

    private val palette = listOf(
        Color.rgb(31, 31, 31), Color.rgb(24, 95, 165), Color.rgb(211, 47, 47),
        Color.rgb(46, 125, 50), Color.rgb(255, 214, 0), Color.WHITE
    )

    private fun currentToolColor(): Int = when (editor.tool) {
        Tool.PEN -> penColor
        Tool.MARKER -> markerColor
        else -> (editor.selected as? TextEdit)?.color ?: textColor
    }

    /** Ряд цветных кружков: виден для ручки, маркера, текста и выделенной надписи. */
    private fun buildColorRow() {
        colorRow.removeAllViews()
        val show = editor.tool == Tool.PEN || editor.tool == Tool.MARKER || editor.tool == Tool.TEXT ||
            editor.tool == Tool.FIX_TEXT || editor.selected is TextEdit
        colorRow.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        val current = currentToolColor()
        val size = (26 * dp).toInt()
        for (c in palette) {
            colorRow.addView(View(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(c)
                    if (c == current) setStroke((3 * dp).toInt(), accentColor)
                    else setStroke(max(1, dp.toInt()), getColor(R.color.hairline))
                }
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    marginStart = (7 * dp).toInt(); marginEnd = (7 * dp).toInt()
                }
                contentDescription = "color"
                setOnClickListener { applyColor(c) }
            })
        }
    }

    private fun applyColor(c: Int) {
        when (editor.tool) {
            Tool.PEN -> { penColor = c; editor.penColor = c }
            Tool.MARKER -> { markerColor = c; editor.markerColor = c }
            else -> {
                textColor = c
                (editor.selected as? TextEdit)?.let { t ->
                    val old = t.color
                    t.color = c
                    session?.pushUndo { t.color = old }
                    editor.invalidate()
                }
            }
        }
        buildColorRow()
        updateEditorButtons()
    }

    private fun setTool(t: Tool) {
        editor.tool = t
        editor.penColor = penColor
        editor.markerColor = markerColor
        toolButtons.forEach { (tool, b) -> setItemActive(b, tool == t) }
        if (::moreButton.isInitialized) setItemActive(moreButton, t == Tool.FIX_TEXT)
        buildColorRow()
        if (t == Tool.FIX_TEXT) toast(tr("Выделите пальцем старый текст — он будет закрашен, затем впишите новый", "Drag over the old text — it will be covered, then type the new text"))
    }

    /** «Ещё»: редкие действия редактора в нижней шторке. */
    private fun showMoreSheet() {
        val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (8 * dp).toInt(), 0, (16 * dp).toInt())
        }
        fun row(icon: Int, label: String, action: () -> Unit) {
            list.addView(TextView(this).apply {
                text = label
                textSize = 16f
                setTextColor(getColor(R.color.ink))
                typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.onest_regular)
                gravity = Gravity.CENTER_VERTICAL
                setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0)
                compoundDrawablePadding = (16 * dp).toInt()
                compoundDrawableTintList = ColorStateList.valueOf(getColor(R.color.ink))
                setPadding((24 * dp).toInt(), (14 * dp).toInt(), (24 * dp).toInt(), (14 * dp).toInt())
                val out = android.util.TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
                setBackgroundResource(out.resourceId)
                setOnClickListener { sheet.dismiss(); action() }
            })
        }
        row(R.drawable.ic_eraser, tr("Исправить текст", "Fix text")) { setTool(Tool.FIX_TEXT) }
        row(R.drawable.ic_signature, tr("Подпись", "Signature")) { signatureAction() }
        row(R.drawable.ic_photo, tr("Картинка", "Image")) { pickImage.launch("image/*") }
        row(R.drawable.ic_forms, tr("Заполнить форму", "Fill in form")) { showForms() }
        row(R.drawable.ic_device_floppy, tr("Сохранить копию", "Save a copy")) { startSave() }
        row(R.drawable.ic_printer, tr("Печать", "Print")) { printDocument() }
        row(R.drawable.ic_barcode, tr("Штрихкоды", "Barcodes")) { printLabels() }
        sheet.setContentView(list)
        sheet.show()
    }

    private fun updateEditorButtons() {
        btnDelete.visibility = if (editor.selected != null) View.VISIBLE else View.GONE
        btnUndo.alpha = if (session?.canUndo == true) 1f else 0.35f
    }

    private fun enterEditor(page: Int) {
        val doc = document ?: return
        lifecycleScope.launch {
            toast(tr("Подготовка редактора…", "Preparing the editor…"))
            val pd = ensurePdDoc() ?: return@launch
            if (pd.numberOfPages != doc.pageCount) {
                toast(tr("Не удалось сопоставить страницы документа", "Could not match the document pages")); return@launch
            }
            editor.session = session
            showScreen(Screen.EDITOR)
            showEditorPage(page)
        }
    }

    private fun showEditorPage(index: Int) {
        val doc = document ?: return
        val s = session ?: return
        if (index < 0 || index >= doc.pageCount) return
        val (w, h) = doc.pageSizes[index]
        editor.showPage(index, w, h, doc.cached(index))
        editorPageLabel.text = tr("Стр. ${index + 1} из ${doc.pageCount}", "Page ${index + 1} of ${doc.pageCount}")
        updateEditorButtons()
        lifecycleScope.launch {
            if (doc.cached(index) == null) {
                val width = min(max(editor.width, resources.displayMetrics.widthPixels) * 3 / 2, 2048)
                val bmp = doc.render(index, width)
                if (editor.page == index) editor.setBitmap(bmp)
            }
            val pd = pdDoc ?: return@launch
            if (!s.existing.containsKey(index)) {
                val (found, rotation) = withContext(pdfDispatcher) {
                    Pair(findExistingImages(pd, index), pd.getPage(index).rotation)
                }
                s.existing[index] = found
                if (rotation % 360 != 0) toast(tr("Страница повёрнута — правки на ней могут встать неточно", "This page is rotated — edits may be placed inaccurately"))
                if (editor.page == index) editor.invalidate()
            }
        }
    }

    private fun exitEditor() {
        val page = editor.page
        hideEditor()
        recycler.adapter?.notifyDataSetChanged()
        layoutManager.scrollToPositionWithOffset(page, 0)
        updatePageLabel(page)
        invalidateOptionsMenu()
    }

    private fun hideEditor() {
        editor.select(null)
        showScreen(Screen.VIEWER)
    }

    // --- EditorView.Listener

    override fun onTextRequest(page: Int, x: Float, y: Float, existing: TextEdit?) {
        textDialog(
            title = if (existing == null) tr("Новый текст", "New text") else tr("Изменить текст", "Edit text"),
            initial = existing?.text ?: "",
            initialSize = existing?.size ?: lastTextSize,
            allowDelete = existing != null
        ) { text, size, delete ->
            val s = session ?: return@textDialog
            when {
                existing != null && (delete || text.isBlank()) -> s.remove(existing)
                existing != null -> {
                    val before = existing.snapshot()
                    val oldText = existing.text
                    existing.text = text
                    existing.size = size
                    s.pushUndo { existing.restore(before); existing.text = oldText }
                }
                text.isNotBlank() -> s.add(TextEdit(page, x, y, text, size, textColor))
            }
            lastTextSize = size
            editor.invalidate()
            updateEditorButtons()
        }
    }

    override fun onFixTextRequest(page: Int, rect: RectF) {
        val s = session ?: return
        val cover = CoverEdit(page, RectF(rect))
        s.add(cover)
        editor.invalidate()
        val suggested = (rect.height() / EditRenderer.LINE_HEIGHT).coerceIn(4f, 72f)
        textDialog(
            title = tr("Новый текст на этом месте", "New text in this spot"),
            initial = "",
            initialSize = (Math.round(suggested * 2) / 2f),
            allowDelete = false,
            hint = tr("Оставьте пустым, чтобы просто стереть", "Leave empty to just erase")
        ) { text, size, _ ->
            if (text.isNotBlank()) {
                val lineH = size * EditRenderer.LINE_HEIGHT
                val lines = text.split('\n').size
                val top = rect.top + (rect.height() - lineH * lines) / 2
                s.add(TextEdit(page, rect.left + 1f, top, text, size, textColor))
            }
            editor.invalidate()
            updateEditorButtons()
        }
        updateEditorButtons()
    }

    override fun onSelectionChanged(selected: Edit?) {
        updateEditorButtons()
        if (::colorRow.isInitialized) buildColorRow()
    }

    override fun onChanged() = updateEditorButtons()

    private fun textDialog(
        title: String,
        initial: String,
        initialSize: Float,
        allowDelete: Boolean,
        hint: String = tr("Текст", "Text"),
        onDone: (String, Float, Boolean) -> Unit
    ) {
        val sizes = listOf(6f, 8f, 9f, 10f, 11f, 12f, 14f, 16f, 18f, 20f, 24f, 28f, 36f, 48f, 72f)
        val sizeValues = (sizes + initialSize).distinct().sorted()
        val input = EditText(this).apply {
            setText(initial)
            this.hint = hint
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2
            setSelection(initial.length)
        }
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                sizeValues.map { tr("Размер: ${fmt(it)}", "Size: ${fmt(it)}") })
            setSelection(sizeValues.indexOf(initialSize).coerceAtLeast(0))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(input)
            addView(spinner)
        }
        val b = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(padded(box))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                onDone(input.text.toString(), sizeValues[spinner.selectedItemPosition], false)
            }
            .setNegativeButton(android.R.string.cancel, null)
        if (allowDelete) b.setNeutralButton(tr("Удалить", "Delete")) { _, _ -> onDone("", initialSize, true) }
        b.show()
        input.requestFocus()
    }

    private fun fmt(v: Float) = if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString()

    private fun signatureAction() {
        val saved = BitmapStore.loadSignature(this)
        if (saved == null) { drawSignature(); return }
        AlertDialog.Builder(this)
            .setTitle(tr("Подпись", "Signature"))
            .setItems(arrayOf(tr("Вставить сохранённую", "Insert saved one"), tr("Нарисовать новую", "Draw a new one"))) { _, i ->
                if (i == 0) placeImage(saved, 0.3f) else drawSignature()
            }
            .show()
    }

    private fun drawSignature() {
        val view = SignatureView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (220 * resources.displayMetrics.density).toInt()
            )
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(tr("Нарисуйте подпись", "Draw your signature"))
            .setView(padded(view))
            .setPositiveButton(tr("Готово", "Done"), null)
            .setNeutralButton(tr("Очистить", "Clear"), null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { view.clear() }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val bmp = view.export()
                if (bmp == null) { toast(tr("Сначала нарисуйте подпись", "Draw a signature first")); return@setOnClickListener }
                BitmapStore.saveSignature(this, bmp)
                dialog.dismiss()
                placeImage(bmp, 0.3f)
            }
        }
        dialog.show()
    }

    private fun insertImage(uri: Uri) {
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) { BitmapStore.loadImage(applicationContext, uri) }
            if (bmp == null) toast(tr("Не удалось открыть картинку", "Could not open the image")) else placeImage(bmp, 0.5f)
        }
    }

    private fun placeImage(bmp: android.graphics.Bitmap, widthFraction: Float) {
        val s = session ?: return
        val c = editor.visibleCenter()
        val img = placeBitmap(editor.page, bmp, c.x, c.y, editor.visibleWidthPt() * widthFraction)
        s.add(img)
        setTool(Tool.MOVE)
        editor.select(img)
        editor.invalidate()
    }

    // ------------------------------------------------------------------ формы

    private fun showForms() {
        lifecycleScope.launch {
            val pd = ensurePdDoc() ?: return@launch
            val s = session ?: return@launch
            val fields = withContext(pdfDispatcher) {
                try { readFormFields(pd) } catch (_: Exception) { emptyList() }
            }
            if (fields.isEmpty()) { toast(tr("В этом документе нет полей для заполнения", "This document has no form fields")); return@launch }

            val list = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            val getters = ArrayList<Pair<FormField, () -> String>>()
            for (f in fields) {
                val current = s.formValues[f.name] ?: f.value
                when (f.kind) {
                    FormField.Kind.TEXT -> {
                        list.addView(label(f.label))
                        val et = EditText(this@MainActivity).apply { setText(current) }
                        list.addView(et)
                        getters += f to { et.text.toString() }
                    }
                    FormField.Kind.CHECKBOX -> {
                        val cb = CheckBox(this@MainActivity).apply { text = f.label; isChecked = current.isNotEmpty() }
                        list.addView(cb)
                        getters += f to { if (cb.isChecked) "1" else "" }
                    }
                    FormField.Kind.CHOICE -> {
                        list.addView(label(f.label))
                        val options = listOf("—") + f.options
                        val sp = Spinner(this@MainActivity).apply {
                            adapter = ArrayAdapter(this@MainActivity,
                                android.R.layout.simple_spinner_dropdown_item, options)
                            setSelection(options.indexOf(current).coerceAtLeast(0))
                        }
                        list.addView(sp)
                        getters += f to { if (sp.selectedItemPosition == 0) "" else options[sp.selectedItemPosition] }
                    }
                }
            }
            val scroll = ScrollView(this@MainActivity).apply { addView(padded(list)) }
            AlertDialog.Builder(this@MainActivity)
                .setTitle(tr("Заполнение формы", "Fill in form"))
                .setView(scroll)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    for ((f, get) in getters) {
                        val v = get()
                        if (v != (s.formValues[f.name] ?: f.value)) {
                            s.formValues[f.name] = v
                            s.recordFormChange()
                        }
                    }
                    invalidateOptionsMenu()
                    if (s.formValues.isNotEmpty()) toast(tr("Поля заполнятся в сохранённом файле", "Fields will be filled in the saved file"))
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        setPadding(0, (12 * resources.displayMetrics.density).toInt(), 0, 0)
    }

    // ------------------------------------------------------------------ сохранение

    private fun startSave() {
        val s = session
        if (s == null || !s.hasChanges) { toast(tr("Нет изменений для сохранения", "No changes to save")); return }
        val base = currentName.removeSuffix(".pdf").removeSuffix(".PDF")
        saveAs.launch(tr("$base (изм).pdf", "$base (edited).pdf"))
    }

    private fun saveTo(uri: Uri) {
        val s = session ?: return
        lifecycleScope.launch {
            val pd = ensurePdDoc() ?: return@launch
            toast(tr("Сохранение…", "Saving…"))
            val error = withContext(pdfDispatcher) {
                try {
                    val out = contentResolver.openOutputStream(uri, "wt") ?: throw IllegalStateException(tr("нет доступа", "no access"))
                    out.use { PdfSaver(applicationContext, pd, s).save(it) }
                    null
                } catch (e: Throwable) {
                    e.message ?: e.javaClass.simpleName
                }
            }
            if (error != null) { toast(tr("Не удалось сохранить: $error", "Could not save: $error")); return@launch }
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
            session = null // чтобы не спрашивать о несохранённых правках
            toast(tr("Сохранено", "Saved"))
            openPdf(uri, editor.page.takeIf { editorRoot.visibility == View.VISIBLE } ?: currentPage())
        }
    }

    // ------------------------------------------------------------------ печать

    /** Печатает документ; несохранённые правки тоже попадают на бумагу. */
    private fun printDocument() {
        val uri = currentUri ?: return
        val s = session
        val pages = document?.pageCount ?: -1
        val name = currentName
        lifecycleScope.launch {
            toast(tr("Подготовка к печати…", "Preparing to print…"))
            val file = File(cacheDir, "print_${System.currentTimeMillis()}.pdf")
            val error = withContext(pdfDispatcher) {
                try {
                    cacheDir.listFiles { f -> f.name.startsWith("print_") }?.forEach { it.delete() }
                    if (s != null && s.hasChanges) {
                        // Правки накладываем на свежую копию, чтобы не испортить документ в редакторе
                        val fresh = contentResolver.openInputStream(uri)?.use { PDDocument.load(it) }
                            ?: throw IllegalStateException(tr("нет доступа к файлу", "no access to the file"))
                        try {
                            if (fresh.isEncrypted) fresh.isAllSecurityToBeRemoved = true
                            file.outputStream().use { PdfSaver(applicationContext, fresh, s).save(it) }
                        } finally {
                            fresh.close()
                        }
                    } else {
                        val input = contentResolver.openInputStream(uri)
                            ?: throw IllegalStateException(tr("нет доступа к файлу", "no access to the file"))
                        input.use { i -> file.outputStream().use { o -> i.copyTo(o) } }
                    }
                    null
                } catch (e: Throwable) {
                    file.delete()
                    e.message ?: e.javaClass.simpleName
                }
            }
            if (error != null) { toast(tr("Не удалось подготовить печать: $error", "Could not prepare printing: $error")); return@launch }
            val pm = getSystemService(PRINT_SERVICE) as PrintManager
            pm.print(name.removeSuffix(".pdf"), PdfPrintAdapter(file, name, pages), null)
        }
    }

    // ------------------------------------------------------------------ принтер этикеток (Bluetooth, TSPL)

    private fun printLabels() {
        if (document == null) return
        labelFromEditor = editorRoot.visibility == View.VISIBLE
        val page = if (labelFromEditor) editor.page else currentPage()
        labelPagesText = (page + 1).toString()
        labelCopies = 1
        previewIndex = 0
        showScreen(Screen.LABEL)
        refreshLabelScreen()
    }

    private fun closeLabelScreen() {
        previewJob?.cancel()
        if (labelFromEditor) {
            showScreen(Screen.EDITOR)
        } else {
            showScreen(Screen.VIEWER)
            updatePageLabel()
        }
    }

    private val labelPrefs get() = getSharedPreferences("label", MODE_PRIVATE)

    private fun labelSettings(): LabelSettings {
        val p = labelPrefs
        return LabelSettings(
            widthMm = p.getInt("w", 100), heightMm = p.getInt("h", 150),
            media = LabelSettings.Media.values()[p.getInt("media", 0).coerceIn(0, 2)],
            density = p.getInt("density", 8),
            copies = labelCopies,
            dither = p.getBoolean("dither", false),
            rotate180 = p.getBoolean("rot180", false),
            invert = p.getBoolean("invert", false),
            shiftXmm = p.getInt("sx", 0), shiftYmm = p.getInt("sy", 0)
        )
    }

    private fun labelRotate(s: LabelSettings, pw: Float, ph: Float): Boolean {
        val labelLandscape = s.widthMm > s.heightMm
        val pageLandscape = pw > ph
        return s.widthMm != s.heightMm && pw != ph && labelLandscape != pageLandscape
    }

    private fun hasBtPermission() = Build.VERSION.SDK_INT < 31 ||
        checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    @android.annotation.SuppressLint("MissingPermission")
    private fun pairedPrinters(): List<BluetoothDevice> {
        val a = getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        if (!hasBtPermission() || !a.isEnabled) return emptyList()
        return try {
            a.bondedDevices.orEmpty().sortedByDescending { d ->
                val n = (d.name ?: "").lowercase()
                n.contains("xp") || n.contains("print") || n.contains("420")
            }
        } catch (_: SecurityException) { emptyList() }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun deviceName(d: BluetoothDevice) = try { d.name } catch (_: SecurityException) { null } ?: d.address

    /** Что уйдёт на печать: страница и область (null — страница целиком), по одной этикетке на пункт. */
    private fun labelItems(): List<Pair<Int, RectF?>> =
        labelPages().map { it to (if (labelUseCrop) labelAreas[it]?.let(::RectF) else null) }

    /** Страницы, которые уйдут на печать. */
    private fun labelPages(): List<Int> {
        val doc = document ?: return emptyList()
        return if (labelUseCrop && labelAreas.isNotEmpty()) labelAreas.keys.toList()
        else parsePages(labelPagesText, doc.pageCount)
    }

    private fun labelRow(title: String, value: String, valueAccent: Boolean = false, onClick: (() -> Unit)?): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (44 * dp).toInt()
            if (onClick != null) {
                val out = android.util.TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
                setBackgroundResource(out.resourceId)
                setOnClickListener { onClick() }
            }
        }
        row.addView(TextView(this).apply {
            text = title
            textSize = 14f
            typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.onest_regular)
            setTextColor(getColor(R.color.muted))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(this).apply {
            text = value
            textSize = 14f
            typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.onest_medium)
            setTextColor(if (valueAccent) accentColor else getColor(R.color.ink))
        })
        return row
    }

    private fun refreshLabelScreen() {
        val doc = document ?: return
        val s = labelSettings()
        labelRows.removeAllViews()

        // принтер
        val btAdapter = getSystemService(BluetoothManager::class.java)?.adapter
        val printers = pairedPrinters()
        val savedAddr = labelPrefs.getString("addr", null)
        val printer = printers.firstOrNull { it.address == savedAddr } ?: printers.firstOrNull()
        val printerValue = when {
            btAdapter == null -> tr("Нет Bluetooth", "No Bluetooth")
            !hasBtPermission() -> tr("Дать доступ", "Allow access")
            !btAdapter.isEnabled -> tr("Bluetooth выключен", "Bluetooth is off")
            printer == null -> tr("Не найден", "Not found")
            else -> deviceName(printer)
        }
        labelRows.addView(labelRow(tr("Принтер", "Printer"), printerValue, printer == null) {
            when {
                btAdapter == null -> {}
                !hasBtPermission() -> btPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                !btAdapter.isEnabled -> startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
                printers.isEmpty() -> showPrinterNotFound()
                else -> AlertDialog.Builder(this)
                    .setTitle(tr("Принтер", "Printer"))
                    .setItems(printers.map { deviceName(it) }.toTypedArray()) { _, i ->
                        labelPrefs.edit().putString("addr", printers[i].address).apply()
                        refreshLabelScreen()
                    }
                    .show()
            }
        })

        // размер
        labelRows.addView(labelRow(tr("Размер", "Size"), "${s.widthMm} × ${s.heightMm} " + tr("мм", "mm")) { chooseLabelSize() })

        // область
        val useAreas = labelUseCrop && labelAreas.isNotEmpty()
        val areaValue = when {
            !useAreas -> tr("Вся страница", "Whole page")
            labelAreas.size == 1 -> labelAreas.entries.first().let { (pg, r) ->
                tr("Стр. ${pg + 1}, ", "P. ${pg + 1}, ") +
                    "%.0f×%.0f ".format(r.width() * CropView.MM_PER_PT, r.height() * CropView.MM_PER_PT) + tr("мм", "mm")
            }
            else -> tr("Областей: ${labelAreas.size}", "Areas: ${labelAreas.size}")
        }
        labelRows.addView(labelRow(tr("Область", "Area"), areaValue, true) {
            val options = mutableListOf(tr("Вся страница", "Whole page"), tr("Выбрать области…", "Select areas…"))
            if (labelAreas.isNotEmpty()) options += tr("Список областей…", "Area list…")
            AlertDialog.Builder(this)
                .setTitle(tr("Что печатать", "What to print"))
                .setItems(options.toTypedArray()) { _, i ->
                    when (i) {
                        0 -> { labelUseCrop = false; refreshLabelScreen() }
                        1 -> openCrop(if (labelAreas.isNotEmpty()) labelAreas.firstKey() else labelPages().firstOrNull() ?: currentPage())
                        else -> showAreaList()
                    }
                }
                .show()
        })

        // страницы (только для печати целых страниц)
        if (!useAreas) {
            val pagesValue = if (labelPagesText.isBlank()) tr("Все (${doc.pageCount})", "All (${doc.pageCount})") else labelPagesText
            labelRows.addView(labelRow(tr("Страницы", "Pages"), pagesValue) {
                val input = EditText(this).apply {
                    setText(labelPagesText)
                    hint = tr("Все (или, например, 1-3,5)", "All (or e.g. 1-3,5)")
                }
                AlertDialog.Builder(this)
                    .setTitle(tr("Страницы", "Pages"))
                    .setView(padded(input))
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        labelPagesText = input.text.toString().trim()
                        refreshLabelScreen()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            })
        }

        // копии: − N +
        val copiesRow = labelRow(tr("Копий", "Copies"), "", false, null) as LinearLayout
        copiesRow.removeViewAt(1)
        fun stepper(icon: Int, delta: Int) = android.widget.ImageButton(this).apply {
            setImageResource(icon)
            val out = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, out, true)
            setBackgroundResource(out.resourceId)
            contentDescription = if (delta > 0) "+" else "−"
            layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt())
            setOnClickListener {
                labelCopies = (labelCopies + delta).coerceIn(1, 999)
                refreshLabelScreen()
            }
        }
        copiesRow.addView(stepper(R.drawable.ic_minus, -1))
        copiesRow.addView(TextView(this).apply {
            text = labelCopies.toString()
            gravity = Gravity.CENTER
            minWidth = (28 * dp).toInt()
            textSize = 14f
            typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.onest_medium)
            setTextColor(getColor(R.color.ink))
        })
        copiesRow.addView(stepper(R.drawable.ic_plus, +1))
        labelRows.addView(copiesRow)

        // дополнительные настройки
        labelRows.addView(labelRow(tr("Настройки печати", "Print settings"), "›") { showLabelAdvanced() })

        updateLabelPreview()
    }

    private fun showPrinterNotFound() {
        AlertDialog.Builder(this)
            .setTitle(tr("Принтер не найден", "Printer not found"))
            .setMessage(tr("Сначала подключите принтер в настройках телефона: Bluetooth → Поиск устройств → ", "First pair the printer in phone settings: Bluetooth → Pair new device → ") +
                tr("выберите принтер (обычно «XP-420B» или «Printer»). PIN-код, если спросит: 0000 или 1234.", "choose the printer (usually “XP-420B” or “Printer”). PIN, if asked: 0000 or 1234."))
            .setPositiveButton(tr("Открыть настройки", "Open settings")) { _, _ ->
                startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun chooseLabelSize() {
        val presets = listOf(100 to 150, 100 to 100, 100 to 70, 75 to 120, 58 to 40, 40 to 30)
        val items = presets.map { "${it.first} × ${it.second} " + tr("мм", "mm") } + tr("Свой размер…", "Custom size…")
        AlertDialog.Builder(this)
            .setTitle(tr("Размер этикетки", "Label size"))
            .setItems(items.toTypedArray()) { _, i ->
                if (i < presets.size) {
                    labelPrefs.edit().putInt("w", presets[i].first).putInt("h", presets[i].second).apply()
                    refreshLabelScreen()
                } else customLabelSize()
            }
            .show()
    }

    private fun customLabelSize() {
        val s = labelSettings()
        fun num(v: Int, hint: String) = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(v.toString())
            this.hint = hint
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val w = num(s.widthMm, tr("ширина", "width"))
        val h = num(s.heightMm, tr("высота", "height"))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(w)
            addView(TextView(this@MainActivity).apply { text = "  ×  " })
            addView(h)
        }
        AlertDialog.Builder(this)
            .setTitle(tr("Размер этикетки, мм", "Label size, mm"))
            .setView(padded(row))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val wv = w.text.toString().toIntOrNull()?.coerceIn(10, 115) ?: s.widthMm
                val hv = h.text.toString().toIntOrNull()?.coerceIn(10, 1000) ?: s.heightMm
                if (wv * LabelSettings.DOTS_PER_MM > LabelSettings.MAX_WIDTH_DOTS) {
                    toast(tr("Ширина обрезана до 108 мм — больше головка не печатает", "Width limited to 108 mm — the print head is no wider"))
                }
                labelPrefs.edit().putInt("w", wv).putInt("h", hv).apply()
                refreshLabelScreen()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showLabelAdvanced() {
        val p = labelPrefs
        fun num(value: Int, hint: String) = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(value.toString())
            this.hint = hint
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        fun small(text: String) = TextView(this).apply { this.text = text; setPadding((6 * dp).toInt(), 0, (6 * dp).toInt(), 0) }
        val spMedia = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf(tr("Этикетки с зазором", "Labels with gap"), tr("Сплошная лента", "Continuous roll"), tr("С чёрной меткой", "Black mark")))
            setSelection(p.getInt("media", 0).coerceIn(0, 2))
        }
        val spDensity = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                (0..15).map { tr("Насыщенность: $it", "Darkness: $it") })
            setSelection(p.getInt("density", 8).coerceIn(0, 15))
        }
        val cbDither = CheckBox(this).apply { text = tr("Сглаживание (для фото и серых оттенков)", "Dithering (for photos and grey shades)"); isChecked = p.getBoolean("dither", false) }
        val cbRotate = CheckBox(this).apply { text = tr("Перевернуть на 180°", "Rotate 180°"); isChecked = p.getBoolean("rot180", false) }
        val cbInvert = CheckBox(this).apply { text = tr("Инвертировать (если печатается негатив)", "Invert (if it prints a negative)"); isChecked = p.getBoolean("invert", false) }
        val etX = num(p.getInt("sx", 0), "X")
        val etY = num(p.getInt("sy", 0), "Y")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(tr("Бумага", "Media"))); addView(spMedia)
            addView(spDensity)
            addView(cbDither); addView(cbRotate); addView(cbInvert)
            addView(label(tr("Сдвиг изображения, мм (если печатает не по центру)", "Image offset, mm (if print is off-center)")))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(small("X")); addView(etX); addView(small("Y")); addView(etY)
            })
        }
        AlertDialog.Builder(this)
            .setTitle(tr("Настройки печати", "Print settings"))
            .setView(ScrollView(this).apply { addView(padded(box)) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                p.edit()
                    .putInt("media", spMedia.selectedItemPosition)
                    .putInt("density", spDensity.selectedItemPosition)
                    .putBoolean("dither", cbDither.isChecked)
                    .putBoolean("rot180", cbRotate.isChecked)
                    .putBoolean("invert", cbInvert.isChecked)
                    .putInt("sx", etX.text.toString().toIntOrNull() ?: 0)
                    .putInt("sy", etY.text.toString().toIntOrNull() ?: 0)
                    .apply()
                refreshLabelScreen()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Превью этикетки так, как её напечатает термопринтер: чёрно-белые точки, та же раскладка. */
    private fun updateLabelPreview() {
        val doc = document ?: return
        val items = labelItems()
        val counter = findViewById<TextView>(R.id.label_counter)
        if (items.isEmpty()) {
            labelPreview.setImageDrawable(null)
            counter.text = "0"
            return
        }
        previewIndex = previewIndex.coerceIn(0, items.size - 1)
        val (index, region) = items[previewIndex]
        counter.text = tr("Стр. ${index + 1} · ${previewIndex + 1} из ${items.size}",
            "P. ${index + 1} · ${previewIndex + 1} of ${items.size}")
        findViewById<View>(R.id.label_prev).alpha = if (previewIndex > 0) 1f else 0.35f
        findViewById<View>(R.id.label_next).alpha = if (previewIndex < items.size - 1) 1f else 0.35f
        val s = labelSettings()
        val size = doc.pageSizes[index]
        val pw = region?.width() ?: size.first.toFloat()
        val ph = region?.height() ?: size.second.toFloat()
        val rotate = labelRotate(s, pw, ph)
        val edits = session
        previewJob?.cancel()
        previewJob = lifecycleScope.launch {
            val (bmp, matrix) = doc.renderForPrint(index, max(s.widthDots, 1), max(s.heightDots, 1), rotate, region) ?: return@launch
            val c = Canvas(bmp)
            c.concat(matrix)
            EditRenderer.draw(c, edits, index)
            val mono = withContext(Dispatchers.Default) { Tspl.previewBitmap(bmp, s.dither) }
            bmp.recycle()
            labelPreview.setImageBitmap(mono)
        }
    }

    private fun startLabelPrint() {
        val btAdapter = getSystemService(BluetoothManager::class.java)?.adapter
        when {
            btAdapter == null -> { toast(tr("На устройстве нет Bluetooth", "This device has no Bluetooth")); return }
            !hasBtPermission() -> { btPermission.launch(Manifest.permission.BLUETOOTH_CONNECT); return }
            !btAdapter.isEnabled -> { toast(tr("Включите Bluetooth и повторите", "Turn on Bluetooth and try again")); return }
        }
        val printers = pairedPrinters()
        val savedAddr = labelPrefs.getString("addr", null)
        val printer = printers.firstOrNull { it.address == savedAddr } ?: printers.firstOrNull()
        if (printer == null) { showPrinterNotFound(); return }
        labelPrefs.edit().putString("addr", printer.address).apply()
        val pages = labelPages()
        if (pages.isEmpty()) { toast(tr("Не понял, какие страницы печатать", "Could not understand which pages to print")); return }
        runLabelJob(btAdapter!!, printer, labelSettings(), labelItems())
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun runLabelJob(
        adapter: android.bluetooth.BluetoothAdapter,
        device: BluetoothDevice,
        settings: LabelSettings,
        items: List<Pair<Int, RectF?>>
    ) {
        val doc = document ?: return
        val s = session
        lifecycleScope.launch {
            toast(tr("Подключение к принтеру…", "Connecting to the printer…"))
            val error = withContext(Dispatchers.IO) {
                try {
                    BluetoothPrinter.connect(adapter, device).use { socket ->
                        val out = socket.outputStream
                        BluetoothPrinter.write(out, Tspl.header(settings))
                        val w = settings.widthDots
                        val h = settings.heightDots
                        for ((n, item) in items.withIndex()) {
                            val (index, region) = item
                            val size = doc.pageSizes[index]
                            val pw = region?.width() ?: size.first.toFloat()
                            val ph = region?.height() ?: size.second.toFloat()
                            val rotate = labelRotate(settings, pw, ph)
                            val (bmp, matrix) = doc.renderForPrint(index, w, h, rotate, region)
                                ?: throw IOException(tr("документ закрыт", "document closed"))
                            // несохранённые правки дорисовываем в главном потоке (там живут кисти рендерера)
                            withContext(Dispatchers.Main) {
                                val c = Canvas(bmp)
                                c.concat(matrix)
                                EditRenderer.draw(c, s, index)
                                toast(tr("Печать: ${n + 1} из ${items.size}", "Printing: ${n + 1} of ${items.size}"))
                            }
                            BluetoothPrinter.write(out, Tspl.label(bmp, settings))
                            bmp.recycle()
                        }
                        // даём принтеру принять буфер, прежде чем рвать соединение
                        Thread.sleep(2000)
                    }
                    null
                } catch (e: Throwable) {
                    e.message ?: e.javaClass.simpleName
                }
            }
            toast(error?.let { tr("Ошибка печати: $it", "Print error: $it") } ?: tr("Отправлено на принтер", "Sent to the printer"))
        }
    }

    // --- выбор области печати

    private fun openCrop(page: Int) {
        if (document == null) return
        cropDraft = java.util.TreeMap(labelAreas.mapValues { RectF(it.value) })
        showScreen(Screen.CROP)
        showCropPage(page)
        toast(tr("Растяните рамку за углы или нарисуйте новую пальцем. Два пальца — увеличить", "Drag the frame corners or draw a new one. Two fingers to zoom"))
    }

    private fun showCropPage(index: Int) {
        val doc = document ?: return
        if (index < 0 || index >= doc.pageCount) return
        val (w, h) = doc.pageSizes[index]
        // своя область страницы, иначе — рамка с прошлой страницы на том же месте
        val initial = cropDraft[index] ?: lastCropRect?.let { cropView.fitted(it, w.toFloat(), h.toFloat()) }
        cropView.showPage(index, w, h, doc.cached(index), initial)
        cropView.saved = cropDraft.containsKey(index)
        updateCropLabel()
        cropPageLabel.text = tr("Стр. ${index + 1} из ${doc.pageCount}", "Page ${index + 1} of ${doc.pageCount}")
        if (doc.cached(index) == null) {
            lifecycleScope.launch {
                val width = min(max(cropView.width, resources.displayMetrics.widthPixels) * 3 / 2, 2048)
                val bmp = doc.render(index, width)
                if (cropView.page == index) cropView.setBitmap(bmp)
            }
        }
    }

    private fun updateCropLabel() {
        if (!::cropCount.isInitialized) return
        cropCount.text = if (cropDraft.isEmpty()) "" else tr("Обл.: ${cropDraft.size}", "Areas: ${cropDraft.size}")
    }

    /** Запомнить рамку текущей страницы; advance — сразу перейти к следующей странице. */
    private fun addCropArea(advance: Boolean) {
        val doc = document ?: return
        val page = cropView.page
        cropDraft[page] = RectF(cropView.crop)
        lastCropRect = RectF(cropView.crop)
        cropView.saved = true
        updateCropLabel()
        if (advance) {
            if (page + 1 < doc.pageCount) {
                showCropPage(page + 1)
                toast(tr("Стр. ${page + 1} добавлена. Отметьте область на следующей", "Page ${page + 1} added. Mark the area on the next one"))
            } else toast(tr("Стр. ${page + 1} добавлена. Это последняя страница", "Page ${page + 1} added. This is the last page"))
        }
    }

    /** Та же рамка на каждой странице — для одинаковых документов (накладные, акты). */
    private fun applyCropToAllPages() {
        val doc = document ?: return
        val r = RectF(cropView.crop)
        lastCropRect = RectF(r)
        for (i in 0 until doc.pageCount) {
            val (w, h) = doc.pageSizes[i]
            cropDraft[i] = cropView.fitted(r, w.toFloat(), h.toFloat())
        }
        cropView.saved = true
        updateCropLabel()
        toast(tr("Область добавлена на все страницы: ${doc.pageCount}", "Area added to all ${doc.pageCount} pages"))
    }

    /** Список выбранных областей: снять галочку — убрать из печати. */
    private fun showAreaList() {
        val entries = labelAreas.entries.toList()
        if (entries.isEmpty()) return
        val names = entries.map { (pg, r) ->
            tr("Стр. ${pg + 1} — ", "P. ${pg + 1} — ") +
                "%.0f×%.0f ".format(r.width() * CropView.MM_PER_PT, r.height() * CropView.MM_PER_PT) + tr("мм", "mm")
        }.toTypedArray()
        val checked = BooleanArray(entries.size) { true }
        AlertDialog.Builder(this)
            .setTitle(tr("Области для печати", "Areas to print"))
            .setMultiChoiceItems(names, checked) { _, i, v -> checked[i] = v }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                entries.forEachIndexed { i, e -> if (!checked[i]) labelAreas.remove(e.key) }
                if (labelAreas.isEmpty()) labelUseCrop = false
                refreshLabelScreen()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Выбор области всегда открывается с экрана этикетки — туда и возвращаемся. */
    private fun closeCrop() {
        showScreen(Screen.LABEL)
        refreshLabelScreen()
    }

    private fun confirmDiscard(action: () -> Unit) {
        if (session?.hasChanges != true) { action(); return }
        AlertDialog.Builder(this)
            .setTitle(tr("Есть несохранённые изменения", "You have unsaved changes"))
            .setMessage(tr("Если продолжить, правки пропадут.", "If you continue, your edits will be lost."))
            .setPositiveButton(tr("Не сохранять", "Discard")) { _, _ -> session = null; action() }
            .setNeutralButton(tr("Сохранить", "Save")) { _, _ -> startSave() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ мелочи

    private fun padded(v: View): View {
        val pad = (20 * resources.displayMetrics.density).toInt()
        return FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(v)
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    companion object {
        private const val KEY_LAST = "last"
        private const val KEY_PALETTE = "palette"
        private const val KEY_NIGHT = "night_mode"
        private val PALETTES = listOf("blue", "green", "teal", "orange", "red", "purple", "pink")
        @Suppress("unused") private val CENTER = Gravity.CENTER
    }
}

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
    private val toolButtons = HashMap<Tool, MaterialButton>()
    private lateinit var btnDelete: MaterialButton
    private lateinit var btnUndo: MaterialButton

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
    private var labelCrop: Pair<Int, RectF>? = null
    private var pendingApk: File? = null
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
        if (granted) showLabelDialog() else toast(tr("Без доступа к Bluetooth печать на принтер этикеток невозможна", "Label printing needs Bluetooth access"))
    }

    private val saveAs = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) saveTo(uri)
    }

    // ------------------------------------------------------------------ жизненный цикл

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.update(this)
        PDFBoxResourceLoader.init(applicationContext)
        EditRenderer.init(this)
        setContentView(R.layout.activity_main)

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
            }
        })
        pageLabel.setOnClickListener { showGoToPage() }
        recycler.onTap = { x, y -> handleTap(x, y) }
        emptyView.setOnClickListener { pickPdf.launch(arrayOf("application/pdf")) }

        editor.listener = this
        findViewById<View>(R.id.editor_prev).setOnClickListener { showEditorPage(editor.page - 1) }
        findViewById<View>(R.id.editor_next).setOnClickListener { showEditorPage(editor.page + 1) }
        findViewById<View>(R.id.editor_done).setOnClickListener { exitEditor() }
        buildToolbar()

        cropRoot = findViewById(R.id.crop_root)
        cropView = findViewById(R.id.crop_view)
        cropPageLabel = findViewById(R.id.crop_page)
        cropView.onChanged = { updateCropLabel() }
        findViewById<View>(R.id.crop_prev).setOnClickListener { showCropPage(cropView.page - 1) }
        findViewById<View>(R.id.crop_next).setOnClickListener { showCropPage(cropView.page + 1) }
        findViewById<View>(R.id.crop_cancel).setOnClickListener { closeCrop(); showLabelDialog() }
        findViewById<View>(R.id.crop_whole).setOnClickListener { cropView.selectWholePage() }
        findViewById<View>(R.id.crop_aspect).setOnClickListener {
            val p = getSharedPreferences("label", MODE_PRIVATE)
            cropView.matchAspect(p.getInt("w", 100), p.getInt("h", 150))
        }
        findViewById<View>(R.id.crop_done).setOnClickListener {
            labelCrop = cropView.page to RectF(cropView.crop)
            closeCrop()
            showLabelDialog(useCrop = true)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    cropRoot.visibility == View.VISIBLE -> { closeCrop(); showLabelDialog() }
                    editorRoot.visibility == View.VISIBLE -> exitEditor()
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

    override fun onResume() {
        super.onResume()
        // вернулись из настроек «Установка неизвестных приложений» — продолжаем установку
        val apk = pendingApk
        if (apk != null && Updater.canInstall(this)) {
            pendingApk = null
            Updater.install(this, apk)
        }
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
        recycler.adapter = PageAdapter(doc, lifecycleScope, { session }, { links })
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
            if (editorRoot.visibility == View.VISIBLE) hideEditor()
            document?.close()
            closePdDoc()
            document = doc
            currentUri = uri
            currentName = displayName(uri) ?: getString(R.string.app_name)
            session = EditSession(doc.pageSizes)
            links = null
            labelCrop = null
            if (cropRoot.visibility == View.VISIBLE) closeCrop()
            title = currentName
            emptyView.visibility = View.GONE
            recycler.resetZoom()

            val startPage = (page ?: prefs.getInt(pageKey(uri), 0)).coerceIn(0, doc.pageCount - 1)
            recycler.adapter = PageAdapter(doc, lifecycleScope, { session }, { links })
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
        menu.findItem(R.id.action_edit)?.isVisible = hasDoc
        menu.findItem(R.id.action_forms)?.isVisible = hasDoc
        menu.findItem(R.id.action_goto)?.isVisible = hasDoc
        menu.findItem(R.id.action_print)?.isVisible = hasDoc
        menu.findItem(R.id.action_label)?.isVisible = hasDoc
        menu.findItem(R.id.action_save)?.isVisible = session?.hasChanges == true
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_open -> { confirmDiscard { pickPdf.launch(arrayOf("application/pdf")) }; true }
        R.id.action_edit -> { enterEditor(currentPage()); true }
        R.id.action_forms -> { showForms(); true }
        R.id.action_save -> { startSave(); true }
        R.id.action_goto -> { showGoToPage(); true }
        R.id.action_print -> { printDocument(); true }
        R.id.action_update -> { checkForUpdates(manual = true); true }
        R.id.action_language -> { chooseLanguage(); true }
        R.id.action_label -> { printLabels(); true }
        else -> super.onOptionsItemSelected(item)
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
                        if (release.notes.isNotBlank()) append("\n\n").append(release.notes.trim())
                    })
                    .setPositiveButton(tr("Обновить", "Update")) { _, _ -> downloadUpdate(release) }
                    .setNeutralButton(tr("Пропустить", "Skip")) { _, _ -> Updater.skip(this@MainActivity, release.build) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun downloadUpdate(release: Updater.Release) {
        val progress = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(tr("Загрузка обновления…", "Downloading update…"))
            .setView(padded(progress))
            .create()
        dialog.setCancelable(false)
        dialog.show()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    Result.success(Updater.download(applicationContext, release) { pct ->
                        runOnUiThread {
                            if (pct >= 0) { progress.isIndeterminate = false; progress.progress = pct }
                        }
                    })
                } catch (e: Exception) { Result.failure(e) }
            }
            dialog.dismiss()
            val apk = result.getOrElse {
                toast(tr("Не удалось скачать: ${it.message ?: it.javaClass.simpleName}", "Download failed: ${it.message ?: it.javaClass.simpleName}"))
                return@launch
            }
            if (Updater.canInstall(this@MainActivity)) {
                Updater.install(this@MainActivity, apk)
            } else {
                pendingApk = apk
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(tr("Нужно разрешение", "Permission needed"))
                    .setMessage(tr("Android попросит разрешить этому приложению устанавливать обновления. ", "Android will ask you to allow this app to install updates. ") +
                        tr("Включите переключатель и вернитесь назад — установка начнётся сама.", "Turn the switch on and go back — the installation will start by itself."))
                    .setPositiveButton(tr("Открыть настройки", "Open settings")) { _, _ -> Updater.openInstallPermissionSettings(this@MainActivity) }
                    .setNegativeButton(android.R.string.cancel) { _, _ -> pendingApk = null }
                    .show()
            }
        }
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

    private fun buildToolbar() {
        fun button(label: String, onClick: () -> Unit) = MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (6 * resources.displayMetrics.density).toInt() }
            toolBar.addView(this)
        }
        fun toolButton(t: Tool, label: String) { toolButtons[t] = button(label) { setTool(t) } }

        toolButton(Tool.MOVE, tr("✋ Двигать", "✋ Move"))
        toolButton(Tool.PEN, tr("✏️ Ручка", "✏️ Pen"))
        toolButton(Tool.MARKER, tr("🖍 Маркер", "🖍 Highlighter"))
        toolButton(Tool.TEXT, tr("T Текст", "T Text"))
        toolButton(Tool.FIX_TEXT, tr("🩹 Исправить", "🩹 Fix text"))
        button(tr("✍️ Подпись", "✍️ Signature")) { signatureAction() }
        button(tr("🖼 Картинка", "🖼 Image")) { pickImage.launch("image/*") }
        button(tr("🎨 Цвет", "🎨 Color")) { chooseColor() }
        btnUndo = button(tr("↶ Отменить", "↶ Undo")) {
            session?.undo(); editor.select(null); editor.invalidate(); updateEditorButtons()
        }
        btnDelete = button(tr("🗑 Удалить", "🗑 Delete")) {
            val sel = editor.selected ?: return@button
            session?.remove(sel)
            editor.select(null)
            editor.invalidate()
            updateEditorButtons()
        }
        button(tr("📝 Формы", "📝 Forms")) { showForms() }
        button(tr("💾 Сохранить", "💾 Save")) { startSave() }
        button(tr("🖨 Печать", "🖨 Print")) { printDocument() }
        button(tr("🏷 Этикетка", "🏷 Label")) { printLabels() }
        setTool(Tool.MOVE)
    }

    private fun setTool(t: Tool) {
        editor.tool = t
        val active = ColorStateList.valueOf(Color.argb(60, 33, 150, 243))
        val none = ColorStateList.valueOf(Color.TRANSPARENT)
        toolButtons.forEach { (tool, b) -> b.backgroundTintList = if (tool == t) active else none }
        if (t == Tool.FIX_TEXT) toast(tr("Выделите пальцем старый текст — он будет закрашен, затем впишите новый", "Drag over the old text — it will be covered, then type the new text"))
    }

    private fun updateEditorButtons() {
        btnDelete.isEnabled = editor.selected != null
        btnUndo.isEnabled = session?.canUndo == true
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
            recycler.visibility = View.GONE
            pageLabel.visibility = View.GONE
            editorRoot.visibility = View.VISIBLE
            editorOpenedFlag = true
            supportActionBar?.hide()
            showEditorPage(page)
        }
    }

    private fun showEditorPage(index: Int) {
        val doc = document ?: return
        val s = session ?: return
        if (index < 0 || index >= doc.pageCount) return
        val (w, h) = doc.pageSizes[index]
        editor.showPage(index, w, h, doc.cached(index))
        editorPageLabel.text = getString(R.string.page_of, index + 1, doc.pageCount)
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
        editorOpenedFlag = false
        editor.select(null)
        editorRoot.visibility = View.GONE
        recycler.visibility = View.VISIBLE
        supportActionBar?.show()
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

    override fun onSelectionChanged(selected: Edit?) = updateEditorButtons()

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

    private fun chooseColor() {
        val names = arrayOf(tr("Чёрный", "Black"), tr("Синий", "Blue"), tr("Красный", "Red"), tr("Зелёный", "Green"), tr("Жёлтый", "Yellow"), tr("Белый", "White"))
        val colors = intArrayOf(
            Color.BLACK, Color.rgb(20, 60, 200), Color.rgb(211, 47, 47),
            Color.rgb(46, 125, 50), Color.rgb(255, 214, 0), Color.WHITE
        )
        val target = when (editor.tool) {
            Tool.PEN -> tr("ручки", "Pen")
            Tool.MARKER -> tr("маркера", "Highlighter")
            else -> tr("текста", "Text")
        }
        AlertDialog.Builder(this)
            .setTitle(tr("Цвет $target", "$target color"))
            .setItems(names) { _, i ->
                when (editor.tool) {
                    Tool.PEN -> editor.penColor = colors[i]
                    Tool.MARKER -> editor.markerColor = colors[i]
                    else -> {
                        textColor = colors[i]
                        (editor.selected as? TextEdit)?.let { t ->
                            val old = t.color
                            t.color = colors[i]
                            session?.pushUndo { t.color = old }
                            editor.invalidate()
                        }
                    }
                }
            }
            .show()
    }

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
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            btPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
            return
        }
        showLabelDialog()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun showLabelDialog(useCrop: Boolean = false) {
        val doc = document ?: return
        val btAdapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (btAdapter == null) { toast(tr("На устройстве нет Bluetooth", "This device has no Bluetooth")); return }
        if (!btAdapter.isEnabled) { toast(tr("Включите Bluetooth и повторите", "Turn on Bluetooth and try again")); return }
        val devices = try {
            btAdapter.bondedDevices.orEmpty().sortedByDescending { d ->
                val n = (d.name ?: "").lowercase()
                n.contains("xp") || n.contains("print") || n.contains("420")
            }
        } catch (e: SecurityException) { emptyList() }
        if (devices.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(tr("Принтер не найден", "Printer not found"))
                .setMessage(tr("Сначала подключите принтер в настройках телефона: Bluetooth → Поиск устройств → ", "First pair the printer in phone settings: Bluetooth → Pair new device → ") +
                    tr("выберите принтер (обычно «XP-420B» или «Printer»). PIN-код, если спросит: 0000 или 1234.", "choose the printer (usually “XP-420B” or “Printer”). PIN, if asked: 0000 or 1234."))
                .setPositiveButton(tr("Открыть настройки", "Open settings")) { _, _ ->
                    startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }

        val p = getSharedPreferences("label", MODE_PRIVATE)
        val dp = resources.displayMetrics.density
        fun num(value: Int, hint: String) = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(value.toString())
            this.hint = hint
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        fun row(vararg views: View) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            views.forEach { addView(it) }
        }
        fun small(text: String) = TextView(this).apply { this.text = text; setPadding((6 * dp).toInt(), 0, (6 * dp).toInt(), 0) }

        val savedAddr = p.getString("addr", null)
        val names = devices.map { d -> (try { d.name } catch (_: SecurityException) { null } ?: d.address) }
        val spDevice = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, names)
            setSelection(devices.indexOfFirst { it.address == savedAddr }.coerceAtLeast(0))
        }

        val etW = num(p.getInt("w", 100), tr("ширина", "width"))
        val etH = num(p.getInt("h", 150), tr("высота", "height"))
        val presets = listOf(100 to 150, 100 to 100, 100 to 70, 75 to 120, 58 to 40, 40 to 30)
        val spPreset = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf(tr("Готовые размеры…", "Presets…")) + presets.map { tr("${it.first}×${it.second} мм", "${it.first}×${it.second} mm") })
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, pos: Int, id: Long) {
                    if (pos > 0) { etW.setText(presets[pos - 1].first.toString()); etH.setText(presets[pos - 1].second.toString()) }
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            }
        }

        val mediaNames = listOf(tr("Этикетки с зазором", "Labels with gap"), tr("Сплошная лента", "Continuous roll"), tr("С чёрной меткой", "Black mark"))
        val spMedia = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, mediaNames)
            setSelection(p.getInt("media", 0).coerceIn(0, 2))
        }
        val etPages = EditText(this).apply {
            hint = tr("Все (или, например, 1-3,5)", "All (or e.g. 1-3,5)")
            setText(if (doc.pageCount == 1) "" else (currentPage() + 1).toString())
        }
        val etCopies = num(1, tr("копий", "copies"))
        val spDensity = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                (0..15).map { tr("Насыщенность: $it", "Darkness: $it") })
            setSelection(p.getInt("density", 8).coerceIn(0, 15))
        }
        val cbDither = CheckBox(this).apply { text = tr("Сглаживание (для фото и серых оттенков)", "Dithering (for photos and grey shades)"); isChecked = p.getBoolean("dither", false) }
        val cbRotate = CheckBox(this).apply { text = tr("Перевернуть на 180°", "Rotate 180°"); isChecked = p.getBoolean("rot180", false) }
        val cbInvert = CheckBox(this).apply { text = tr("Инвертировать (если печатается негатив)", "Invert (if it prints a negative)"); isChecked = p.getBoolean("invert", false) }
        val etShiftX = num(p.getInt("sx", 0), "X")
        val etShiftY = num(p.getInt("sy", 0), "Y")

        val crop = labelCrop
        val cbCrop = CheckBox(this).apply {
            text = if (crop == null) tr("Только выделенная область (не выбрана)", "Selected area only (none selected)")
                else tr("Только выделенная область: стр. ${crop.first + 1}, ", "Selected area only: p. ${crop.first + 1}, ") +
                    tr("%.0f×%.0f мм", "%.0f×%.0f mm").format(crop.second.width() * CropView.MM_PER_PT, crop.second.height() * CropView.MM_PER_PT)
            isEnabled = crop != null
            isChecked = crop != null && (useCrop || p.getBoolean("useCrop", false))
        }
        val pagesLabel = label(tr("Страницы", "Pages"))
        fun syncPages() {
            val v = if (cbCrop.isChecked) View.GONE else View.VISIBLE
            pagesLabel.visibility = v; etPages.visibility = v
        }
        cbCrop.setOnCheckedChangeListener { _, _ -> syncPages() }
        syncPages()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(cbCrop)
            addView(label(tr("Принтер", "Printer"))); addView(spDevice)
            addView(label(tr("Размер этикетки, мм", "Label size, mm"))); addView(row(etW, small("×"), etH)); addView(spPreset)
            addView(label(tr("Бумага", "Media"))); addView(spMedia)
            addView(pagesLabel); addView(etPages)
            addView(row(small(tr("Копий:", "Copies:")), etCopies))
            addView(spDensity)
            addView(cbDither); addView(cbRotate); addView(cbInvert)
            addView(label(tr("Сдвиг изображения, мм (если печатает не по центру)", "Image offset, mm (if print is off-center)")))
            addView(row(small("X"), etShiftX, small("Y"), etShiftY))
        }

        fun collect(): LabelSettings {
                val w = etW.text.toString().toIntOrNull()?.coerceIn(10, 115) ?: 100
                val h = etH.text.toString().toIntOrNull()?.coerceIn(10, 1000) ?: 150
                val settings = LabelSettings(
                    widthMm = w, heightMm = h,
                    media = LabelSettings.Media.values()[spMedia.selectedItemPosition],
                    density = spDensity.selectedItemPosition,
                    copies = etCopies.text.toString().toIntOrNull()?.coerceIn(1, 999) ?: 1,
                    dither = cbDither.isChecked,
                    rotate180 = cbRotate.isChecked,
                    invert = cbInvert.isChecked,
                    shiftXmm = etShiftX.text.toString().toIntOrNull() ?: 0,
                    shiftYmm = etShiftY.text.toString().toIntOrNull() ?: 0
                )
                p.edit()
                    .putString("addr", devices[spDevice.selectedItemPosition].address)
                    .putBoolean("useCrop", cbCrop.isChecked)
                    .putInt("w", w).putInt("h", h)
                    .putInt("media", spMedia.selectedItemPosition)
                    .putInt("density", settings.density)
                    .putBoolean("dither", settings.dither)
                    .putBoolean("rot180", settings.rotate180)
                    .putBoolean("invert", settings.invert)
                    .putInt("sx", settings.shiftXmm).putInt("sy", settings.shiftYmm)
                    .apply()
                return settings
        }

        AlertDialog.Builder(this)
            .setTitle(tr("Печать на принтер этикеток", "Print to label printer"))
            .setView(ScrollView(this).apply { addView(padded(box)) })
            .setPositiveButton(tr("Печать", "Print")) { _, _ ->
                val settings = collect()
                val device = devices[spDevice.selectedItemPosition]
                val region = if (cbCrop.isChecked) labelCrop else null
                val pages = if (region != null) listOf(region.first)
                    else parsePages(etPages.text.toString(), doc.pageCount)
                if (pages.isEmpty()) { toast(tr("Не понял, какие страницы печатать", "Could not understand which pages to print")); return@setPositiveButton }
                if (settings.widthMm * LabelSettings.DOTS_PER_MM > LabelSettings.MAX_WIDTH_DOTS) {
                    toast(tr("Ширина обрезана до 108 мм — больше головка не печатает", "Width limited to 108 mm — the print head is no wider"))
                }
                runLabelJob(btAdapter, device, settings, pages, region?.second)
            }
            .setNeutralButton(tr("Выбрать область", "Select area")) { _, _ ->
                collect()
                openCrop(labelCrop?.first ?: currentPage())
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun runLabelJob(
        adapter: android.bluetooth.BluetoothAdapter,
        device: BluetoothDevice,
        settings: LabelSettings,
        pages: List<Int>,
        region: RectF? = null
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
                        for ((n, index) in pages.withIndex()) {
                            val size = doc.pageSizes[index]
                            val pw = region?.width() ?: size.first.toFloat()
                            val ph = region?.height() ?: size.second.toFloat()
                            val labelLandscape = settings.widthMm > settings.heightMm
                            val pageLandscape = pw > ph
                            val rotate = settings.widthMm != settings.heightMm && pw != ph && labelLandscape != pageLandscape
                            val (bmp, matrix) = doc.renderForPrint(index, w, h, rotate, region)
                                ?: throw IOException(tr("документ закрыт", "document closed"))
                            // несохранённые правки дорисовываем в главном потоке (там живут кисти рендерера)
                            withContext(Dispatchers.Main) {
                                val c = Canvas(bmp)
                                c.concat(matrix)
                                EditRenderer.draw(c, s, index)
                                toast(tr("Печать: ${n + 1} из ${pages.size}", "Printing: ${n + 1} of ${pages.size}"))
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
        recycler.visibility = View.GONE
        pageLabel.visibility = View.GONE
        editorRoot.visibility = View.GONE
        cropRoot.visibility = View.VISIBLE
        supportActionBar?.hide()
        showCropPage(page)
        toast(tr("Растяните рамку за углы или нарисуйте новую пальцем. Два пальца — увеличить", "Drag the frame corners or draw a new one. Two fingers to zoom"))
    }

    private fun showCropPage(index: Int) {
        val doc = document ?: return
        if (index < 0 || index >= doc.pageCount) return
        val (w, h) = doc.pageSizes[index]
        val initial = labelCrop?.takeIf { it.first == index }?.second
        cropView.showPage(index, w, h, doc.cached(index), initial)
        cropPageLabel.text = getString(R.string.page_of, index + 1, doc.pageCount)
        if (doc.cached(index) == null) {
            lifecycleScope.launch {
                val width = min(max(cropView.width, resources.displayMetrics.widthPixels) * 3 / 2, 2048)
                val bmp = doc.render(index, width)
                if (cropView.page == index) cropView.setBitmap(bmp)
            }
        }
    }

    private fun updateCropLabel() {}

    private fun closeCrop() {
        cropRoot.visibility = View.GONE
        if (editor.session != null && editor.page >= 0 && editorWasOpen) {
            editorRoot.visibility = View.VISIBLE
        } else {
            recycler.visibility = View.VISIBLE
            updatePageLabel()
            supportActionBar?.show()
        }
    }

    private val editorWasOpen get() = editorOpenedFlag
    private var editorOpenedFlag = false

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
        @Suppress("unused") private val CENTER = Gravity.CENTER
    }
}

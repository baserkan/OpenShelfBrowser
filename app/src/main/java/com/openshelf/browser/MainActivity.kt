package com.openshelf.browser

import android.graphics.Bitmap
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.text.Editable
import android.text.InputType
import android.text.Spannable
import android.text.SpannableString
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import android.webkit.MimeTypeMap
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.setPadding
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private enum class MainSection { LIBRARY, OPDS_BROWSER, SETTINGS, LICENSES }

    private enum class BookSortCriterion {
        AUTHORS, DATE, HAS_COVER, ID, LANGUAGES, MODIFIED, PAGES, PUBLISHED,
        PUBLISHER, RATING, SERIES, SIZE, TAGS, TITLE
    }

    private var bookSortCriterion = BookSortCriterion.TITLE
    private var sortDescending = false
    private lateinit var drawer: LinearLayout
    private lateinit var scrim: View
    private lateinit var connectionStatus: TextView
    private val connectionLogEntries = mutableListOf<String>()
    private var connectionLogTextView: TextView? = null
    private var connectionLogScrollView: ScrollView? = null
    private lateinit var localFolderStatus: TextView
    private lateinit var folderPickerLauncher: ActivityResultLauncher<Uri?>
    private lateinit var connectButton: Button
    private lateinit var librarySpinner: Spinner
    private lateinit var searchField: EditText
    private lateinit var searchContainer: LinearLayout
    private lateinit var searchButton: ImageButton
    private lateinit var sortSpinner: Spinner
    private lateinit var sortDirectionButton: ImageButton
    private lateinit var viewModeButton: ImageButton
    private lateinit var booksScrollView: ScrollView
    private lateinit var bookRows: LinearLayout
    private lateinit var previousPageButton: Button
    private lateinit var pageIndicator: TextView
    private lateinit var nextPageButton: Button
    private lateinit var downloadButton: Button
    private lateinit var readButton: Button
    private lateinit var bulkDownloadButton: TextView
    private val selectedBooks = linkedMapOf<DownloadedBookKey, OpdsBook>()
    private val remotePageHistory = mutableListOf<RemotePageState>()
    private var remotePageIndex = 0
    private var remotePageGeneration = 0
    private var currentListingHref: String? = null
    private var remoteAllBooks: List<OpdsBook>? = null
    private var sortedRemoteBooks: List<OpdsBook>? = null
    private data class RemotePageState(
        val page: OpdsBooksPage,
        val bufferedBooks: List<OpdsBook>,
        val nextFeedHref: String?
    ) {
        val hasMore: Boolean
            get() = bufferedBooks.isNotEmpty() || nextFeedHref != null
    }
    private lateinit var downloadQueueStatus: TextView
    private val downloadQueue = mutableListOf<DownloadRequest>()
    private var activeDownload: DownloadRequest? = null
    private data class DownloadRequest(
        val book: OpdsBook,
        val acquisition: OpdsAcquisition,
        val folderUri: Uri,
        val serverBaseUrl: String,
        val key: DownloadedBookKey
    )
    private lateinit var navButton: TextView
    private lateinit var toolbarTitle: TextView
    private lateinit var toolbarControls: LinearLayout
    private lateinit var downloadActivityIndicator: LinearLayout
    private lateinit var downloadActivityLabel: TextView
    private lateinit var screenContainer: FrameLayout
    private lateinit var browseScreen: LinearLayout
    private lateinit var settingsScreen: ScrollView
    private lateinit var licensesScreen: ScrollView
    private var currentRemoteBooksPage: OpdsBooksPage? = null
    private var currentSection = MainSection.LIBRARY
    private var showingDetails = false
    private var drawerOpen = false
    private var isGridView = false
    private var isLocalLibrarySelected = false
    private var localLibraryBooks: List<OpdsBook> = emptyList()
    private var localLibrarySourceBooks: List<OpdsBook> = emptyList()
    private var localPageIndex = 0

    private var baseUrl: String? = null
    private var libraries: List<OpdsLibrary> = emptyList()
    private var selectedLibraryHref: String? = null
    private var nextBooksHref: String? = null
    private var previousBooksHref: String? = null
    private var currentPageStart = 1
    private var currentPageSize = 0
    private var totalBookCount: Int? = null
    private var currentLibraryBooksHref: String? = null
    private var currentSearchText = ""
    private var searchRunnable: Runnable? = null
    private var suppressSearchChanges = false
    private var currentBooksPage: OpdsBooksPage? = null
    private var currentDetailBook: OpdsBook? = null
    private var isLoadingBooks = false
    private val parser = OpdsParser()
    private val downloadedBooksDatabase by lazy { DownloadedBooksDatabase(this) }
    private val downloadedBookKeys = mutableSetOf<DownloadedBookKey>()
    private val downloadedBookRecords = mutableMapOf<String, DownloadedBookRecord>()
    private val coverCacheInProgress = mutableSetOf<DownloadedBookKey>()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val connectionExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val localIndexExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val downloadExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val coverExecutor: ExecutorService = Executors.newFixedThreadPool(COVER_DOWNLOAD_THREADS)
    private val settings by lazy {
        getSharedPreferences("opds_settings", MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        bookSortCriterion = settings.getString(KEY_SORT_CRITERION, null)
            ?.let { storedValue -> runCatching { BookSortCriterion.valueOf(storedValue) }.getOrNull() }
            ?: BookSortCriterion.TITLE
        sortDescending = settings.getBoolean(
            KEY_SORT_DESCENDING,
            bookSortCriterion == BookSortCriterion.DATE
        )

        folderPickerLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                }
                settings.edit().putString(KEY_LOCAL_FOLDER_URI, uri.toString()).apply()
                updateLocalFolderStatus(uri)
                refreshLocalBookIndex()
            }
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(250, 249, 246))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setBackgroundColor(Color.WHITE)
            elevation = dp(3).toFloat()
        }
        navButton = TextView(this).apply {
            text = "☰"
            textSize = 26f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(35, 47, 62))
            contentDescription = getString(R.string.open_settings)
            setPadding(dp(12))
            setOnClickListener {
                if (showingDetails) showBookList() else setDrawerOpen(true)
            }
        }
        toolbar.addView(navButton, LinearLayout.LayoutParams(dp(56), dp(56)))
        toolbarTitle = TextView(this).apply {
            textSize = 20f
            setTextColor(Color.rgb(35, 47, 62))
            setPadding(dp(8), 0, 0, 0)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        toolbar.addView(toolbarTitle, LinearLayout.LayoutParams(0, dp(56), 1f))
        downloadActivityLabel = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.rgb(75, 45, 105))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(4), 0, 0, 0)
        }
        downloadActivityIndicator = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.rgb(245, 239, 252))
            }
            visibility = View.GONE
            addView(
                android.widget.ProgressBar(
                    this@MainActivity,
                    null,
                    android.R.attr.progressBarStyleSmall
                ).apply {
                    isIndeterminate = true
                    contentDescription = getString(R.string.downloads_running)
                },
                LinearLayout.LayoutParams(dp(20), dp(20))
            )
            addView(downloadActivityLabel, LinearLayout.LayoutParams(dp(92), -2))
        }
        browseScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        librarySpinner = Spinner(this).apply {
            isEnabled = false
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                emptyList<String>()
            ).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    val library = libraries.getOrNull(position) ?: return
                    if (position != librarySpinner.selectedItemPosition) return
                    isLocalLibrarySelected = false
                    searchField.isEnabled = true
                    searchButton.isEnabled = true
                    if (selectedLibraryHref != library.href) {
                        selectedLibraryHref = library.href
                        baseUrl?.let { serverBaseUrl ->
                            settings.edit()
                                .putString(selectedLibraryPreferenceKey(serverBaseUrl), library.href)
                                .apply()
                        }
                        currentRemoteBooksPage = null
                        resetSearchForLibrary()
                        loadBooks(library)
                    }
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        searchField = EditText(this).apply {
            hint = getString(R.string.search_title_or_author)
            textSize = 15f
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            isEnabled = false
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    searchRunnable?.let(mainHandler::removeCallbacks)
                    startBookSearch(text.toString())
                    true
                } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (suppressSearchChanges) return
                    searchRunnable?.let(mainHandler::removeCallbacks)
                    val requestedText = s?.toString().orEmpty()
                    if (requestedText.isBlank()) {
                        startBookSearch("")
                    } else {
                        searchRunnable = Runnable { startBookSearch(requestedText) }
                        mainHandler.postDelayed(searchRunnable!!, SEARCH_DEBOUNCE_MS)
                    }
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        searchContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            alpha = 0f
            translationY = -dp(8).toFloat()
            visibility = View.GONE
            addView(searchField, LinearLayout.LayoutParams(0, dp(56), 1f))
            addView(TextView(this@MainActivity).apply {
                text = "×"
                textSize = 28f
                gravity = Gravity.CENTER
                contentDescription = getString(R.string.clear_search)
                setTextColor(Color.rgb(70, 75, 82))
                setPadding(dp(12))
                setOnClickListener {
                    searchField.setText("")
                    startBookSearch("")
                    hideSearchField()
                }
            }, LinearLayout.LayoutParams(dp(48), dp(56)))
        }
        browseScreen.addView(
            searchContainer,
            LinearLayout.LayoutParams(-1, dp(56)).apply {
                setMargins(dp(16), dp(4), dp(16), dp(4))
            }
        )
        searchButton = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_search)
            setBackgroundResource(android.R.drawable.list_selector_background)
            setPadding(dp(12))
            scaleType = ImageView.ScaleType.CENTER
            isEnabled = false
            contentDescription = getString(R.string.open_search)
            setOnClickListener { showSearchField() }
        }
        viewModeButton = ImageButton(this).apply {
            setBackgroundResource(android.R.drawable.list_selector_background)
            setPadding(dp(12))
            scaleType = ImageView.ScaleType.CENTER
            setOnClickListener {
                isGridView = !isGridView
                updateViewModeButton()
                currentBooksPage?.let { displayBooksPage(it, currentPageStart) }
            }
        }
        updateViewModeButton()
        val sortLabels = listOf(
            getString(R.string.sort_authors),
            getString(R.string.sort_date),
            getString(R.string.sort_has_cover),
            getString(R.string.sort_id),
            getString(R.string.sort_languages),
            getString(R.string.sort_modified),
            getString(R.string.sort_pages),
            getString(R.string.sort_published),
            getString(R.string.sort_publisher),
            getString(R.string.sort_rating),
            getString(R.string.sort_series),
            getString(R.string.sort_size),
            getString(R.string.sort_tags),
            getString(R.string.sort_title)
        )
        val sortCriteria = listOf(
            BookSortCriterion.AUTHORS, BookSortCriterion.DATE, BookSortCriterion.HAS_COVER,
            BookSortCriterion.ID, BookSortCriterion.LANGUAGES, BookSortCriterion.MODIFIED,
            BookSortCriterion.PAGES, BookSortCriterion.PUBLISHED, BookSortCriterion.PUBLISHER,
            BookSortCriterion.RATING, BookSortCriterion.SERIES, BookSortCriterion.SIZE,
            BookSortCriterion.TAGS, BookSortCriterion.TITLE
        )
        sortSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_item,
                sortLabels
            ).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(sortCriteria.indexOf(bookSortCriterion))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    val selected = sortCriteria.getOrNull(position) ?: return
                    if (bookSortCriterion == selected) return
                    bookSortCriterion = selected
                    sortDescending = selected == BookSortCriterion.DATE
                    settings.edit()
                        .putString(KEY_SORT_CRITERION, selected.name)
                        .putBoolean(KEY_SORT_DESCENDING, sortDescending)
                        .apply()
                    updateSortDirectionButton()
                    refreshCurrentBookSort()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        sortDirectionButton = ImageButton(this).apply {
            setBackgroundResource(android.R.drawable.list_selector_background)
            setPadding(dp(10))
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = getString(R.string.switch_sort_descending)
            setOnClickListener {
                sortDescending = !sortDescending
                settings.edit().putBoolean(KEY_SORT_DESCENDING, sortDescending).apply()
                updateSortDirectionButton()
                refreshCurrentBookSort()
            }
        }
        updateSortDirectionButton()
        toolbarControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            addView(librarySpinner, LinearLayout.LayoutParams(0, dp(56), 1f))
            addView(sortSpinner, LinearLayout.LayoutParams(0, dp(56), 1f))
            addView(sortDirectionButton, LinearLayout.LayoutParams(dp(40), dp(56)))
            addView(viewModeButton, LinearLayout.LayoutParams(dp(48), dp(56)))
            addView(searchButton, LinearLayout.LayoutParams(dp(48), dp(56)))
        }
        toolbar.addView(toolbarControls, LinearLayout.LayoutParams(0, dp(56), 1f))
        toolbar.addView(
            downloadActivityIndicator,
            LinearLayout.LayoutParams(-2, dp(40)).apply { marginStart = dp(4) }
        )
        content.addView(toolbar)

        bookRows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        previousPageButton = Button(this).apply {
            text = getString(R.string.previous_page)
            isEnabled = false
            setOnClickListener {
                if (isLocalLibrarySelected) {
                    showLocalLibraryPage(localPageIndex - 1)
                } else {
                    showRemotePage(remotePageIndex - 1)
                }
            }
        }
        pageIndicator = TextView(this).apply {
            text = ""
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(60, 65, 70))
            maxLines = 2
        }
        nextPageButton = Button(this).apply {
            text = getString(R.string.next_page)
            isEnabled = false
            setOnClickListener {
                if (isLocalLibrarySelected) {
                    showLocalLibraryPage(localPageIndex + 1)
                } else {
                    showRemotePage(remotePageIndex + 1)
                }
            }
        }
        val paginationBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(previousPageButton, LinearLayout.LayoutParams(0, dp(48), 1f))
            addView(pageIndicator, LinearLayout.LayoutParams(dp(170), dp(52)))
            addView(nextPageButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        browseScreen.addView(
            paginationBar,
            LinearLayout.LayoutParams(-1, dp(60)).apply {
                setMargins(dp(12), dp(4), dp(12), dp(4))
            }
        )
        booksScrollView = ScrollView(this).apply {
            isFillViewport = true
            addView(bookRows, FrameLayout.LayoutParams(-1, -2))
        }
        browseScreen.addView(booksScrollView, LinearLayout.LayoutParams(-1, 0, 1f))
        showBooksMessage(R.string.books_placeholder)
        screenContainer = FrameLayout(this).apply {
            addView(browseScreen, FrameLayout.LayoutParams(-1, -1))
        }
        bulkDownloadButton = TextView(this).apply {
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(13), dp(18), dp(13))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(Color.rgb(103, 45, 175))
            }
            elevation = dp(8).toFloat()
            visibility = View.GONE
            setOnClickListener { enqueueSelectedBooks() }
        }
        screenContainer.addView(
            bulkDownloadButton,
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, dp(18), dp(76))
            }
        )
        content.addView(screenContainer, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(content, FrameLayout.LayoutParams(-1, -1))

        scrim = View(this).apply {
            setBackgroundColor(0x66000000)
            alpha = 0f
            visibility = View.GONE
            setOnClickListener { setDrawerOpen(false) }
        }
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))

        drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            elevation = dp(12).toFloat()
        }
        val settingsContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }
        settingsContent.addView(TextView(this).apply {
            text = getString(R.string.server_settings_title)
            textSize = 20f
            setTextColor(Color.rgb(35, 47, 62))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }, LinearLayout.LayoutParams(-1, dp(72)))

        val hostField = addSettingField(
            settingsContent,
            getString(R.string.host_label),
            getString(R.string.host_hint),
            settings.getString(KEY_HOST, "").orEmpty(),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            fieldEms = 20
        )
        hostField.addTextChangedListener(settingsWatcher(KEY_HOST))

        val portField = addSettingField(
            settingsContent,
            getString(R.string.port_label),
            getString(R.string.port_hint),
            settings.getString(KEY_PORT, "").orEmpty(),
            InputType.TYPE_CLASS_NUMBER,
            fieldEms = 8
        )
        portField.addTextChangedListener(settingsWatcher(KEY_PORT))

        connectButton = Button(this).apply {
            text = getString(R.string.connect)
            setOnClickListener {
                connectToCatalog(hostField.text.toString(), portField.text.toString())
            }
        }
        settingsContent.addView(connectButton, LinearLayout.LayoutParams(-1, dp(48)))

        connectionStatus = TextView(this).apply {
            text = getString(R.string.connection_not_tested)
            textSize = 14f
            setTextColor(Color.rgb(105, 112, 120))
            gravity = Gravity.CENTER_VERTICAL
        }
        settingsContent.addView(connectionStatus, LinearLayout.LayoutParams(-1, dp(56)))

        Button(this).apply {
            text = getString(R.string.connection_log_button)
            setOnClickListener { showConnectionLog() }
        }.also { settingsContent.addView(it, LinearLayout.LayoutParams(-1, dp(48))) }

        settingsContent.addView(TextView(this).apply {
            text = getString(R.string.local_library_folder_title)
            textSize = 20f
            setTextColor(Color.rgb(35, 47, 62))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, dp(8))
        }, LinearLayout.LayoutParams(-1, dp(72)))

        Button(this).apply {
            text = getString(R.string.choose_local_folder)
            setOnClickListener {
                val savedUri = settings.getString(KEY_LOCAL_FOLDER_URI, null)?.let(Uri::parse)
                folderPickerLauncher.launch(savedUri)
            }
        }.also { settingsContent.addView(it, LinearLayout.LayoutParams(-1, dp(48))) }

        localFolderStatus = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.rgb(105, 112, 120))
            gravity = Gravity.TOP
            setTextIsSelectable(true)
            setPadding(0, dp(8), 0, dp(12))
        }
        settingsContent.addView(localFolderStatus, LinearLayout.LayoutParams(-1, -2))
        settings.getString(KEY_LOCAL_FOLDER_URI, null)?.let { savedUri ->
            updateLocalFolderStatus(Uri.parse(savedUri))
        } ?: localFolderStatus.setText(R.string.local_folder_not_selected)

        settingsScreen = ScrollView(this).apply {
            isFillViewport = true
            val settingsColumn = FrameLayout(this@MainActivity)
            val settingsWidth = minOf(dp(360), resources.displayMetrics.widthPixels - dp(32))
            settingsColumn.addView(
                settingsContent,
                FrameLayout.LayoutParams(settingsWidth, -2, Gravity.TOP or Gravity.START).apply {
                    marginStart = dp(16)
                }
            )
            addView(settingsColumn, FrameLayout.LayoutParams(-1, -2))
        }

        licensesScreen = createLicensesScreen()

        drawer.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 22f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.rgb(35, 47, 62))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), 0, dp(16), 0)
        }, LinearLayout.LayoutParams(-1, dp(76)))
        drawer.addView(View(this).apply {
            setBackgroundColor(Color.rgb(230, 230, 230))
        }, LinearLayout.LayoutParams(-1, dp(1)))
        addDrawerItem(R.string.navigation_library, MainSection.LIBRARY)
        addDrawerItem(R.string.navigation_opds, MainSection.OPDS_BROWSER)
        addDrawerItem(R.string.navigation_settings, MainSection.SETTINGS)
        addDrawerItem(R.string.navigation_licenses, MainSection.LICENSES)
        root.addView(drawer, FrameLayout.LayoutParams(dp(320), -1, Gravity.START))
        drawer.post { drawer.translationX = -drawer.width.toFloat() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (drawerOpen) {
                    setDrawerOpen(false)
                } else if (showingDetails) {
                    showBookList()
                } else if (currentSection != MainSection.LIBRARY) {
                    showSection(MainSection.LIBRARY)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
        setContentView(root)
        showSection(MainSection.LIBRARY)

        refreshLocalBookIndex()

        val savedHost = settings.getString(KEY_HOST, "").orEmpty()
        val savedPort = settings.getString(KEY_PORT, "").orEmpty()
        if (savedHost.isNotBlank() && savedPort.isNotBlank()) {
            connectToCatalog(savedHost, savedPort)
        }
    }

    private fun updateLocalFolderStatus(uri: Uri) {
        val documentId = runCatching {
            DocumentsContract.getTreeDocumentId(uri)
        }.getOrNull()
        val folderPath = documentId?.let { id ->
            if (':' !in id) {
                uri.toString()
            } else {
                val volume = id.substringBefore(':')
                val relativePath = id.substringAfter(':').trim('/')
                val rootPath = when {
                    volume.equals("primary", ignoreCase = true) -> "/storage/emulated/0"
                    volume.equals("raw", ignoreCase = true) -> ""
                    else -> "/storage/$volume"
                }
                when {
                    volume.equals("raw", ignoreCase = true) -> "/$relativePath".trimEnd('/')
                    relativePath.isBlank() -> rootPath
                    else -> "$rootPath/$relativePath"
                }
            }
        }?.takeIf(String::isNotBlank) ?: uri.toString()
        localFolderStatus.text = getString(R.string.local_folder_selected, folderPath)
    }

    private fun addSettingField(
        parent: LinearLayout,
        label: String,
        hint: String,
        value: String,
        inputType: Int,
        fieldEms: Int? = null
    ): EditText {
        parent.addView(TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(Color.rgb(60, 70, 80))
        }, LinearLayout.LayoutParams(-1, dp(28)))

        return EditText(this).apply {
            this.hint = hint
            setText(value)
            this.inputType = inputType
            textSize = 16f
            setSingleLine(true)
            setTextColor(Color.rgb(35, 47, 62))
            setHintTextColor(Color.rgb(130, 138, 146))
            fieldEms?.let(::setEms)
        }.also {
            parent.addView(
                it,
                LinearLayout.LayoutParams(if (fieldEms == null) -1 else -2, dp(56)).apply {
                    bottomMargin = dp(20)
                }
            )
        }
    }

    private fun connectToCatalog(hostInput: String, portInput: String) {
        val host = hostInput.trim()
        val port = portInput.toIntOrNull()
        if (host.isEmpty()) {
            logConnection(getString(R.string.connection_host_required))
            connectionStatus.setText(R.string.connection_host_required)
            return
        }
        if (port == null || port !in 1..65535) {
            logConnection(getString(R.string.connection_invalid_port))
            connectionStatus.setText(R.string.connection_invalid_port)
            return
        }

        logConnection(getString(R.string.connection_log_attempt, host, port))
        connectButton.isEnabled = false
        connectionStatus.setText(R.string.connection_checking)
        val formattedHost = if (host.contains(":") && !host.startsWith("[")) "[$host]" else host
        val requestedBaseUrl = "http://$formattedHost:$port/"
        connectionExecutor.execute {
            val result = runCatching {
                fetchXml(URL(requestedBaseUrl + "opds"), parser::parseCatalog)
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                connectButton.isEnabled = true
                val catalog = result.getOrNull()
                if (catalog == null) {
                    val error = result.exceptionOrNull()?.localizedMessage ?: getString(R.string.unknown_error)
                    logConnection(getString(R.string.connection_log_failed, error))
                    connectionStatus.text = getString(R.string.connection_failed, error)
                } else if (catalog.libraries.isEmpty()) {
                    logConnection(getString(R.string.connection_log_connected, host, port, 0))
                    resetSearchForLibrary()
                    baseUrl = requestedBaseUrl
                    libraries = emptyList()
                    selectedLibraryHref = null
                    currentRemoteBooksPage = null
                    isLocalLibrarySelected = false
                    searchField.isEnabled = false
                    searchButton.isEnabled = false
                    librarySpinner.adapter = ArrayAdapter(
                        this,
                        android.R.layout.simple_spinner_item,
                        emptyList<String>()
                    ).apply {
                        setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                    }
                    librarySpinner.isEnabled = false
                    if (currentSection == MainSection.OPDS_BROWSER) {
                        showBooksMessage(R.string.no_libraries_found)
                    }
                    connectionStatus.setText(R.string.no_libraries_found)
                } else {
                    logConnection(
                        getString(R.string.connection_log_connected, host, port, catalog.libraries.size)
                    )
                    resetSearchForLibrary()
                    baseUrl = requestedBaseUrl
                    libraries = catalog.libraries
                    selectedLibraryHref = null
                    currentRemoteBooksPage = null
                    librarySpinner.adapter = ArrayAdapter(
                        this,
                        android.R.layout.simple_spinner_item,
                        libraries.map(OpdsLibrary::name)
                    ).apply {
                        setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                    }
                    librarySpinner.isEnabled = true
                    searchField.isEnabled = true
                    searchButton.isEnabled = true
                    val selectedLibraryKey = selectedLibraryPreferenceKey(requestedBaseUrl)
                    val savedLibraryHref = settings.getString(selectedLibraryKey, null)
                    val selectedLibraryIndex = libraries.indexOfFirst { it.href == savedLibraryHref }
                        .takeIf { it >= 0 } ?: 0
                    val selectedLibrary = libraries[selectedLibraryIndex]
                    selectedLibraryHref = selectedLibrary.href
                    settings.edit().putString(selectedLibraryKey, selectedLibrary.href).apply()
                    librarySpinner.setSelection(selectedLibraryIndex, false)
                    loadBooks(selectedLibrary)
                    connectionStatus.text = getString(
                        R.string.libraries_loaded,
                        libraries.size
                    )
                }
            }
        }
    }

    private fun showSearchField() {
        if (!searchField.isEnabled || searchContainer.visibility == View.VISIBLE) return
        searchContainer.animate().cancel()
        searchContainer.visibility = View.VISIBLE
        searchContainer.alpha = 0f
        searchContainer.translationY = -dp(8).toFloat()
        searchContainer.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(220)
            .start()
        searchField.requestFocus()
        searchField.post {
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.showSoftInput(searchField, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideSearchField() {
        if (!::searchContainer.isInitialized || searchContainer.visibility != View.VISIBLE) return
        searchContainer.animate().cancel()
        searchField.clearFocus()
        getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(searchField.windowToken, 0)
        searchContainer.animate()
            .alpha(0f)
            .translationY(-dp(8).toFloat())
            .setDuration(180)
            .withEndAction {
                searchContainer.visibility = View.GONE
                searchContainer.translationY = -dp(8).toFloat()
            }
            .start()
    }

    private fun resetSearchForLibrary() {
        searchRunnable?.let(mainHandler::removeCallbacks)
        currentSearchText = ""
        suppressSearchChanges = true
        searchField.setText("")
        suppressSearchChanges = false
        hideSearchField()
    }

    private fun showLocalLibrary() {
        isLocalLibrarySelected = true
        selectedLibraryHref = null
        resetSearchForLibrary()
        searchField.isEnabled = true
        searchButton.isEnabled = true
        localLibrarySourceBooks = downloadedBookRecords.values
            .sortedBy { it.title.lowercase() }
            .map { record ->
                OpdsBook(
                    title = record.title,
                    authors = record.authors,
                    thumbnailHref = record.thumbnailHref,
                    coverHref = record.coverHref,
                    metadata = record.metadata,
                    acquisitions = emptyList(),
                    downloadedRecord = record
                )
            }
        localLibraryBooks = localLibrarySourceBooks
        if (localLibraryBooks.isEmpty()) {
            localPageIndex = 0
            totalBookCount = 0
            nextBooksHref = null
            previousBooksHref = null
            currentBooksPage = OpdsBooksPage(
                books = emptyList(),
                nextHref = null,
                previousHref = null,
                lastHref = null,
                startIndex = 1,
                itemsPerPage = LOCAL_LIBRARY_PAGE_SIZE,
                totalResults = 0
            )
            bookRows.removeAllViews()
            showBooksMessage(R.string.local_library_empty)
            pageIndicator.text = getString(R.string.book_count, 0)
            updatePaginationButtons()
        } else {
            showLocalLibraryPage(0)
        }
        scheduleMissingLocalCoverCache()
    }

    private fun showLocalLibraryPage(pageIndex: Int) {
        val pageCount = (localLibraryBooks.size + LOCAL_LIBRARY_PAGE_SIZE - 1) / LOCAL_LIBRARY_PAGE_SIZE
        localPageIndex = pageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        val start = localPageIndex * LOCAL_LIBRARY_PAGE_SIZE
        localLibraryBooks = sortBooks(localLibraryBooks)
        val books = localLibraryBooks.drop(start).take(LOCAL_LIBRARY_PAGE_SIZE)
        val page = OpdsBooksPage(
            books = books,
            nextHref = if (localPageIndex < pageCount - 1) LOCAL_LIBRARY_PAGE_HREF else null,
            previousHref = if (localPageIndex > 0) LOCAL_LIBRARY_PAGE_HREF else null,
            lastHref = null,
            startIndex = start + 1,
            itemsPerPage = LOCAL_LIBRARY_PAGE_SIZE,
            totalResults = localLibraryBooks.size
        )
        totalBookCount = localLibraryBooks.size
        displayBooksPage(page, start + 1)
    }

    private fun startBookSearch(input: String) {
        val terms = input.trim()
        if (terms.isBlank()) hideSearchField()
        if (terms == currentSearchText) return
        currentSearchText = terms
        totalBookCount = null
        if (isLocalLibrarySelected) {
            val searchTerms = terms.split(Regex("\\s+")).filter(String::isNotBlank)
            localLibraryBooks = if (searchTerms.isEmpty()) {
                localLibrarySourceBooks
            } else {
                localLibrarySourceBooks.filter { book ->
                    searchTerms.all { term ->
                        book.title.contains(term, ignoreCase = true) ||
                            book.authors.any { it.contains(term, ignoreCase = true) }
                    }
                }
            }
            showLocalLibraryPage(0)
            return
        }
        val href = if (terms.isBlank()) {
            currentLibraryBooksHref
        } else {
            buildCalibreSearchUrl(terms)
        } ?: return
        loadBooksPage(href, fallbackStart = 1)
    }

    private fun updateViewModeButton() {
        if (!::viewModeButton.isInitialized) return
        viewModeButton.setImageResource(
            if (isGridView) R.drawable.ic_view_grid else R.drawable.ic_view_list
        )
        viewModeButton.contentDescription = getString(
            if (isGridView) R.string.switch_to_list_view else R.string.switch_to_grid_view
        )
    }

    private fun updateSortDirectionButton() {
        if (!::sortDirectionButton.isInitialized) return
        sortDirectionButton.setImageResource(
            if (sortDescending) R.drawable.ic_sort_descending else R.drawable.ic_sort_ascending
        )
        sortDirectionButton.contentDescription = getString(
            if (sortDescending) R.string.switch_sort_ascending else R.string.switch_sort_descending
        )
    }

    private fun showBooksByAuthor(author: String) {
        hideSearchField()
        if (isLocalLibrarySelected) {
            resetSearchForLibrary()
            localLibrarySourceBooks = downloadedBookRecords.values
                .filter { record -> record.authors.any { it.equals(author, ignoreCase = true) } }
                .sortedBy { it.title.lowercase() }
                .map { record ->
                    OpdsBook(
                        title = record.title,
                        authors = record.authors,
                        thumbnailHref = record.thumbnailHref,
                        coverHref = record.coverHref,
                        metadata = record.metadata,
                        acquisitions = emptyList(),
                        downloadedRecord = record
                    )
                }
            localLibraryBooks = localLibrarySourceBooks
            isGridView = false
            updateViewModeButton()
            showLocalLibraryPage(0)
            showBookList()
            return
        }

        var escapedAuthor = author.replace("\\", "\\\\").replace("\"", "\\\"")
        if (author.firstOrNull() in setOf('=', '~', '^')) {
            escapedAuthor = "\\" + escapedAuthor
        }
        val quotedAuthor = "\"" + escapedAuthor + "\""
        val serverBaseUrl = baseUrl ?: return
        val searchEndpoint = URL(URL(serverBaseUrl), "opds/search").toString()
        val uriBuilder = Uri.parse(searchEndpoint).buildUpon()
            .appendPath("author:$quotedAuthor")
        val libraryUri = selectedLibraryHref
            ?.let { URL(URL(serverBaseUrl), it).toString() }
            ?.let(Uri::parse)
        libraryUri?.getQueryParameter("library_id")
            ?.takeIf(String::isNotBlank)
            ?.let { uriBuilder.appendQueryParameter("library_id", it) }

        currentSearchText = author
        totalBookCount = null
        suppressSearchChanges = true
        searchField.setText(author)
        suppressSearchChanges = false
        isGridView = false
        updateViewModeButton()
        showBookList()
        loadBooksPage(uriBuilder.build().toString(), fallbackStart = 1)
    }

    private fun buildCalibreSearchUrl(input: String): String {
        val serverBaseUrl = baseUrl ?: return ""
        val expression = input.split(Regex("\\s+"))
            .filter(String::isNotBlank)
            .joinToString(" and ") { term ->
                var escaped = term.replace("\\", "\\\\").replace("\"", "\\\"")
                if (term.firstOrNull() in setOf('=', '~', '^')) {
                    escaped = "\\" + escaped
                }
                val quoted = "\"" + escaped + "\""
                "(title:" + quoted + " or author:" + quoted + ")"
            }
        val searchEndpoint = URL(URL(serverBaseUrl), "opds/search").toString()
        val uriBuilder = Uri.parse(searchEndpoint).buildUpon()
            .appendPath(expression)
        val libraryUri = selectedLibraryHref
            ?.let { URL(URL(serverBaseUrl), it).toString() }
            ?.let(Uri::parse)
        val libraryId = libraryUri?.getQueryParameter("library_id")
        if (!libraryId.isNullOrBlank()) {
            uriBuilder.appendQueryParameter("library_id", libraryId)
        }
        return uriBuilder.build().toString()
    }

    private fun loadBooks(library: OpdsLibrary) {

        val serverBaseUrl = baseUrl ?: return
        val requestGeneration = resetRemotePages()
        currentListingHref = null
        currentLibraryBooksHref = null
        if (currentSection == MainSection.OPDS_BROWSER) {
            resetBookList(R.string.loading_books)
        }
        connectionStatus.setText(R.string.loading_books)

        connectionExecutor.execute {
            val result = runCatching {
                val libraryFeedUrl = URL(URL(serverBaseUrl), library.href)
                val catalog = fetchXml(libraryFeedUrl, parser::parseCatalog)
                val booksHref = catalog.allBooksHref
                    ?: throw IOException(getString(R.string.book_feed_not_found))
                val firstFeedPage = fetchBooksPageWithTotal(serverBaseUrl, booksHref)
                booksHref to fetchAggregatedRemotePage(
                    serverBaseUrl,
                    startIndex = 1,
                    firstFeedPage = firstFeedPage
                )
            }

            mainHandler.post {
                if (isFinishing || isDestroyed || selectedLibraryHref != library.href ||
                    remotePageGeneration != requestGeneration
                ) {
                    return@post
                }
                val resultPair = result.getOrNull()
                if (resultPair == null) {
                    if (currentSection == MainSection.OPDS_BROWSER) {
                        showBooksMessage(
                            R.string.connection_failed,
                            result.exceptionOrNull()?.localizedMessage ?: getString(R.string.unknown_error)
                        )
                    }
                    connectionStatus.text = getString(
                        R.string.connection_failed,
                        result.exceptionOrNull()?.localizedMessage ?: getString(R.string.unknown_error)
                    )
                } else {
                    currentListingHref = resultPair.first
                    currentLibraryBooksHref = resultPair.first
                    remotePageHistory.add(resultPair.second)
                    remotePageIndex = 0
                    if (bookSortCriterion != BookSortCriterion.TITLE || sortDescending) {
                        loadRemoteBooksForSort()
                    } else {
                        displayRemotePage(0)
                    }
                }
            }
        }
    }

    private fun fetchBooksPageWithTotal(serverBaseUrl: String, href: String): OpdsBooksPage {
        val currentUrl = URL(URL(serverBaseUrl), href)
        val page = fetchXml(currentUrl, parser::parseBooksPage)
        if (page.totalResults != null || page.lastHref.isNullOrBlank()) return page

        val lastUrl = URL(URL(serverBaseUrl), page.lastHref)
        val lastPage = if (currentUrl.toExternalForm() == lastUrl.toExternalForm()) {
            page
        } else {
            fetchXml(lastUrl, parser::parseBooksPage)
        }
        val lastOffset = Uri.parse(lastUrl.toString()).getQueryParameter("offset")?.toIntOrNull()
        val total = lastOffset?.plus(lastPage.books.size)
            ?: lastPage.startIndex?.let { it + lastPage.books.size - 1 }
        return page.copy(totalResults = total)
    }

    private fun loadBooksPage(href: String, fallbackStart: Int) {
        val serverBaseUrl = baseUrl ?: return
        val libraryHref = selectedLibraryHref ?: return
        if (isLoadingBooks) return

        val requestGeneration = resetRemotePages()
        currentListingHref = href
        isLoadingBooks = true
        previousPageButton.isEnabled = false
        nextPageButton.isEnabled = false
        pageIndicator.setText(R.string.loading_books)
        connectionExecutor.execute {
            val result = runCatching {
                val firstFeedPage = fetchBooksPageWithTotal(serverBaseUrl, href)
                fetchAggregatedRemotePage(
                    serverBaseUrl,
                    startIndex = fallbackStart,
                    firstFeedPage = firstFeedPage
                )
            }
            mainHandler.post {
                if (isFinishing || isDestroyed || selectedLibraryHref != libraryHref ||
                    remotePageGeneration != requestGeneration
                ) {
                    return@post
                }
                isLoadingBooks = false
                val pageState = result.getOrNull()
                if (pageState == null) {
                    val errorMessage = result.exceptionOrNull()?.localizedMessage
                        ?: getString(R.string.unknown_error)
                    if (currentSearchText.isNotBlank() && errorMessage.contains("HTTP 404")) {
                        if (currentSection == MainSection.OPDS_BROWSER) {
                            showBooksMessage(R.string.no_books_found)
                            pageIndicator.text = getString(R.string.book_count, 0)
                        }
                        connectionStatus.setText(R.string.no_books_found)
                    } else {
                        updatePaginationButtons()
                        connectionStatus.text = getString(R.string.connection_failed, errorMessage)
                    }
                } else {
                    remotePageHistory.add(pageState)
                    remotePageIndex = 0
                    if (bookSortCriterion != BookSortCriterion.TITLE || sortDescending) {
                        loadRemoteBooksForSort()
                    } else {
                        displayRemotePage(0)
                    }
                }
            }
        }
    }

    private fun resetRemotePages(): Int {
        remotePageGeneration++
        remotePageHistory.clear()
        remotePageIndex = 0
        remoteAllBooks = null
        sortedRemoteBooks = null
        return remotePageGeneration
    }

    private fun fetchAggregatedRemotePage(
        serverBaseUrl: String,
        startIndex: Int,
        firstFeedPage: OpdsBooksPage? = null,
        bufferedBooks: List<OpdsBook> = emptyList(),
        initialNextHref: String? = null,
        initialTotalResults: Int? = null
    ): RemotePageState {
        val collectedBooks = bufferedBooks.toMutableList()
        var nextFeedHref = initialNextHref
        var totalResults = initialTotalResults

        if (firstFeedPage != null) {
            collectedBooks.addAll(firstFeedPage.books)
            nextFeedHref = firstFeedPage.nextHref
            totalResults = firstFeedPage.totalResults
        }

        val visitedHrefs = mutableSetOf<String>()
        var requests = 0
        while (collectedBooks.size < APP_PAGE_SIZE && !nextFeedHref.isNullOrBlank()) {
            if (!visitedHrefs.add(nextFeedHref) || requests++ >= MAX_FEED_PAGES_PER_APP_PAGE) {
                nextFeedHref = null
                break
            }
            val feedPage = fetchXml(
                URL(URL(serverBaseUrl), nextFeedHref),
                parser::parseBooksPage
            )
            totalResults = totalResults ?: feedPage.totalResults
            if (feedPage.books.isEmpty()) {
                nextFeedHref = null
                break
            }
            collectedBooks.addAll(feedPage.books)
            nextFeedHref = feedPage.nextHref
        }

        if (totalResults == null && nextFeedHref == null) {
            totalResults = startIndex + collectedBooks.size - 1
        }
        return RemotePageState(
            page = OpdsBooksPage(
                books = collectedBooks.take(APP_PAGE_SIZE),
                nextHref = null,
                previousHref = null,
                lastHref = null,
                startIndex = startIndex,
                itemsPerPage = APP_PAGE_SIZE,
                totalResults = totalResults
            ),
            bufferedBooks = collectedBooks.drop(APP_PAGE_SIZE),
            nextFeedHref = nextFeedHref
        )
    }

    private fun refreshCurrentBookSort() {
        if (isLoadingBooks) return
        if (isLocalLibrarySelected) {
            showLocalLibraryPage(localPageIndex)
            return
        }
        val allBooks = remoteAllBooks
        if (allBooks != null) {
            sortedRemoteBooks = sortBooks(allBooks)
            showRemotePage(remotePageIndex)
        } else if (currentBooksPage != null && currentListingHref != null) {
            loadRemoteBooksForSort()
        } else {
            currentBooksPage?.let { displayBooksPage(it, currentPageStart) }
        }
    }

    private fun loadRemoteBooksForSort() {
        if (isLoadingBooks) return
        val serverBaseUrl = baseUrl ?: return
        val feedHref = currentListingHref ?: return
        val libraryHref = selectedLibraryHref ?: return
        val requestedPageIndex = remotePageIndex
        val requestGeneration = ++remotePageGeneration
        isLoadingBooks = true
        previousPageButton.isEnabled = false
        nextPageButton.isEnabled = false
        pageIndicator.setText(R.string.loading_books)

        connectionExecutor.execute {
            val result = runCatching { fetchAllRemoteBooks(serverBaseUrl, feedHref) }
            mainHandler.post {
                if (isFinishing || isDestroyed || selectedLibraryHref != libraryHref ||
                    remotePageGeneration != requestGeneration
                ) {
                    return@post
                }
                isLoadingBooks = false
                val allBooks = result.getOrNull()
                if (allBooks == null) {
                    connectionStatus.text = getString(
                        R.string.connection_failed,
                        result.exceptionOrNull()?.localizedMessage ?: getString(R.string.unknown_error)
                    )
                    updatePaginationButtons()
                    return@post
                }
                remoteAllBooks = allBooks
                sortedRemoteBooks = sortBooks(allBooks)
                remotePageHistory.clear()
                val pageCount = (allBooks.size + APP_PAGE_SIZE - 1) / APP_PAGE_SIZE
                remotePageIndex = requestedPageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
                showRemotePage(remotePageIndex)
            }
        }
    }

    private fun fetchAllRemoteBooks(serverBaseUrl: String, feedHref: String): List<OpdsBook> {
        var page = fetchBooksPageWithTotal(serverBaseUrl, feedHref)
        val books = page.books.toMutableList()
        var totalResults = page.totalResults
        var nextHref = page.nextHref
        var pageCount = 1
        val visitedHrefs = mutableSetOf(URL(URL(serverBaseUrl), feedHref).toExternalForm())

        while (!nextHref.isNullOrBlank() && (totalResults == null || books.size < totalResults)) {
            if (pageCount++ >= MAX_SORT_FEED_PAGES) {
                throw IOException("OPDS sort exceeded the feed page limit")
            }
            val nextUrl = URL(URL(serverBaseUrl), nextHref)
            if (!visitedHrefs.add(nextUrl.toExternalForm())) {
                throw IOException("OPDS feed pagination loop detected while sorting")
            }
            page = fetchXml(nextUrl, parser::parseBooksPage)
            if (totalResults == null) totalResults = page.totalResults
            if (page.books.isEmpty()) break
            books.addAll(page.books)
            nextHref = page.nextHref
        }

        if (totalResults != null && books.size < totalResults) {
            throw IOException("OPDS feed ended after ${books.size} of $totalResults books")
        }
        return books.distinctBy { book ->
            book.metadata.firstOrNull { it.name.equals("ID", ignoreCase = true) }?.value
                ?: (book.title + book.authors.joinToString())
        }
    }

    private fun showRemotePage(pageIndex: Int) {
        if (isLoadingBooks || pageIndex < 0) return
        val globallySortedBooks = sortedRemoteBooks
        if (globallySortedBooks != null) {
            val pageCount = (globallySortedBooks.size + APP_PAGE_SIZE - 1) / APP_PAGE_SIZE
            val selectedPage = pageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
            remotePageIndex = selectedPage
            val start = selectedPage * APP_PAGE_SIZE
            val page = OpdsBooksPage(
                books = globallySortedBooks.drop(start).take(APP_PAGE_SIZE),
                nextHref = if (selectedPage < pageCount - 1) REMOTE_PAGE_LINK else null,
                previousHref = if (selectedPage > 0) REMOTE_PAGE_LINK else null,
                lastHref = null,
                startIndex = start + 1,
                itemsPerPage = APP_PAGE_SIZE,
                totalResults = globallySortedBooks.size
            )
            displayBooksPage(page, start + 1, isLocalPage = false)
            return
        }
        if (pageIndex < remotePageHistory.size) {
            remotePageIndex = pageIndex
            displayRemotePage(pageIndex)
            return
        }
        val lastPage = remotePageHistory.lastOrNull() ?: return
        if (pageIndex != remotePageHistory.size || !lastPage.hasMore) return
        val serverBaseUrl = baseUrl ?: return
        val libraryHref = selectedLibraryHref ?: return
        val requestGeneration = remotePageGeneration
        val nextStartIndex = (lastPage.page.startIndex ?: 1) + lastPage.page.books.size
        isLoadingBooks = true
        previousPageButton.isEnabled = false
        nextPageButton.isEnabled = false
        pageIndicator.setText(R.string.loading_books)

        connectionExecutor.execute {
            val result = runCatching {
                fetchAggregatedRemotePage(
                    serverBaseUrl = serverBaseUrl,
                    startIndex = nextStartIndex,
                    bufferedBooks = lastPage.bufferedBooks,
                    initialNextHref = lastPage.nextFeedHref,
                    initialTotalResults = lastPage.page.totalResults
                )
            }
            mainHandler.post {
                if (isFinishing || isDestroyed || selectedLibraryHref != libraryHref ||
                    remotePageGeneration != requestGeneration
                ) {
                    return@post
                }
                isLoadingBooks = false
                val nextPage = result.getOrNull()
                if (nextPage == null) {
                    updatePaginationButtons()
                    connectionStatus.text = getString(
                        R.string.connection_failed,
                        result.exceptionOrNull()?.localizedMessage ?: getString(R.string.unknown_error)
                    )
                } else {
                    remotePageHistory.add(nextPage)
                    remotePageIndex = pageIndex
                    displayRemotePage(pageIndex)
                }
            }
        }
    }

    private fun displayRemotePage(pageIndex: Int) {
        val state = remotePageHistory.getOrNull(pageIndex) ?: return
        val hasNext = state.hasMore || pageIndex < remotePageHistory.lastIndex
        val page = state.page.copy(
            nextHref = if (hasNext) REMOTE_PAGE_LINK else null,
            previousHref = if (pageIndex > 0) REMOTE_PAGE_LINK else null
        )
        displayBooksPage(page, page.startIndex ?: 1, isLocalPage = false)
    }

    private fun sortBooks(books: List<OpdsBook>): List<OpdsBook> =
        books.sortedWith { left, right ->
            if (bookSortCriterion == BookSortCriterion.HAS_COVER) {
                val coverOrder = (right.coverHref != null || right.thumbnailHref != null)
                    .compareTo(left.coverHref != null || left.thumbnailHref != null)
                if (coverOrder != 0) {
                    return@sortedWith if (sortDescending) -coverOrder else coverOrder
                }
            } else {
                val leftValue = bookSortValue(left)
                val rightValue = bookSortValue(right)
                if (leftValue == null && rightValue != null) return@sortedWith 1
                if (leftValue != null && rightValue == null) return@sortedWith -1
                val valueOrder = when {
                    leftValue == null || rightValue == null -> 0
                    leftValue.toDoubleOrNull() != null && rightValue.toDoubleOrNull() != null ->
                        leftValue.toDouble().compareTo(rightValue.toDouble())
                    else -> leftValue.compareTo(rightValue, ignoreCase = true)
                }
                if (valueOrder != 0) {
                    return@sortedWith if (sortDescending) -valueOrder else valueOrder
                }
            }
            val titleOrder = left.title.compareTo(right.title, ignoreCase = true)
            titleOrder
        }

    private fun bookSortValue(book: OpdsBook): String? {
        fun field(vararg names: String): String? = book.metadata
            .firstOrNull { metadata -> names.any { metadata.name.equals(it, ignoreCase = true) } }
            ?.value?.takeIf(String::isNotBlank)

        return when (bookSortCriterion) {
            BookSortCriterion.AUTHORS -> book.authors.joinToString().takeIf(String::isNotBlank)
            BookSortCriterion.DATE -> field("Added", "Date")
            BookSortCriterion.HAS_COVER -> null
            BookSortCriterion.ID -> field("ID")
            BookSortCriterion.LANGUAGES -> field("Languages", "Language")
            BookSortCriterion.MODIFIED -> field("Updated", "Modified")
            BookSortCriterion.PAGES -> field("Pages", "Page count", "Page")
                ?.filter { it.isDigit() || it == '.' }?.takeIf(String::isNotBlank)
            BookSortCriterion.PUBLISHED -> field("Publication date", "Published", "Pubdate")
            BookSortCriterion.PUBLISHER -> field("Publisher")
            BookSortCriterion.RATING -> field("Rating")
                ?.filter { it.isDigit() || it == '.' }?.takeIf(String::isNotBlank)
            BookSortCriterion.SERIES -> field("Series")
            BookSortCriterion.SIZE -> book.acquisitions.mapNotNull { it.sizeBytes }
                .maxOrNull()?.toString() ?: field("File size", "Size")
                    ?.filter { it.isDigit() || it == '.' }?.takeIf(String::isNotBlank)
            BookSortCriterion.TAGS -> book.metadata
                .filter { it.name.equals("Category", ignoreCase = true) || it.name.equals("Tags", ignoreCase = true) }
                .joinToString { it.value }.takeIf(String::isNotBlank)
            BookSortCriterion.TITLE -> book.title
        }
    }

    private fun displayBooksPage(
        page: OpdsBooksPage,
        fallbackStart: Int,
        isLocalPage: Boolean = isLocalLibrarySelected
    ) {
        val sortedBooks = sortBooks(page.books)
        val sortedPage = page.copy(books = sortedBooks)
        if (!isLocalPage) {
            currentRemoteBooksPage = sortedPage
            if (currentSection != MainSection.OPDS_BROWSER || showingDetails) return
        }
        bookRows.removeAllViews()
        if (isGridView) {
            addBookGrid(sortedBooks)
        } else {
            sortedBooks.forEach(::addBookRow)
        }
        currentBooksPage = sortedPage
        nextBooksHref = page.nextHref
        previousBooksHref = page.previousHref
        currentPageStart = page.startIndex ?: fallbackStart
        currentPageSize = page.books.size
        page.totalResults?.let { totalBookCount = it }
        if (page.books.isEmpty()) totalBookCount = 0
        isLoadingBooks = false
        booksScrollView.scrollTo(0, 0)

        if (page.books.isEmpty()) {
            showBooksMessage(R.string.no_books_found)
        }
        val endIndex = currentPageStart + page.books.size - 1
        pageIndicator.text = if (page.books.isEmpty()) {
            getString(R.string.book_count, 0)
        } else {
            totalBookCount?.let {
                getString(R.string.page_range, currentPageStart, endIndex, it)
            } ?: getString(R.string.page_range_without_total, currentPageStart, endIndex)
        }
        updatePaginationButtons()
        connectionStatus.text = getString(R.string.books_loaded, page.books.size)
    }

    private fun updatePaginationButtons() {
        previousPageButton.isEnabled = !isLoadingBooks && previousBooksHref != null
        nextPageButton.isEnabled = !isLoadingBooks && nextBooksHref != null
    }

    private fun addBookRow(book: OpdsBook) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(dp(12), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(if (isBookSelected(book)) Color.rgb(239, 232, 250) else Color.rgb(247, 248, 242))
                setStroke(
                    if (isBookSelected(book)) dp(2) else dp(1),
                    if (isBookSelected(book)) Color.rgb(103, 45, 175) else Color.rgb(225, 227, 220)
                )
            }
            elevation = dp(2).toFloat()
            setOnClickListener { onBookItemTapped(book) }
            setOnLongClickListener {
                toggleBookSelection(book)
                true
            }
        }
        val cover = ImageView(this).apply {
            contentDescription = book.title
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.rgb(232, 233, 235))
            }
            clipToOutline = true
            val thumbnailHref = book.thumbnailHref ?: book.coverHref
            thumbnailHref?.let { href ->
                tag = href
                loadCoverAsync(this, baseUrl, href)
            }
            setOnClickListener { onBookItemTapped(book) }
            setOnLongClickListener {
                toggleBookSelection(book)
                true
            }
        }
        val coverFrame = FrameLayout(this).apply {
            addView(cover, FrameLayout.LayoutParams(-1, -1))
            if (currentSection == MainSection.OPDS_BROWSER && isBookDownloaded(book)) {
                addView(TextView(this@MainActivity).apply {
                    text = "✓"
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.rgb(57, 112, 54))
                    }
                }, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP or Gravity.END).apply {
                    setMargins(0, dp(6), dp(6), 0)
                })
            }
        }
        row.addView(coverFrame, LinearLayout.LayoutParams(dp(90), dp(130)))

        val textColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, 0, 0)
        }
        textColumn.addView(TextView(this).apply {
            text = book.title
            textSize = 16f
            setTextColor(Color.rgb(35, 47, 62))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2))

        val authors = book.metadata.firstOrNull { it.name.equals("Authors", ignoreCase = true) }
            ?.value
        if (!authors.isNullOrBlank()) {
            textColumn.addView(TextView(this).apply {
                text = authors
                textSize = 14f
                setTextColor(Color.rgb(90, 98, 108))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, 0)
            }, LinearLayout.LayoutParams(-1, -2))
        }

        val metadataChips = buildList {
            book.metadata.firstOrNull {
                it.name.equals("Publication date", ignoreCase = true) ||
                    it.name.equals("Date", ignoreCase = true)
            }?.value?.let(::add)
            book.metadata.firstOrNull { it.name.equals("Available formats", ignoreCase = true) }
                ?.value?.split(",")?.map(String::trim)?.filter(String::isNotBlank)?.forEach(::add)
            book.metadata.filter { it.name.equals("Category", ignoreCase = true) }
                .map(OpdsMetadataField::value).filter(String::isNotBlank).forEach(::add)
            book.metadata.firstOrNull { it.name.equals("Publisher", ignoreCase = true) }
                ?.value?.let(::add)
        }
        if (metadataChips.isNotEmpty()) {
            val chipRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                metadataChips.forEach { chipText ->
                    addView(TextView(this@MainActivity).apply {
                        text = chipText
                        textSize = 12f
                        setTextColor(Color.rgb(88, 85, 78))
                        setPadding(dp(9), dp(4), dp(9), dp(4))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(16).toFloat()
                            setColor(Color.rgb(245, 244, 238))
                            setStroke(dp(1), Color.rgb(228, 226, 217))
                        }
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }, LinearLayout.LayoutParams(-2, -2).apply {
                        marginEnd = dp(6)
                    })
                }
            }
            val chipsScroller = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(chipRow)
            }
            textColumn.addView(chipsScroller, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(5)
            })
        }

        val description = book.metadata.firstOrNull {
            it.name.equals("Description", ignoreCase = true) ||
                it.name.equals("Summary", ignoreCase = true)
        }?.value?.takeIf(String::isNotBlank)
            ?: book.metadata.firstOrNull {
                it.name.equals("Comments", ignoreCase = true) ||
                    it.name.equals("Calibre details", ignoreCase = true) ||
                    it.name.equals("Content", ignoreCase = true)
            }?.value?.takeIf(String::isNotBlank)
        if (!description.isNullOrBlank()) {
            textColumn.addView(TextView(this).apply {
                text = description
                textSize = 14f
                setTextColor(Color.rgb(70, 78, 88))
                maxLines = 4
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(6), 0, 0)
            }, LinearLayout.LayoutParams(-1, -2))
        }
        row.addView(textColumn, LinearLayout.LayoutParams(0, -2, 1f))

        bookRows.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(12), dp(6), dp(12), dp(6))
        })
    }

    private fun addBookGrid(books: List<OpdsBook>) {
        val widthDp = resources.configuration.screenWidthDp
        val columns = when {
            widthDp >= 1100 -> 5
            widthDp >= 850 -> 4
            widthDp >= 600 -> 3
            else -> 2
        }
        val rowGap = dp(12)
        val tileWidth = (dp(widthDp - 48) - rowGap * (columns - 1)) / columns
        val tileHeight = (tileWidth * 1.48f).toInt()

        books.chunked(columns).forEach { rowBooks ->
            val gridRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                setPadding(dp(12), dp(6), dp(12), dp(6))
            }
            rowBooks.forEachIndexed { index, book ->
                val tile = FrameLayout(this).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(Color.rgb(232, 233, 235))
                    }
                    clipToOutline = true
                    setOnClickListener { onBookItemTapped(book) }
                    setOnLongClickListener {
                        toggleBookSelection(book)
                        true
                    }
                    if (isBookSelected(book)) {
                        foreground = GradientDrawable().apply {
                            cornerRadius = dp(10).toFloat()
                            setColor(Color.TRANSPARENT)
                            setStroke(dp(3), Color.rgb(103, 45, 175))
                        }
                    }
                }
                val cover = ImageView(this).apply {
                    contentDescription = getString(R.string.cover_for, book.title)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    val thumbnailHref = book.coverHref ?: book.thumbnailHref
                    thumbnailHref?.let { href ->
                        tag = href
                        loadCoverAsync(this, baseUrl, href)
                    }
                }
                tile.addView(cover, FrameLayout.LayoutParams(-1, -1))

                val overlay = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.BOTTOM
                    setPadding(dp(8), dp(18), dp(8), dp(8))
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(Color.TRANSPARENT, 0xE6000000.toInt())
                    )
                }
                overlay.addView(TextView(this).apply {
                    text = book.title
                    textSize = 16f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                val authors = book.metadata.firstOrNull {
                    it.name.equals("Authors", ignoreCase = true)
                }?.value
                if (!authors.isNullOrBlank()) {
                    overlay.addView(TextView(this).apply {
                        text = authors
                        textSize = 12f
                        setTextColor(Color.WHITE)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        gravity = Gravity.END
                    })
                }
                tile.addView(
                    overlay,
                    FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
                )
                if (isBookSelected(book)) {
                    tile.addView(TextView(this).apply {
                        text = "✓"
                        textSize = 14f
                        gravity = Gravity.CENTER
                        setTextColor(Color.WHITE)
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(Color.rgb(103, 45, 175))
                        }
                    }, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.TOP or Gravity.START).apply {
                        setMargins(dp(8), dp(8), 0, 0)
                    })
                }
                if (currentSection == MainSection.OPDS_BROWSER && isBookDownloaded(book)) {
                    tile.addView(TextView(this).apply {
                        text = "✓"
                        textSize = 14f
                        gravity = Gravity.CENTER
                        setTextColor(Color.WHITE)
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(Color.rgb(57, 112, 54))
                        }
                    }, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.TOP or Gravity.END).apply {
                        setMargins(0, dp(8), dp(8), 0)
                    })
                }
                val tileParams = LinearLayout.LayoutParams(tileWidth, tileHeight).apply {
                    if (index > 0) marginStart = rowGap
                }
                gridRow.addView(tile, tileParams)
            }
            bookRows.addView(gridRow, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun showBookDetails(book: OpdsBook) {
        showingDetails = true
        updateBulkDownloadButton()
        currentDetailBook = book
        navButton.text = "‹"
        navButton.textSize = 34f
        navButton.contentDescription = getString(R.string.back_to_books)
        toolbarTitle.text = book.title
        toolbarTitle.visibility = View.VISIBLE
        toolbarControls.visibility = View.GONE

        val detailsContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        fun cardBackground() = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(Color.rgb(250, 249, 246))
            setStroke(dp(1), Color.rgb(225, 227, 220))
        }
        fun metadataValue(vararg names: String): String? = book.metadata.firstOrNull { field ->
            names.any { field.name.equals(it, ignoreCase = true) }
        }?.value?.takeIf(String::isNotBlank)

        val summaryCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            background = cardBackground()
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val cover = ImageView(this).apply {
            contentDescription = getString(R.string.cover_for, book.title)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.rgb(232, 233, 235))
            }
            clipToOutline = true
            val coverHref = book.coverHref ?: book.thumbnailHref
            coverHref?.let { href ->
                tag = href
                loadCoverAsync(this, baseUrl, href)
            }
        }
        val summaryCoverWidthDp = if (resources.configuration.screenWidthDp < 600) 120 else 200
        summaryCard.addView(
            cover,
            LinearLayout.LayoutParams(
                dp(summaryCoverWidthDp),
                dp((summaryCoverWidthDp * 1.42f).toInt())
            )
        )

        val summaryText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
            setPadding(dp(16), 0, 0, 0)
        }
        summaryText.addView(TextView(this).apply {
            text = book.title
            textSize = 22f
            setTextColor(Color.rgb(55, 49, 42))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2))
        val detailAuthors = book.authors.ifEmpty {
            metadataValue("Authors")?.split(",")?.map(String::trim)?.filter(String::isNotBlank).orEmpty()
        }
        if (detailAuthors.isNotEmpty()) {
            val authorText = detailAuthors.joinToString(", ")
            val authorSpannable = SpannableString(authorText)
            var authorStart = 0
            detailAuthors.forEach { author ->
                val authorEnd = authorStart + author.length
                authorSpannable.setSpan(
                    object : ClickableSpan() {
                        override fun onClick(widget: View) {
                            showBooksByAuthor(author)
                        }

                        override fun updateDrawState(ds: android.text.TextPaint) {
                            ds.color = Color.rgb(70, 100, 150)
                            ds.isUnderlineText = true
                        }
                    },
                    authorStart,
                    authorEnd,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                authorStart = authorEnd + 2
            }
            summaryText.addView(TextView(this).apply {
                text = authorSpannable
                textSize = 16f
                setTextColor(Color.rgb(95, 89, 80))
                movementMethod = LinkMovementMethod.getInstance()
                setPadding(0, dp(4), 0, 0)
            }, LinearLayout.LayoutParams(-1, -2))
        }

        val summaryChips = buildList {
            metadataValue("Publisher")?.let(::add)
            metadataValue("Publication date", "Date")?.let(::add)
            metadataValue("Available formats")?.split(",")
                ?.map(String::trim)?.filter(String::isNotBlank)?.forEach(::add)
        }
        if (summaryChips.isNotEmpty()) {
            val chipRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                summaryChips.forEach { chipText ->
                    addView(TextView(this@MainActivity).apply {
                        text = chipText
                        textSize = 13f
                        setTextColor(Color.rgb(88, 85, 78))
                        setPadding(dp(9), dp(5), dp(9), dp(5))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(16).toFloat()
                            setColor(Color.rgb(245, 244, 238))
                            setStroke(dp(1), Color.rgb(228, 226, 217))
                        }
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }, LinearLayout.LayoutParams(-2, -2).apply {
                        marginEnd = dp(6)
                    })
                }
            }
            summaryText.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(chipRow)
            }, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(10)
            })
        }
        val actionButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        readButton = Button(this).apply {
            text = getString(R.string.read_book)
            setOnClickListener { openDownloadedBook(book) }
        }
        downloadButton = Button(this).apply {
            setOnClickListener { chooseBookFormat(book) }
        }
        downloadQueueStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.rgb(105, 112, 120))
            visibility = View.GONE
        }
        updateDownloadButton(book)
        actionButtons.addView(readButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        actionButtons.addView(downloadButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        summaryText.addView(actionButtons, LinearLayout.LayoutParams(-1, dp(48)).apply {
            topMargin = dp(12)
        })
        summaryText.addView(downloadQueueStatus, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(4)
        })
        summaryCard.addView(summaryText, LinearLayout.LayoutParams(0, -2, 1f))
        detailsContent.addView(summaryCard, LinearLayout.LayoutParams(-1, -2))

        val tableFields = mutableListOf<OpdsMetadataField>()
        metadataValue("Authors")?.let { tableFields.add(OpdsMetadataField("Authors", it)) }
        metadataValue("Available formats")?.let { tableFields.add(OpdsMetadataField("Formats", it)) }
        metadataValue("ID")?.let { tableFields.add(OpdsMetadataField("Identifiers", it)) }
        val sizeValue = metadataValue("File size", "Size")
            ?.let(::formatMetadataFileSize)
            ?: book.acquisitions.mapNotNull { acquisition ->
                acquisition.sizeBytes?.let { size ->
                    "${acquisition.format}: ${formatByteCount(size)}"
                }
            }.joinToString(", ").ifBlank { getString(R.string.size_not_provided) }
        tableFields.add(OpdsMetadataField(getString(R.string.file_size), sizeValue))
        val tags = book.metadata.filter { it.name.equals("Category", ignoreCase = true) }
            .map(OpdsMetadataField::value).filter(String::isNotBlank).distinct().joinToString(", ")
        if (tags.isNotBlank()) tableFields.add(OpdsMetadataField("Tags", tags))
        book.metadata.filter { field ->
            !field.name.equals("Title", ignoreCase = true) &&
                !field.name.equals("Authors", ignoreCase = true) &&
                !field.name.equals("ID", ignoreCase = true) &&
                !field.name.equals("Available formats", ignoreCase = true) &&
                !field.name.equals("Category", ignoreCase = true) &&
                !field.name.equals("Publisher", ignoreCase = true) &&
                !field.name.equals("Publication date", ignoreCase = true) &&
                !field.name.equals("Date", ignoreCase = true) &&
                !field.name.equals("Description", ignoreCase = true) &&
                !field.name.equals("Summary", ignoreCase = true) &&
                !field.name.equals("File size", ignoreCase = true) &&
                !field.name.equals("Size", ignoreCase = true)
        }.forEach(tableFields::add)

        if (tableFields.isNotEmpty()) {
            val metadataCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = cardBackground()
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            tableFields.forEach { field ->
                val fieldRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                    setPadding(0, dp(4), 0, dp(4))
                    addView(TextView(this@MainActivity).apply {
                        text = field.name
                        textSize = 14f
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                        setTextColor(Color.rgb(105, 105, 105))
                    }, LinearLayout.LayoutParams(dp(112), -2))
                    addView(TextView(this@MainActivity).apply {
                        text = field.value
                        textSize = 15f
                        setTextColor(Color.rgb(65, 83, 46))
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                }
                metadataCard.addView(fieldRow, LinearLayout.LayoutParams(-1, -2))
            }
            detailsContent.addView(metadataCard, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(14)
            })
        }

        metadataValue("Description", "Summary")?.let { description ->
            detailsContent.addView(TextView(this).apply {
                text = description
                textSize = 16f
                setTextColor(Color.rgb(55, 49, 42))
                setPadding(dp(14), dp(14), dp(14), dp(14))
                background = cardBackground()
            }, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(14)
            })
        }

        bulkDownloadButton.visibility = View.GONE
        screenContainer.removeAllViews()
        screenContainer.addView(
            ScrollView(this).apply {
                isFillViewport = true
                addView(detailsContent, FrameLayout.LayoutParams(-1, -2))
            },
            FrameLayout.LayoutParams(-1, -1)
        )
    }

    private fun refreshLocalBookIndex() {
        localIndexExecutor.execute {
            val records = reconcileDownloadedBooks()
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                downloadedBookKeys.clear()
                downloadedBookRecords.clear()
                records.forEach { record ->
                    if (record.key.serverIdentity.isNotBlank() &&
                        record.key.libraryIdentity.isNotBlank() && record.key.bookId.isNotBlank()
                    ) downloadedBookKeys.add(record.key)
                    downloadedBookRecords[record.localId] = record
                }
                librarySpinner.isEnabled = libraries.isNotEmpty()
                if (currentSection == MainSection.LIBRARY ||
                    (libraries.isEmpty() && downloadedBookRecords.isNotEmpty())
                ) {
                    showLocalLibrary()
                } else if (currentSection == MainSection.OPDS_BROWSER) {
                    currentRemoteBooksPage?.let {
                        displayBooksPage(it, it.startIndex ?: 1, isLocalPage = false)
                    }
                }
                currentDetailBook?.let(::updateDownloadButton)
            }
        }
    }

    private fun reconcileDownloadedBooks(): List<DownloadedBookRecord> {
        val savedFolderUri = settings.getString(KEY_LOCAL_FOLDER_URI, null)?.let(Uri::parse)
        val scan = savedFolderUri?.let { LocalBookScanner(contentResolver).scan(it) }
        val recordsByUri = downloadedBooksDatabase.getAllRecords()
            .associateBy { it.bookUri }.toMutableMap()
        val validRecords = mutableListOf<DownloadedBookRecord>()
        recordsByUri.values.forEach { record ->
            if (isLocalBookFileAvailable(record.bookUri)) {
                validRecords.add(record)
            } else {
                deleteCachedBookCover(record.coverHref)
                deleteCachedBookCover(record.thumbnailHref)
                downloadedBooksDatabase.delete(record.localId)
            }
        }

        if (scan?.completed == true) {
            scan.records.forEach { discovered ->
                val existing = recordsByUri[discovered.bookUri]
                if (existing == null) {
                    downloadedBooksDatabase.recordDiscovered(discovered)
                    validRecords.add(discovered)
                } else if (existing.key.serverIdentity.isBlank() &&
                    existing.key.libraryIdentity.isBlank() && existing.key.bookId.isBlank()
                ) {
                    val refreshed = discovered.copy(localId = existing.localId)
                    downloadedBooksDatabase.recordDiscovered(refreshed)
                    val index = validRecords.indexOfFirst { it.localId == existing.localId }
                    if (index >= 0) validRecords[index] = refreshed
                }
            }
        }
        return validRecords
    }

    private fun scheduleMissingLocalCoverCache() {
        val serverBaseUrl = baseUrl ?: return
        downloadedBookRecords.values.forEach { record ->
            if (record.key.serverIdentity.isBlank() || record.key.libraryIdentity.isBlank() ||
                record.key.bookId.isBlank()
            ) return@forEach
            val sourceHref = record.coverHref ?: record.thumbnailHref ?: return@forEach
            if (Uri.parse(sourceHref).scheme in setOf("file", "content") ||
                !coverCacheInProgress.add(record.key)
            ) {
                return@forEach
            }
            val book = OpdsBook(
                title = record.title,
                authors = record.authors,
                thumbnailHref = record.thumbnailHref,
                coverHref = record.coverHref,
                metadata = record.metadata,
                acquisitions = emptyList(),
                downloadedRecord = record
            )
            coverExecutor.execute {
                val cachedCoverUri = runCatching {
                    cacheBookCover(book, serverBaseUrl, record.key)
                }.getOrNull()
                val updatedRecord = cachedCoverUri?.let { uri ->
                    record.copy(coverHref = uri, thumbnailHref = uri)
                }
                if (updatedRecord != null) {
                    runCatching { downloadedBooksDatabase.recordDownload(updatedRecord) }
                }
                mainHandler.post {
                    coverCacheInProgress.remove(record.key)
                    if (isFinishing || isDestroyed || updatedRecord == null) return@post
                    downloadedBookRecords[record.localId] = updatedRecord
                    if (isLocalLibrarySelected) {
                        val scrollY = booksScrollView.scrollY
                        showLocalLibrary()
                        booksScrollView.post { booksScrollView.scrollTo(0, scrollY) }
                    }
                }
            }
        }
    }

    private fun isLocalBookFileAvailable(bookUri: String): Boolean = try {
        contentResolver.openFileDescriptor(Uri.parse(bookUri), "r")?.use { true } ?: false
    } catch (_: java.io.FileNotFoundException) {
        false
    } catch (_: SecurityException) {
        true
    } catch (_: Exception) {
        true
    }

    private fun downloadKey(book: OpdsBook): DownloadedBookKey? {
        book.downloadedRecord?.let { return it.key }
        val libraryIdentity = selectedLibraryHref ?: return null
        val bookId = book.metadata.firstOrNull { it.name.equals("ID", ignoreCase = true) }
            ?.value?.takeIf(String::isNotBlank) ?: return null
        val source = baseUrl ?: return null
        val server = URL(source)
        val serverIdentity = server.protocol.lowercase() + "://" +
            server.host.lowercase() + ":" + server.port
        return DownloadedBookKey(serverIdentity, libraryIdentity, bookId)
    }

    private fun isBookDownloaded(book: OpdsBook): Boolean =
        book.downloadedRecord != null || downloadKey(book)?.let(downloadedBookKeys::contains) == true

    private fun updateDownloadButton(book: OpdsBook) {
        val key = downloadKey(book)
        val downloaded = key != null && downloadedBookKeys.contains(key)
        val downloading = key != null && activeDownload?.key == key
        val queued = key != null && downloadQueue.any { it.key == key }
        downloadButton.text = getString(
            when {
                downloaded -> R.string.downloaded_label
                downloading -> R.string.downloading_book
                queued -> R.string.queued_for_download
                else -> R.string.download_book
            }
        )
        downloadButton.isEnabled =
            book.acquisitions.isNotEmpty() && !downloaded && !downloading && !queued
        readButton.isEnabled = downloaded || book.downloadedRecord != null
        updateDownloadQueueStatus()
    }

    private fun updateDownloadQueueStatus() {
        val outstandingCount = downloadQueue.size + if (activeDownload != null) 1 else 0
        updateDownloadActivityIndicator(outstandingCount)
        if (!::downloadQueueStatus.isInitialized) return
        downloadQueueStatus.visibility = if (outstandingCount == 0) View.GONE else View.VISIBLE
        if (outstandingCount > 0) {
            downloadQueueStatus.text = getString(R.string.download_queue_status, outstandingCount)
        }
    }

    private fun updateDownloadActivityIndicator(outstandingCount: Int) {
        if (!::downloadActivityIndicator.isInitialized) return
        downloadActivityIndicator.visibility =
            if (activeDownload != null) View.VISIBLE else View.GONE
        if (activeDownload != null) {
            downloadActivityLabel.text = getString(R.string.downloads_running_count, outstandingCount)
            downloadActivityIndicator.contentDescription =
                getString(R.string.downloads_running_count, outstandingCount)
        }
    }

    private fun isBookSelected(book: OpdsBook): Boolean =
        downloadKey(book)?.let(selectedBooks::containsKey) == true

    private fun onBookItemTapped(book: OpdsBook) {
        if (selectedBooks.isNotEmpty()) {
            toggleBookSelection(book)
        } else {
            showBookDetails(book)
        }
    }

    private fun toggleBookSelection(book: OpdsBook) {
        if (isBookDownloaded(book)) return
        val key = downloadKey(book) ?: return
        if (selectedBooks.containsKey(key)) {
            selectedBooks.remove(key)
        } else {
            selectedBooks[key] = book
        }
        refreshBookSelection()
    }

    private fun refreshBookSelection() {
        val page = currentBooksPage ?: return
        val scrollY = booksScrollView.scrollY
        displayBooksPage(page, currentPageStart)
        booksScrollView.post { booksScrollView.scrollTo(0, scrollY) }
        updateBulkDownloadButton()
    }

    private fun updateBulkDownloadButton() {
        if (!::bulkDownloadButton.isInitialized) return
        val count = selectedBooks.size
        bulkDownloadButton.visibility =
            if (count > 0 && !showingDetails) View.VISIBLE else View.GONE
        if (count > 0) {
            bulkDownloadButton.text = getString(R.string.download_selected_count, count)
            bulkDownloadButton.contentDescription =
                getString(R.string.download_selected_count, count)
        }
    }

    private fun enqueueSelectedBooks() {
        val folderUri = settings.getString(KEY_LOCAL_FOLDER_URI, null)?.let(Uri::parse)
        if (folderUri == null) {
            Toast.makeText(this, R.string.choose_local_folder_first, Toast.LENGTH_LONG).show()
            setDrawerOpen(true)
            return
        }
        val booksToQueue = selectedBooks.values.toList()
        var addedCount = 0
        booksToQueue.forEach { book ->
            val acquisition = book.acquisitions.firstOrNull() ?: return@forEach
            if (downloadBook(book, acquisition, folderUri)) addedCount++
        }
        selectedBooks.clear()
        refreshBookSelection()
        if (addedCount > 0) {
            Toast.makeText(
                this,
                getString(R.string.bulk_download_added, addedCount),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun openDownloadedBook(book: OpdsBook) {
        val record = book.downloadedRecord
            ?: downloadKey(book)?.let { key -> downloadedBookRecords.values.firstOrNull { it.key == key } }
            ?: return
        val mimeType = when (record.format.uppercase()) {
            "EPUB" -> "application/epub+zip"
            "PDF" -> "application/pdf"
            "MOBI" -> "application/x-mobipocket-ebook"
            "AZW", "AZW3" -> "application/vnd.amazon.ebook"
            else -> MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(record.format.lowercase())
                ?: "application/octet-stream"
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(record.bookUri), mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_reader_app, Toast.LENGTH_LONG).show()
        }
    }

    private fun chooseBookFormat(book: OpdsBook) {
        val folderUri = settings.getString(KEY_LOCAL_FOLDER_URI, null)?.let(Uri::parse)
        if (folderUri == null) {
            Toast.makeText(this, R.string.choose_local_folder_first, Toast.LENGTH_LONG).show()
            setDrawerOpen(true)
            return
        }
        val formats = book.acquisitions.distinctBy(OpdsAcquisition::href)
        when (formats.size) {
            0 -> Toast.makeText(this, R.string.no_downloadable_formats, Toast.LENGTH_LONG).show()
            1 -> downloadBook(book, formats.first(), folderUri)
            else -> AlertDialog.Builder(this)
                .setTitle(R.string.choose_download_format)
                .setItems(formats.map(OpdsAcquisition::format).toTypedArray()) { _, index ->
                    downloadBook(book, formats[index], folderUri)
                }
                .show()
        }
    }

    private fun downloadBook(
        book: OpdsBook,
        acquisition: OpdsAcquisition,
        folderUri: Uri
    ): Boolean {
        val serverBaseUrl = baseUrl ?: return false
        val key = downloadKey(book)
        if (key == null) {
            Toast.makeText(this, R.string.book_id_missing, Toast.LENGTH_LONG).show()
            return false
        }
        if (downloadedBookKeys.contains(key) ||
            activeDownload?.key == key ||
            downloadQueue.any { it.key == key }
        ) {
            return false
        }

        downloadQueue.add(
            DownloadRequest(book, acquisition, folderUri, serverBaseUrl, key)
        )
        currentDetailBook?.takeIf { it === book }?.let(::updateDownloadButton)
        updateDownloadQueueStatus()
        if (activeDownload == null) startNextDownload()
        return true
    }

    private fun startNextDownload() {
        if (activeDownload != null || downloadQueue.isEmpty()) return
        val request = downloadQueue.removeAt(0)
        activeDownload = request
        currentDetailBook?.takeIf { showingDetails }?.let(::updateDownloadButton)
        updateDownloadQueueStatus()

        downloadExecutor.execute {
            val result = runCatching {
                val files = saveBookAndMetadata(
                    request.book,
                    request.acquisition,
                    request.folderUri,
                    request.serverBaseUrl
                )
                val cachedCoverUri = runCatching {
                    cacheBookCover(request.book, request.serverBaseUrl, request.key)
                }.getOrNull()
                val record = DownloadedBookRecord(
                    key = request.key,
                    title = request.book.title,
                    format = request.acquisition.format,
                    bookUri = files.bookUri.toString(),
                    opfUri = "",
                    authors = request.book.authors,
                    metadata = request.book.metadata + OpdsMetadataField(
                        "File size",
                        formatByteCount(files.sizeBytes)
                    ),
                    coverHref = cachedCoverUri ?: request.book.coverHref,
                    thumbnailHref = cachedCoverUri ?: request.book.thumbnailHref
                )
                downloadedBooksDatabase.recordDownload(record)
                record
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                activeDownload = null
                updateDownloadQueueStatus()
                result.getOrNull()?.let { record ->
                    downloadedBookKeys.add(record.key)
                    downloadedBookRecords[record.localId] = record
                    val previousScrollY = booksScrollView.scrollY
                    if (isLocalLibrarySelected) {
                        showLocalLibrary()
                    } else {
                        currentBooksPage?.let { page -> displayBooksPage(page, currentPageStart) }
                    }
                    booksScrollView.post {
                        booksScrollView.scrollTo(0, previousScrollY)
                    }
                }
                currentDetailBook?.takeIf { showingDetails }?.let(::updateDownloadButton)
                val message = result.fold(
                    onSuccess = {
                        val embedded = it.format.equals("EPUB", ignoreCase = true) ||
                            it.format.equals("PDF", ignoreCase = true)
                        getString(
                            if (embedded) R.string.book_downloaded else R.string.book_downloaded_without_metadata,
                            it.title
                        )
                    },
                    onFailure = {
                        getString(
                            R.string.book_download_failed,
                            it.localizedMessage ?: getString(R.string.unknown_error)
                        )
                    }
                )
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                startNextDownload()
            }
        }
    }

    private fun saveBookAndMetadata(
        book: OpdsBook,
        acquisition: OpdsAcquisition,
        folderUri: Uri,
        serverBaseUrl: String
    ): DownloadedFiles {
        val resolver = contentResolver
        val treeDocumentId = DocumentsContract.getTreeDocumentId(folderUri)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(folderUri, treeDocumentId)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(folderUri, treeDocumentId)
        val existingNames = resolver.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            buildSet {
                val nameColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    if (nameColumn >= 0) add(cursor.getString(nameColumn))
                }
            }
        }.orEmpty()

        val baseName = uniqueBookBaseName(sanitizeFileName(book.title), existingNames)
        val extension = acquisition.format.lowercase()
            .replace(Regex("[^a-z0-9]+"), "")
            .ifBlank { "book" }
        val bookFileName = "$baseName.$extension"
        val token = System.currentTimeMillis().toString()
        val downloadedFile = File.createTempFile("opds-download-", ".$extension", cacheDir)
        var embeddedFile: File? = null
        var temporaryBookUri: Uri? = null
        var finalBookUri: Uri? = null
        var connection: HttpURLConnection? = null

        try {
            val sourceUrl = URL(URL(serverBaseUrl), acquisition.href)
            connection = sourceUrl.openConnection() as HttpURLConnection
            connection.connectTimeout = CONNECTION_TIMEOUT_MS
            connection.readTimeout = CONNECTION_TIMEOUT_MS
            connection.requestMethod = "GET"
            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                throw IOException(getString(R.string.opds_response_http_error, responseCode))
            }
            connection.inputStream.use { input ->
                FileOutputStream(downloadedFile).use(input::copyTo)
            }
            connection.disconnect()
            connection = null

            val fileToSave = when (acquisition.format.uppercase()) {
                "EPUB" -> {
                    embeddedFile = File.createTempFile("opds-embedded-", ".epub", cacheDir)
                    BookMetadataEmbedder(this).embedEpub(downloadedFile, embeddedFile, book)
                    embeddedFile
                }
                "PDF" -> {
                    embeddedFile = File.createTempFile("opds-embedded-", ".pdf", cacheDir)
                    BookMetadataEmbedder(this).embedPdf(downloadedFile, embeddedFile, book)
                    embeddedFile
                }
                else -> downloadedFile
            }

            temporaryBookUri = DocumentsContract.createDocument(
                resolver,
                parentUri,
                acquisition.mimeType ?: "application/octet-stream",
                ".$baseName.$token.part"
            ) ?: throw IOException(getString(R.string.local_file_create_failed))
            FileInputStream(fileToSave).use { input ->
                resolver.openOutputStream(temporaryBookUri, "w")?.use(input::copyTo)
                    ?: throw IOException(getString(R.string.local_file_create_failed))
            }

            finalBookUri = DocumentsContract.renameDocument(resolver, temporaryBookUri, bookFileName)
                ?: throw IOException(getString(R.string.local_file_rename_failed))
            temporaryBookUri = null
            return DownloadedFiles(finalBookUri, fileToSave.length())
        } catch (error: Exception) {
            temporaryBookUri?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            finalBookUri?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            throw error
        } finally {
            connection?.disconnect()
            downloadedFile.delete()
            embeddedFile?.delete()
        }
    }

    private fun uniqueBookBaseName(title: String, existingNames: Set<String>): String {
        var candidate = title
        var suffix = 2
        while (existingNames.contains("$candidate.opf") ||
            existingNames.any { it.substringBeforeLast('.', it).equals(candidate, ignoreCase = true) }
        ) {
            candidate = "$title ($suffix)"
            suffix++
        }
        return candidate
    }

    private fun formatMetadataFileSize(value: String): String =
        value.toLongOrNull()?.takeIf { it >= 0 }?.let(::formatByteCount) ?: value

    private fun formatByteCount(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var amount = bytes.toDouble()
        var unitIndex = -1
        do {
            amount /= 1024.0
            unitIndex++
        } while (amount >= 1024.0 && unitIndex < units.lastIndex)
        return String.format(java.util.Locale.getDefault(), "%.1f %s", amount, units[unitIndex])
    }

    private fun sanitizeFileName(value: String): String =
        value.replace(Regex("[\\\\/:*?\\\"<>|]"), "_")
            .trim().trim('.')
            .take(120)
            .ifBlank { "book" }

    private data class DownloadedFiles(val bookUri: Uri, val sizeBytes: Long)

    private fun showBookList() {
        if (!showingDetails) return
        showingDetails = false
        currentDetailBook = null
        navButton.text = "☰"
        navButton.textSize = 26f
        navButton.contentDescription = getString(R.string.open_settings)
        screenContainer.removeAllViews()
        when (currentSection) {
            MainSection.LIBRARY -> {
                toolbarTitle.text = getString(R.string.navigation_library)
                toolbarTitle.visibility = View.VISIBLE
                applyToolbarControlsForSection(currentSection)
                bulkDownloadButton.visibility = View.GONE
                screenContainer.addView(browseScreen, FrameLayout.LayoutParams(-1, -1))
            }
            MainSection.OPDS_BROWSER -> {
                toolbarTitle.visibility = View.GONE
                applyToolbarControlsForSection(currentSection)
                screenContainer.addView(browseScreen, FrameLayout.LayoutParams(-1, -1))
                screenContainer.addView(
                    bulkDownloadButton,
                    FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                        setMargins(0, 0, dp(18), dp(76))
                    }
                )
                updateBulkDownloadButton()
            }
            MainSection.SETTINGS -> {
                toolbarTitle.text = getString(R.string.navigation_settings)
                toolbarTitle.visibility = View.VISIBLE
                applyToolbarControlsForSection(currentSection)
                bulkDownloadButton.visibility = View.GONE
                screenContainer.addView(settingsScreen, FrameLayout.LayoutParams(-1, -1))
            }
            MainSection.LICENSES -> {
                toolbarTitle.text = getString(R.string.navigation_licenses)
                toolbarTitle.visibility = View.VISIBLE
                applyToolbarControlsForSection(currentSection)
                bulkDownloadButton.visibility = View.GONE
                screenContainer.addView(licensesScreen, FrameLayout.LayoutParams(-1, -1))
            }
        }
    }

    private fun loadCoverAsync(imageView: ImageView, serverBaseUrl: String?, href: String) {
        coverExecutor.execute {
            val bitmap = runCatching {
                val uri = Uri.parse(href)
                when (uri.scheme) {
                    "file" -> uri.path?.let { path ->
                        val originalFile = File(path)
                        val file = if (originalFile.canRead()) {
                            originalFile
                        } else if (originalFile.parentFile?.name == "book-covers") {
                            File(File(filesDir, "book-covers"), originalFile.name)
                                .takeIf { it.isFile && it.canRead() }
                        } else {
                            null
                        }
                        file?.let { BitmapFactory.decodeFile(it.path) }
                    }
                    "content" -> contentResolver.openInputStream(uri)?.use(BitmapFactory::decodeStream)
                    else -> serverBaseUrl?.let { base ->
                        downloadCover(URL(URL(base), href))
                    }
                }
            }.getOrNull()
            if (bitmap != null) {
                mainHandler.post {
                    if (!isFinishing && !isDestroyed && imageView.tag == href) {
                        imageView.setImageBitmap(bitmap)
                    }
                }
            }
        }
    }

    private fun cacheBookCover(
        book: OpdsBook,
        serverBaseUrl: String,
        key: DownloadedBookKey
    ): String? {
        val href = book.coverHref ?: book.thumbnailHref ?: return null
        val bitmap = downloadCover(URL(URL(serverBaseUrl), href)) ?: return null
        val keyBytes = "${key.serverIdentity}|${key.libraryIdentity}|${key.bookId}".toByteArray()
        val fileName = java.security.MessageDigest.getInstance("SHA-256")
            .digest(keyBytes)
            .joinToString("") { byte -> "%02x".format(byte) } + ".png"
        val coverDirectory = File(filesDir, "book-covers")
        if (!coverDirectory.exists() && !coverDirectory.mkdirs()) return null
        val coverFile = File(coverDirectory, fileName)
        FileOutputStream(coverFile).use { output ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) return null
        }
        return Uri.fromFile(coverFile).toString()
    }

    private fun deleteCachedBookCover(coverUri: String?) {
        if (coverUri.isNullOrBlank()) return
        val uri = Uri.parse(coverUri)
        if (uri.scheme != "file") return
        val coverFile = uri.path?.let(::File) ?: return
        val coverDirectory = File(filesDir, "book-covers").canonicalFile
        if (coverFile.canonicalFile.parentFile == coverDirectory) {
            coverFile.delete()
        }
    }

    private fun downloadCover(url: URL): Bitmap? {
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECTION_TIMEOUT_MS
        connection.readTimeout = CONNECTION_TIMEOUT_MS
        try {
            if (connection.responseCode !in 200..299) return null
            val imageBytes = connection.inputStream.use { it.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(ByteArrayInputStream(imageBytes), null, bounds)
            var sampleSize = 1
            while (bounds.outWidth / sampleSize > MAX_COVER_SIZE_PX ||
                bounds.outHeight / sampleSize > MAX_COVER_SIZE_PX
            ) {
                sampleSize *= 2
            }
            return BitmapFactory.decodeStream(
                ByteArrayInputStream(imageBytes),
                null,
                BitmapFactory.Options().apply { inSampleSize = sampleSize }
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun showBooksMessage(messageResId: Int, vararg formatArgs: Any) {
        resetBookList(messageResId, *formatArgs)
    }

    private fun resetBookList(messageResId: Int, vararg formatArgs: Any) {
        bookRows.removeAllViews()
        currentBooksPage = null
        bookRows.addView(TextView(this).apply {
            text = getString(messageResId, *formatArgs)
            textSize = 16f
            setTextColor(Color.rgb(105, 112, 120))
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }, LinearLayout.LayoutParams(-1, -2))
        nextBooksHref = null
        previousBooksHref = null
        totalBookCount = null
        currentPageStart = 1
        currentPageSize = 0
        isLoadingBooks = false
        pageIndicator.text = ""
        updatePaginationButtons()
    }

    private fun showConnectionLog() {
        val logTextView = TextView(this).apply {
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Color.rgb(40, 45, 52))
            setPadding(dp(12))
            setTextIsSelectable(true)
        }
        val logScrollView = ScrollView(this).apply {
            addView(logTextView, FrameLayout.LayoutParams(-1, -2))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.connection_log_title)
            .setView(logScrollView)
            .setNegativeButton(R.string.clear_connection_log, null)
            .setNeutralButton(R.string.copy_connection_log, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()

        connectionLogTextView = logTextView
        connectionLogScrollView = logScrollView
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                synchronized(connectionLogEntries) { connectionLogEntries.clear() }
                updateConnectionLogView()
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(
                    ClipData.newPlainText(
                        getString(R.string.connection_log_title),
                        connectionLogSnapshot()
                    )
                )
                Toast.makeText(this, R.string.connection_log_copied, Toast.LENGTH_SHORT).show()
            }
        }
        dialog.setOnDismissListener {
            if (connectionLogTextView === logTextView) {
                connectionLogTextView = null
                connectionLogScrollView = null
            }
        }
        dialog.show()
        updateConnectionLogView()
    }

    private fun connectionLogSnapshot(): String =
        synchronized(connectionLogEntries) { connectionLogEntries.joinToString("\n") }

    private fun updateConnectionLogView() {
        val textView = connectionLogTextView ?: return
        val snapshot = connectionLogSnapshot()
        textView.text = snapshot.ifBlank { getString(R.string.connection_log_empty) }
        connectionLogScrollView?.post { connectionLogScrollView?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun logConnection(message: String) {
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())
            .format(Date())
        synchronized(connectionLogEntries) {
            connectionLogEntries.add("$timestamp  $message")
            if (connectionLogEntries.size > MAX_CONNECTION_LOG_ENTRIES) {
                connectionLogEntries.removeAt(0)
            }
        }
        mainHandler.post { updateConnectionLogView() }
    }

    private fun <T> fetchXml(url: URL, parse: (java.io.InputStream) -> T): T {
        val requestName = when {
            url.path.trimEnd('/').endsWith("/opds") -> "/opds"
            url.path.contains("/opds/search") -> "/opds/search"
            else -> "OPDS feed"
        }
        var attempt = 0
        while (true) {
            val connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = CONNECTION_TIMEOUT_MS
            connection.readTimeout = CONNECTION_TIMEOUT_MS
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "application/atom+xml")
            try {
                val responseCode = connection.responseCode
                logConnection(
                    getString(R.string.connection_log_http, responseCode, requestName, url.host)
                )
                if (responseCode == HttpURLConnection.HTTP_CLIENT_TIMEOUT && attempt == 0) {
                    logConnection(getString(R.string.connection_log_retry, url.host))
                    attempt++
                    Thread.sleep(300)
                    continue
                }
                if (responseCode !in 200..299) {
                    throw IOException(getString(R.string.opds_response_http_error, responseCode))
                }
                return connection.inputStream.use(parse)
            } catch (error: Exception) {
                logConnection(
                    getString(
                        R.string.connection_log_request_failed,
                        requestName,
                        url.host,
                        error.localizedMessage ?: error.javaClass.simpleName
                    )
                )
                throw error
            } finally {
                connection.disconnect()
            }
        }
    }

    override fun onDestroy() {
        searchRunnable?.let(mainHandler::removeCallbacks)
        connectionExecutor.shutdownNow()
        localIndexExecutor.shutdownNow()
        downloadExecutor.shutdownNow()
        coverExecutor.shutdownNow()
        downloadedBooksDatabase.close()
        super.onDestroy()
    }

    private fun settingsWatcher(key: String) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            settings.edit().putString(key, s?.toString().orEmpty()).apply()
        }

        override fun afterTextChanged(s: Editable?) = Unit
    }

    private val drawerItems = mutableMapOf<MainSection, TextView>()

    private fun addDrawerItem(labelRes: Int, section: MainSection) {
        val item = TextView(this).apply {
            text = getString(labelRes)
            textSize = 16f
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(Color.rgb(35, 47, 62))
            setPadding(dp(24), 0, dp(16), 0)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                setDrawerOpen(false)
                showSection(section)
            }
        }
        drawerItems[section] = item
        drawer.addView(item, LinearLayout.LayoutParams(-1, dp(56)))
    }

    private fun applyToolbarControlsForSection(section: MainSection) {
        val visibleControls = section != MainSection.SETTINGS && section != MainSection.LICENSES
        toolbarControls.visibility = if (visibleControls) View.VISIBLE else View.GONE
        librarySpinner.visibility =
            if (section == MainSection.OPDS_BROWSER) View.VISIBLE else View.GONE
        sortSpinner.visibility =
            if (section == MainSection.OPDS_BROWSER) View.VISIBLE else View.GONE
        sortDirectionButton.visibility =
            if (section == MainSection.OPDS_BROWSER) View.VISIBLE else View.GONE
        viewModeButton.visibility = if (visibleControls) View.VISIBLE else View.GONE
        searchButton.visibility = if (visibleControls) View.VISIBLE else View.GONE
    }

    private fun showSection(section: MainSection) {
        if (showingDetails) showBookList()
        currentSection = section
        applyToolbarControlsForSection(section)
        drawerItems.forEach { (itemSection, item) ->
            item.setBackgroundColor(
                if (itemSection == section) Color.rgb(243, 237, 250) else Color.TRANSPARENT
            )
        }
        when (section) {
            MainSection.LIBRARY -> {
                isLocalLibrarySelected = true
                toolbarTitle.text = getString(R.string.navigation_library)
                toolbarTitle.visibility = View.VISIBLE
                hideSearchField()
                bulkDownloadButton.visibility = View.GONE
                screenContainer.removeAllViews()
                screenContainer.addView(browseScreen, FrameLayout.LayoutParams(-1, -1))
                showLocalLibrary()
            }
            MainSection.OPDS_BROWSER -> {
                isLocalLibrarySelected = false
                toolbarTitle.visibility = View.GONE
                searchField.isEnabled = libraries.isNotEmpty()
                searchButton.isEnabled = libraries.isNotEmpty()
                librarySpinner.isEnabled = libraries.isNotEmpty()
                screenContainer.removeAllViews()
                screenContainer.addView(browseScreen, FrameLayout.LayoutParams(-1, -1))
                screenContainer.addView(
                    bulkDownloadButton,
                    FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                        setMargins(0, 0, dp(18), dp(76))
                    }
                )
                if (libraries.isEmpty()) {
                    bulkDownloadButton.visibility = View.GONE
                    showBooksMessage(R.string.no_libraries_found)
                } else {
                    val selectedIndex = libraries.indexOfFirst { it.href == selectedLibraryHref }
                        .takeIf { it >= 0 } ?: 0
                    librarySpinner.setSelection(selectedIndex)
                    val library = libraries[selectedIndex]
                    when {
                        selectedLibraryHref != library.href -> {
                            selectedLibraryHref = library.href
                            currentRemoteBooksPage = null
                            resetSearchForLibrary()
                            loadBooks(library)
                        }
                        currentRemoteBooksPage != null -> {
                            displayBooksPage(
                                currentRemoteBooksPage!!,
                                currentRemoteBooksPage!!.startIndex ?: 1,
                                isLocalPage = false
                            )
                        }
                        !isLoadingBooks -> loadBooks(library)
                    }
                    updateBulkDownloadButton()
                }
            }
            MainSection.SETTINGS -> {
                toolbarTitle.text = getString(R.string.navigation_settings)
                toolbarTitle.visibility = View.VISIBLE
                hideSearchField()
                bulkDownloadButton.visibility = View.GONE
                screenContainer.removeAllViews()
                screenContainer.addView(settingsScreen, FrameLayout.LayoutParams(-1, -1))
            }
            MainSection.LICENSES -> {
                toolbarTitle.text = getString(R.string.navigation_licenses)
                toolbarTitle.visibility = View.VISIBLE
                hideSearchField()
                bulkDownloadButton.visibility = View.GONE
                screenContainer.removeAllViews()
                screenContainer.addView(licensesScreen, FrameLayout.LayoutParams(-1, -1))
            }
        }
    }

    private fun createLicensesScreen(): ScrollView {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        val documents = listOf(
            Triple(
                "PDFBox-Android 2.0.27.0",
                "Apache License 2.0; includes Bouncy Castle, Liberation Sans, and Unicode data notices.",
                listOf("pdfbox-android/LICENSE.txt", "pdfbox-android/NOTICE.txt")
            ),
            Triple(
                "Liberation Sans 2.1.5",
                "SIL Open Font License 1.1",
                listOf("liberation-fonts/LICENSE.txt")
            ),
            Triple(
                "Unicode Character Database",
                "Unicode License v3 · Scripts-10.0.0.txt",
                listOf("unicode/LICENSE.txt")
            ),
            Triple(
                "Bouncy Castle 1.72",
                "Bouncy Castle License · bcprov, bcpkix, and bcutil",
                listOf("bouncycastle/LICENSE.txt")
            ),
            Triple(
                "Apache License 2.0 components",
                "AndroidX libraries, Kotlin Standard Library, Kotlin Coroutines, JetBrains Annotations, Google Error Prone Annotations, and Guava ListenableFuture.",
                listOf("apache-2.0/LICENSE.txt")
            )
        )
        documents.forEach { (name, description, paths) ->
            content.addView(TextView(this).apply {
                text = name
                textSize = 18f
                gravity = Gravity.CENTER
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(Color.rgb(35, 47, 62))
                setPadding(0, dp(12), 0, dp(4))
            }, LinearLayout.LayoutParams(-1, -2))
            content.addView(TextView(this).apply {
                text = description
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(85, 91, 98))
                setPadding(0, 0, 0, dp(8))
            }, LinearLayout.LayoutParams(-1, -2))
            paths.forEach { path ->
                content.addView(TextView(this).apply {
                    text = try {
                        assets.open(path).bufferedReader().use { it.readText() }
                    } catch (_: IOException) {
                        getString(R.string.license_text_unavailable)
                    }
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setTextColor(Color.rgb(55, 60, 67))
                    setTextIsSelectable(true)
                    setPadding(dp(10), dp(8), dp(10), dp(12))
                    setBackgroundColor(Color.WHITE)
                }, LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(8)
                })
            }
        }
        val contentFrame = FrameLayout(this).apply {
            val contentWidth = minOf(dp(1200), resources.displayMetrics.widthPixels - dp(32))
            addView(
                content,
                FrameLayout.LayoutParams(contentWidth, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            )
        }
        return ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.rgb(250, 249, 246))
            addView(contentFrame, FrameLayout.LayoutParams(-1, -2))
        }
    }

    private fun setDrawerOpen(open: Boolean) {
        if (drawerOpen == open) return
        drawerOpen = open
        scrim.visibility = if (open) View.VISIBLE else View.GONE
        scrim.animate().alpha(if (open) 1f else 0f).setDuration(220).start()
        drawer.animate()
            .translationX(if (open) 0f else -drawer.width.toFloat())
            .setDuration(250)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun selectedLibraryPreferenceKey(serverBaseUrl: String): String =
        KEY_SELECTED_LIBRARY_PREFIX + Uri.encode(serverBaseUrl.lowercase(Locale.ROOT))

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val KEY_HOST = "host"
        const val KEY_PORT = "port"
        const val KEY_LOCAL_FOLDER_URI = "local_folder_uri"
        const val KEY_SORT_CRITERION = "sort_criterion"
        const val KEY_SORT_DESCENDING = "sort_descending"
        const val KEY_SELECTED_LIBRARY_PREFIX = "selected_library_"
        const val CONNECTION_TIMEOUT_MS = 7_000
        const val COVER_DOWNLOAD_THREADS = 4
        const val MAX_COVER_SIZE_PX = 600
        const val MAX_CONNECTION_LOG_ENTRIES = 500
        const val SEARCH_DEBOUNCE_MS = 450L
        const val LOCAL_LIBRARY_PAGE_SIZE = 50
        const val APP_PAGE_SIZE = 50
        const val MAX_FEED_PAGES_PER_APP_PAGE = 100
        const val MAX_SORT_FEED_PAGES = 500
        const val REMOTE_PAGE_LINK = "app:remote-page"
        const val LOCAL_LIBRARY_PAGE_HREF = "local-library-page"
    }
}

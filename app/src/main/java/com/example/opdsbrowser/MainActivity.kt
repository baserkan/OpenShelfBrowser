package com.example.opdsbrowser

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.setPadding
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private lateinit var drawer: LinearLayout
    private lateinit var scrim: View
    private lateinit var connectionStatus: TextView
    private lateinit var localFolderStatus: TextView
    private lateinit var folderPickerLauncher: ActivityResultLauncher<Uri?>
    private lateinit var connectButton: Button
    private lateinit var librarySpinner: Spinner
    private lateinit var booksScrollView: ScrollView
    private lateinit var bookRows: LinearLayout
    private lateinit var loadMoreButton: Button
    private lateinit var navButton: TextView
    private lateinit var toolbarTitle: TextView
    private lateinit var screenContainer: FrameLayout
    private lateinit var browseScreen: LinearLayout
    private var showingDetails = false
    private var drawerOpen = false

    private var baseUrl: String? = null
    private var libraries: List<OpdsLibrary> = emptyList()
    private var selectedLibraryHref: String? = null
    private var nextBooksHref: String? = null
    private var isLoadingBooks = false
    private var loadedBookCount = 0
    private val parser = OpdsParser()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val connectionExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val coverExecutor: ExecutorService = Executors.newFixedThreadPool(COVER_DOWNLOAD_THREADS)
    private val settings by lazy {
        getSharedPreferences("opds_settings", MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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
            setPadding(dp(8), dp(4), dp(20), dp(4))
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
            text = getString(R.string.app_name)
            textSize = 20f
            setTextColor(Color.rgb(35, 47, 62))
            setPadding(dp(8), 0, 0, 0)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        toolbar.addView(toolbarTitle, LinearLayout.LayoutParams(0, dp(56), 1f))
        content.addView(toolbar)

        browseScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        librarySpinner = Spinner(this).apply {
            isEnabled = false
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    val library = libraries.getOrNull(position) ?: return
                    if (selectedLibraryHref != library.href) {
                        selectedLibraryHref = library.href
                        loadBooks(library)
                    }
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        browseScreen.addView(
            librarySpinner,
            LinearLayout.LayoutParams(-1, dp(56)).apply {
                setMargins(dp(16), dp(12), dp(16), dp(8))
            }
        )

        bookRows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        loadMoreButton = Button(this).apply {
            text = getString(R.string.load_more)
            visibility = View.GONE
            setOnClickListener { loadNextBooksPage() }
        }
        val scrollContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bookRows, LinearLayout.LayoutParams(-1, -2))
            addView(
                loadMoreButton,
                LinearLayout.LayoutParams(-1, dp(52)).apply {
                    setMargins(dp(16), dp(8), dp(16), dp(16))
                }
            )
        }
        booksScrollView = ScrollView(this).apply {
            isFillViewport = true
            addView(scrollContent, FrameLayout.LayoutParams(-1, -2))
            setOnScrollChangeListener { _, _, scrollY, _, _ ->
                val scrollContentView = getChildAt(0) ?: return@setOnScrollChangeListener
                if (scrollContentView.bottom - (scrollY + height) <= dp(220)) {
                    loadNextBooksPage()
                }
            }
        }
        browseScreen.addView(booksScrollView, LinearLayout.LayoutParams(-1, 0, 1f))
        showBooksMessage(R.string.books_placeholder)
        screenContainer = FrameLayout(this).apply {
            addView(browseScreen, FrameLayout.LayoutParams(-1, -1))
        }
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
            setPadding(dp(24), dp(8), dp(24), dp(24))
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
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        )
        hostField.addTextChangedListener(settingsWatcher(KEY_HOST))

        val portField = addSettingField(
            settingsContent,
            getString(R.string.port_label),
            getString(R.string.port_hint),
            settings.getString(KEY_PORT, "").orEmpty(),
            InputType.TYPE_CLASS_NUMBER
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
            gravity = Gravity.CENTER_VERTICAL
        }
        settingsContent.addView(localFolderStatus, LinearLayout.LayoutParams(-1, dp(56)))
        settings.getString(KEY_LOCAL_FOLDER_URI, null)?.let { savedUri ->
            updateLocalFolderStatus(Uri.parse(savedUri))
        } ?: localFolderStatus.setText(R.string.local_folder_not_selected)

        val settingsScrollView = ScrollView(this).apply {
            isFillViewport = true
            addView(settingsContent)
        }
        drawer.addView(settingsScrollView, LinearLayout.LayoutParams(-1, -1))
        root.addView(drawer, FrameLayout.LayoutParams(dp(320), -1, Gravity.START))
        drawer.post { drawer.translationX = -drawer.width.toFloat() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (drawerOpen) {
                    setDrawerOpen(false)
                } else if (showingDetails) {
                    showBookList()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
        setContentView(root)

        val savedHost = settings.getString(KEY_HOST, "").orEmpty()
        val savedPort = settings.getString(KEY_PORT, "").orEmpty()
        if (savedHost.isNotBlank() && savedPort.isNotBlank()) {
            connectToCatalog(savedHost, savedPort)
        }
    }

    private fun updateLocalFolderStatus(uri: Uri) {
        val folderName = uri.lastPathSegment
            ?.substringAfterLast(':')
            ?.takeIf(String::isNotBlank)
            ?: uri.toString()
        localFolderStatus.text = getString(R.string.local_folder_selected, folderName)
    }

    private fun addSettingField(
        parent: LinearLayout,
        label: String,
        hint: String,
        value: String,
        inputType: Int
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
        }.also {
            parent.addView(
                it,
                LinearLayout.LayoutParams(-1, dp(56)).apply {
                    bottomMargin = dp(20)
                }
            )
        }
    }

    private fun connectToCatalog(hostInput: String, portInput: String) {
        val host = hostInput.trim()
        val port = portInput.toIntOrNull()
        if (host.isEmpty()) {
            connectionStatus.setText(R.string.connection_host_required)
            return
        }
        if (port == null || port !in 1..65535) {
            connectionStatus.setText(R.string.connection_invalid_port)
            return
        }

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
                    connectionStatus.text = getString(
                        R.string.connection_failed,
                        result.exceptionOrNull()?.localizedMessage ?: getString(R.string.unknown_error)
                    )
                } else if (catalog.libraries.isEmpty()) {
                    baseUrl = requestedBaseUrl
                    libraries = emptyList()
                    selectedLibraryHref = null
                    librarySpinner.isEnabled = false
                    showBooksMessage(R.string.no_libraries_found)
                    connectionStatus.setText(R.string.no_libraries_found)
                } else {
                    baseUrl = requestedBaseUrl
                    libraries = catalog.libraries
                    selectedLibraryHref = null
                    librarySpinner.adapter = ArrayAdapter(
                        this,
                        android.R.layout.simple_spinner_item,
                        libraries.map(OpdsLibrary::name)
                    ).apply {
                        setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                    }
                    librarySpinner.isEnabled = true
                    librarySpinner.setSelection(0)
                    if (selectedLibraryHref != libraries.first().href) {
                        selectedLibraryHref = libraries.first().href
                        loadBooks(libraries.first())
                    }
                    connectionStatus.text = getString(
                        R.string.libraries_loaded,
                        libraries.size
                    )
                }
            }
        }
    }

    private fun loadBooks(library: OpdsLibrary) {
        val serverBaseUrl = baseUrl ?: return
        resetBookList(R.string.loading_books)
        connectionStatus.setText(R.string.loading_books)

        connectionExecutor.execute {
            val result = runCatching {
                val libraryFeedUrl = URL(URL(serverBaseUrl), library.href)
                val catalog = fetchXml(libraryFeedUrl, parser::parseCatalog)
                val booksHref = catalog.allBooksHref
                    ?: throw IOException(getString(R.string.book_feed_not_found))
                fetchXml(URL(libraryFeedUrl, booksHref), parser::parseBooksPage)
            }

            mainHandler.post {
                if (isFinishing || isDestroyed || selectedLibraryHref != library.href) {
                    return@post
                }
                val page = result.getOrNull()
                if (page == null) {
                    showBooksMessage(
                        R.string.connection_failed,
                        result.exceptionOrNull()?.localizedMessage ?: getString(R.string.unknown_error)
                    )
                    connectionStatus.text = getString(
                        R.string.connection_failed,
                        result.exceptionOrNull()?.localizedMessage ?: getString(R.string.unknown_error)
                    )
                } else {
                    bookRows.removeAllViews()
                    loadedBookCount = 0
                    appendBooksPage(page)
                }
            }
        }
    }

    private fun loadNextBooksPage() {
        val href = nextBooksHref ?: return
        val serverBaseUrl = baseUrl ?: return
        val libraryHref = selectedLibraryHref ?: return
        if (isLoadingBooks) return

        isLoadingBooks = true
        loadMoreButton.isEnabled = false
        loadMoreButton.setText(R.string.loading_more)

        connectionExecutor.execute {
            val result = runCatching {
                fetchXml(URL(URL(serverBaseUrl), href), parser::parseBooksPage)
            }

            mainHandler.post {
                if (isFinishing || isDestroyed || selectedLibraryHref != libraryHref) {
                    return@post
                }
                isLoadingBooks = false
                loadMoreButton.isEnabled = true
                val page = result.getOrNull()
                if (page == null) {
                    loadMoreButton.setText(R.string.load_more)
                    connectionStatus.text = getString(
                        R.string.connection_failed,
                        result.exceptionOrNull()?.localizedMessage ?: getString(R.string.unknown_error)
                    )
                } else {
                    appendBooksPage(page)
                }
            }
        }
    }

    private fun appendBooksPage(page: OpdsBooksPage) {
        page.books.forEach(::addBookRow)
        loadedBookCount += page.books.size
        nextBooksHref = page.nextHref
        isLoadingBooks = false

        if (loadedBookCount == 0) {
            showBooksMessage(R.string.no_books_found)
        }
        loadMoreButton.visibility =
            if (nextBooksHref == null) View.GONE else View.VISIBLE
        loadMoreButton.isEnabled = true
        loadMoreButton.setText(R.string.load_more)
        connectionStatus.text = getString(R.string.books_loaded, loadedBookCount)
    }

    private fun addBookRow(book: OpdsBook) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(16), dp(10))
        }
        val cover = ImageView(this).apply {
            contentDescription = book.title
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.rgb(232, 233, 235))
            val thumbnailHref = book.thumbnailHref ?: book.coverHref
            thumbnailHref?.let { href ->
                val currentBaseUrl = baseUrl ?: return@let
                tag = href
                loadCoverAsync(this, currentBaseUrl, href)
            }
            setOnClickListener { showBookDetails(book) }
        }
        row.addView(cover, LinearLayout.LayoutParams(dp(76), dp(108)))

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

        val description = book.metadata.firstOrNull {
            it.name.equals("Description", ignoreCase = true)
        }?.value
        if (!description.isNullOrBlank()) {
            textColumn.addView(TextView(this).apply {
                text = description
                textSize = 14f
                setTextColor(Color.rgb(70, 78, 88))
                maxLines = 3
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(5), 0, 0)
            }, LinearLayout.LayoutParams(-1, -2))
        }
        row.addView(textColumn, LinearLayout.LayoutParams(0, -2, 1f))

        bookRows.addView(row, LinearLayout.LayoutParams(-1, -2))
        bookRows.addView(View(this).apply {
            setBackgroundColor(Color.rgb(225, 227, 230))
        }, LinearLayout.LayoutParams(-1, dp(1)))
    }

    private fun showBookDetails(book: OpdsBook) {
        showingDetails = true
        navButton.text = "‹"
        navButton.textSize = 34f
        navButton.contentDescription = getString(R.string.back_to_books)
        toolbarTitle.text = book.title

        val detailsContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
        }
        val cover = ImageView(this).apply {
            contentDescription = getString(R.string.cover_for, book.title)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.rgb(232, 233, 235))
            val coverHref = book.coverHref ?: book.thumbnailHref
            coverHref?.let { href ->
                tag = href
                baseUrl?.let { loadCoverAsync(this, it, href) }
            }
        }
        detailsContent.addView(
            cover,
            LinearLayout.LayoutParams(dp(220), dp(300)).apply {
                bottomMargin = dp(20)
            }
        )

        book.metadata.forEach { field ->
            val fieldContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.START
                setPadding(dp(4), dp(10), dp(4), dp(10))
                addView(TextView(this@MainActivity).apply {
                    text = field.name
                    textSize = 13f
                    setTextColor(Color.rgb(105, 112, 120))
                })
                addView(TextView(this@MainActivity).apply {
                    text = field.value
                    textSize = 16f
                    setTextColor(Color.rgb(35, 47, 62))
                    setPadding(0, dp(3), 0, 0)
                })
            }
            detailsContent.addView(fieldContainer, LinearLayout.LayoutParams(-1, -2))
            detailsContent.addView(View(this).apply {
                setBackgroundColor(Color.rgb(225, 227, 230))
            }, LinearLayout.LayoutParams(-1, dp(1)))
        }

        screenContainer.removeAllViews()
        screenContainer.addView(
            ScrollView(this).apply {
                isFillViewport = true
                addView(detailsContent, FrameLayout.LayoutParams(-1, -2))
            },
            FrameLayout.LayoutParams(-1, -1)
        )
    }

    private fun showBookList() {
        if (!showingDetails) return
        showingDetails = false
        navButton.text = "☰"
        navButton.textSize = 26f
        navButton.contentDescription = getString(R.string.open_settings)
        toolbarTitle.text = getString(R.string.app_name)
        screenContainer.removeAllViews()
        screenContainer.addView(browseScreen, FrameLayout.LayoutParams(-1, -1))
    }

    private fun loadCoverAsync(imageView: ImageView, serverBaseUrl: String, href: String) {
        coverExecutor.execute {
            val bitmap = runCatching {
                downloadCover(URL(URL(serverBaseUrl), href))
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
        bookRows.addView(TextView(this).apply {
            text = getString(messageResId, *formatArgs)
            textSize = 16f
            setTextColor(Color.rgb(105, 112, 120))
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }, LinearLayout.LayoutParams(-1, -2))
        loadedBookCount = 0
        nextBooksHref = null
        isLoadingBooks = false
        loadMoreButton.visibility = View.GONE
        loadMoreButton.isEnabled = true
        loadMoreButton.setText(R.string.load_more)
    }

    private fun <T> fetchXml(url: URL, parse: (java.io.InputStream) -> T): T {
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECTION_TIMEOUT_MS
        connection.readTimeout = CONNECTION_TIMEOUT_MS
        connection.requestMethod = "GET"
        connection.setRequestProperty("Accept", "application/atom+xml")
        try {
            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                throw IOException(getString(R.string.opds_response_http_error, responseCode))
            }
            return connection.inputStream.use(parse)
        } finally {
            connection.disconnect()
        }
    }

    override fun onDestroy() {
        connectionExecutor.shutdownNow()
        coverExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun settingsWatcher(key: String) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
            settings.edit().putString(key, s?.toString().orEmpty()).apply()
        }

        override fun afterTextChanged(s: Editable?) = Unit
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

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val KEY_HOST = "host"
        const val KEY_PORT = "port"
        const val KEY_LOCAL_FOLDER_URI = "local_folder_uri"
        const val CONNECTION_TIMEOUT_MS = 7_000
        const val COVER_DOWNLOAD_THREADS = 4
        const val MAX_COVER_SIZE_PX = 600
    }
}

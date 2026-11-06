package com.example.opdsbrowser

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.setPadding
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private lateinit var drawer: LinearLayout
    private lateinit var scrim: View
    private lateinit var connectionStatus: TextView
    private lateinit var connectButton: Button
    private lateinit var libraryListLabel: TextView
    private var drawerOpen = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val connectionExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val settings by lazy {
        getSharedPreferences("opds_settings", MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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
        val menuButton = TextView(this).apply {
            text = "☰"
            textSize = 26f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(35, 47, 62))
            contentDescription = getString(R.string.open_settings)
            setPadding(dp(12))
            setOnClickListener { setDrawerOpen(true) }
        }
        toolbar.addView(menuButton, LinearLayout.LayoutParams(dp(56), dp(56)))
        toolbar.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 20f
            setTextColor(Color.rgb(35, 47, 62))
            setPadding(dp(8), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, dp(56), 1f))
        content.addView(toolbar)

        libraryListLabel = TextView(this).apply {
            text = getString(R.string.books_placeholder)
            textSize = 18f
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            setTextColor(Color.rgb(105, 112, 120))
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        content.addView(libraryListLabel, LinearLayout.LayoutParams(-1, 0, 1f))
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
            text = getString(R.string.settings_title)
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

        val scrollView = ScrollView(this).apply {
            isFillViewport = true
            addView(settingsContent)
        }
        drawer.addView(scrollView, LinearLayout.LayoutParams(-1, -1))
        root.addView(drawer, FrameLayout.LayoutParams(dp(320), -1, Gravity.START))
        drawer.post { drawer.translationX = -drawer.width.toFloat() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (drawerOpen) {
                    setDrawerOpen(false)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
        setContentView(root)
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
        connectionExecutor.execute {
            val result = runCatching {
                val urlHost = if (host.contains(":") && !host.startsWith("[")) "[$host]" else host
                val connection = URL("http://$urlHost:$port/opds")
                    .openConnection() as HttpURLConnection
                connection.connectTimeout = CONNECTION_TIMEOUT_MS
                connection.readTimeout = CONNECTION_TIMEOUT_MS
                connection.requestMethod = "GET"
                connection.setRequestProperty("Accept", "application/atom+xml")

                try {
                    val responseCode = connection.responseCode
                    if (responseCode in 200..299) {
                        CatalogResult(responseCode, OpdsParser().parseLibraries(connection.inputStream))
                    } else {
                        CatalogResult(responseCode, emptyList())
                    }
                } finally {
                    connection.disconnect()
                }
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
                } else if (catalog.httpCode !in 200..299) {
                    connectionStatus.text = getString(R.string.opds_response_http_error, catalog.httpCode)
                } else {
                    libraryListLabel.text = if (catalog.libraries.isEmpty()) {
                        getString(R.string.no_libraries_found)
                    } else {
                        catalog.libraries.joinToString(separator = "\n") { "•  $it" }
                    }
                    connectionStatus.text = getString(
                        R.string.libraries_loaded,
                        catalog.libraries.size
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        connectionExecutor.shutdownNow()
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

    private data class CatalogResult(val httpCode: Int, val libraries: List<String>)

    private companion object {
        const val KEY_HOST = "host"
        const val KEY_PORT = "port"
        const val CONNECTION_TIMEOUT_MS = 5_000
    }
}

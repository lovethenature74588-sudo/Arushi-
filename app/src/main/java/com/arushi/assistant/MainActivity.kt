package com.arushi.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var errorOverlay: ScrollView
    private lateinit var errorTitleView: TextView
    private lateinit var errorDetailView: TextView
    private lateinit var urlInputView: EditText
    private lateinit var urlHintView: TextView
    private var pendingPermissionRequest: PermissionRequest? = null
    private var currentAppUrl: String = BuildConfig.ARUSHI_APP_URL
    private var lastLoadFailed: Boolean = false

    private val baseTrustedHosts = setOf(
        "arushi-voice-assistant.ai.studio",
        "ais-pre-2b7ikgdc3rofsxoxksqrzc-207713786973.asia-northeast1.run.app",
        "ais-dev-2b7ikgdc3rofsxoxksqrzc-207713786973.asia-northeast1.run.app"
    )

    companion object {
        private const val REQ_CODE_PERMISSIONS = 1001
        private const val REQ_CODE_AUDIO = 1002
        private const val PREFS_NAME = "arushi_app_prefs"
        private const val KEY_SERVER_URL = "custom_server_url"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        currentAppUrl = loadSavedServerUrl()

        rootContainer = FrameLayout(this)
        rootContainer.setBackgroundColor(Color.parseColor("#F4F6F8"))

        webView = WebView(this)
        rootContainer.addView(
            webView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        errorOverlay = buildErrorOverlay()
        errorOverlay.visibility = View.GONE
        rootContainer.addView(
            errorOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(rootContainer)

        requestInitialPermissions()

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.cacheMode = WebSettings.LOAD_DEFAULT

        webView.addJavascriptInterface(ArushiBridge(this), "AndroidBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: return false
                val host = uri.host?.lowercase() ?: ""

                if (scheme == "tel" || scheme == "whatsapp") {
                    return try {
                        val action = if (scheme == "tel") Intent.ACTION_DIAL else Intent.ACTION_VIEW
                        startActivity(Intent(action, uri))
                        true
                    } catch (_: Exception) {
                        true
                    }
                }

                if ((scheme == "https" || scheme == "http") && host !in getTrustedHosts()) {
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                        true
                    } catch (_: Exception) {
                        false
                    }
                }

                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!lastLoadFailed && url != null && url.startsWith("https://")) {
                    errorOverlay.visibility = View.GONE
                    webView.visibility = View.VISIBLE
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request?.isForMainFrame == true) {
                    val code = errorResponse?.statusCode ?: 0
                    if (code >= 400) {
                        lastLoadFailed = true
                        val failedUrl = request.url?.toString() ?: currentAppUrl
                        val detail = when {
                            code == 401 || code == 403 ->
                                "HTTP $code: This preview URL requires sign-in or is private. Publish the app to get a public URL, then paste it below."
                            code == 404 ->
                                "HTTP 404: Server page was not found at this URL. Check that the app is published and paste the public HTTPS URL below."
                            else ->
                                "HTTP $code returned by:\n$failedUrl\n\nCheck your published app URL or try again."
                        }
                        runOnUiThread {
                            showErrorScreen("Could not load Arushi (HTTP $code)", detail)
                        }
                    }
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    lastLoadFailed = true
                    val desc = error?.description?.toString() ?: "Connection error"
                    runOnUiThread {
                        showErrorScreen(
                            "Connection issue",
                            "Could not reach Arushi ($desc). Check your internet connection or update the server URL below."
                        )
                    }
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                val originHost = request.origin?.host?.lowercase() ?: ""
                if (originHost !in getTrustedHosts()) {
                    request.deny()
                    return
                }

                val wantsAudio = request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                if (!wantsAudio) {
                    request.deny()
                    return
                }

                val hasMic = ContextCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED

                if (hasMic) {
                    runOnUiThread {
                        request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                    }
                } else {
                    pendingPermissionRequest?.deny()
                    pendingPermissionRequest = request
                    ActivityCompat.requestPermissions(
                        this@MainActivity,
                        arrayOf(Manifest.permission.RECORD_AUDIO),
                        REQ_CODE_AUDIO
                    )
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (errorOverlay.visibility != View.VISIBLE && webView.canGoBack()) {
                    webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        loadServerUrl(currentAppUrl)
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun buildErrorOverlay(): ScrollView {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#F4F6F8"))
            isFillViewport = true
        }

        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(36), dp(24), dp(36))
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#E2E8F0"))
            }
        }

        val brandView = TextView(this).apply {
            text = "Arushi"
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F766E"))
        }

        errorTitleView = TextView(this).apply {
            text = "Could not load Arushi"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
            setPadding(0, dp(12), 0, 0)
        }

        errorDetailView = TextView(this).apply {
            text = ""
            textSize = 14f
            setTextColor(Color.parseColor("#475569"))
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(0, dp(8), 0, dp(18))
        }

        val labelView = TextView(this).apply {
            text = "Public Arushi HTTPS URL"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
            setPadding(0, 0, 0, dp(6))
        }

        urlInputView = EditText(this).apply {
            hint = "https://your-published-app.run.app"
            setText(currentAppUrl)
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(Color.parseColor("#0F172A"))
            setHintTextColor(Color.parseColor("#94A3B8"))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F8FAFC"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#CBD5E1"))
            }
        }

        urlHintView = TextView(this).apply {
            text = ""
            textSize = 12f
            setTextColor(Color.parseColor("#B91C1C"))
            setPadding(0, dp(6), 0, dp(12))
            visibility = View.GONE
        }

        val saveAndOpenBtn = Button(this).apply {
            text = "Save URL & Load"
            isAllCaps = false
            setTextColor(Color.WHITE)
            textSize = 14f
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F766E"))
                cornerRadius = dp(12).toFloat()
            }
            setOnClickListener {
                val entered = urlInputView.text.toString().trim()
                val valid = validateHttpsUrl(entered)
                if (valid == null) {
                    urlHintView.text = "Please enter a valid https:// URL."
                    urlHintView.visibility = View.VISIBLE
                } else {
                    urlHintView.visibility = View.GONE
                    saveServerUrl(valid)
                    loadServerUrl(valid)
                }
            }
        }

        val retryBtn = Button(this).apply {
            text = "Retry"
            isAllCaps = false
            setTextColor(Color.parseColor("#0F172A"))
            textSize = 14f
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#CBD5E1"))
            }
            setOnClickListener {
                urlHintView.visibility = View.GONE
                loadServerUrl(currentAppUrl)
            }
        }

        val openBrowserBtn = Button(this).apply {
            text = "Open in Browser"
            isAllCaps = false
            setTextColor(Color.parseColor("#0F766E"))
            textSize = 14f
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = dp(12).toFloat()
            }
            setOnClickListener {
                val valid = validateHttpsUrl(currentAppUrl) ?: return@setOnClickListener
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(valid)))
                } catch (_: Exception) {
                    // Ignore if no browser available
                }
            }
        }

        val btnParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(48)
        ).apply {
            topMargin = dp(12)
        }

        card.addView(brandView)
        card.addView(errorTitleView)
        card.addView(errorDetailView)
        card.addView(labelView)
        card.addView(
            urlInputView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(urlHintView)
        card.addView(saveAndOpenBtn, btnParams)
        card.addView(
            retryBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48)
            ).apply { topMargin = dp(10) }
        )
        card.addView(
            openBrowserBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44)
            ).apply { topMargin = dp(6) }
        )

        wrapper.addView(
            card,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        scroll.addView(wrapper)
        return scroll
    }

    private fun showErrorScreen(title: String, detail: String) {
        errorTitleView.text = title
        errorDetailView.text = detail
        urlInputView.setText(currentAppUrl)
        webView.visibility = View.GONE
        errorOverlay.visibility = View.VISIBLE
    }

    private fun loadServerUrl(url: String) {
        val valid = validateHttpsUrl(url) ?: return
        currentAppUrl = valid
        lastLoadFailed = false
        errorOverlay.visibility = View.GONE
        webView.visibility = View.VISIBLE
        webView.loadUrl(valid)
    }

    private fun validateHttpsUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val uri = try {
            Uri.parse(trimmed)
        } catch (_: Exception) {
            return null
        }
        if (uri.scheme?.lowercase() != "https" || uri.host.isNullOrBlank()) {
            return null
        }
        return uri.toString()
    }

    private fun loadSavedServerUrl(): String {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_SERVER_URL, null)
        return validateHttpsUrl(saved ?: "") ?: BuildConfig.ARUSHI_APP_URL
    }

    private fun saveServerUrl(url: String) {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_SERVER_URL, url).apply()
    }

    private fun getTrustedHosts(): Set<String> {
        val hosts = HashSet(baseTrustedHosts)
        try {
            val savedHost = Uri.parse(currentAppUrl).host?.lowercase()
            if (!savedHost.isNullOrBlank()) {
                hosts.add(savedHost)
            }
        } catch (_: Exception) {
            // Ignore malformed URI
        }
        return hosts
    }

    private fun requestInitialPermissions() {
        val needed = arrayOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE
        ).filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(
                this,
                needed.toTypedArray(),
                REQ_CODE_PERMISSIONS
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CODE_AUDIO) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            val req = pendingPermissionRequest
            pendingPermissionRequest = null
            if (req != null) {
                runOnUiThread {
                    if (granted) {
                        req.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                    } else {
                        req.deny()
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        pendingPermissionRequest?.deny()
        pendingPermissionRequest = null
        webView.removeJavascriptInterface("AndroidBridge")
        webView.destroy()
        super.onDestroy()
    }
}

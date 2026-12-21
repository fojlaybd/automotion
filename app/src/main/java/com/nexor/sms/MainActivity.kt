package com.nexor.sms

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import utlsproxy.Utlsproxy
import java.io.ByteArrayInputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExec = Executors.newSingleThreadExecutor()

    private lateinit var webView: WebView
    private lateinit var etUrl: EditText
    private lateinit var tvStatus: TextView
    private lateinit var tvLogs: TextView
    private lateinit var etNumbers: EditText
    private lateinit var panelBody: LinearLayout
    private lateinit var homeScreen: LinearLayout
    private lateinit var browserScreen: LinearLayout
    private lateinit var btnTogglePanel: Button
    private lateinit var btnStart: Button

    private var localProxyCaCert: X509Certificate? = null
    private var engineScript: String = ""

    private var running = false
    private var paused = false
    private var numbers = mutableListOf<String>()
    private var index = 0
    private var step = "IDLE"
    private var consecutiveErrors = 0
    private var didResend = false
    private var didSeeMore = false
    private var resendReadyAt = 0L
    private var waitUntil = 0L
    private var lastActionAt = 0L
    private var fpSeed = 1337L
    private var tlsProfileName = "Chrome_120"
    private val results = mutableListOf<JSONObject>()

    private val androidUserAgents = listOf(
        "Mozilla/5.0 (Linux; Android 13; 2201117TY) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
        "Mozilla/5.0 (Linux; Android 12; SM-A528B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/106.0.0.0 Mobile Safari/537.36",
        "Mozilla/5.0 (Android 13; Mobile; rv:120.0) Gecko/120.0 Firefox/120.0",
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/106.0.0.0 Mobile Safari/537.36 EdgA/106.0.0.0",
        "Mozilla/5.0 (iPhone; CPU iPhone OS 14_8 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/14.1.2 Mobile/15E148 Safari/604.1"
    )

    private val filePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
            etNumbers.setText(text)
            updateStatusUI()
        } catch (e: Exception) {
            Toast.makeText(this, "Failed to read file: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engineScript = assets.open("nexor_engine.js").bufferedReader().use { it.readText() }

        buildUI()
        setupWebView()
        startLocalTLSProxy()
    }

    private fun pillBg(hex: String, radiusDp: Float = 16f): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(hex))
            cornerRadius = radiusDp * resources.displayMetrics.density
        }
    }

    private fun navigateFromUrlBar() {
        var raw = etUrl.text.toString().trim()
        if (raw.isEmpty()) return
        if (!raw.startsWith("http://") && !raw.startsWith("https://")) {
            raw = if (raw.contains(".")) "https://$raw" else "https://www.google.com/search?q=${android.net.Uri.encode(raw)}"
        }
        webView.loadUrl(raw)
    }

    private fun makeDashboardCard(icon: String, title: String, sub: String, borderHex: String, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = pillBg("#131C31", 16f).apply { setStroke(3, Color.parseColor(borderHex)) }
            setPadding(20, 48, 20, 48)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(10, 10, 10, 10)
            }
            addView(TextView(this@MainActivity).apply {
                text = icon
                textSize = 28f
                gravity = Gravity.CENTER
            })
            addView(TextView(this@MainActivity).apply {
                text = title
                setTextColor(Color.WHITE)
                textSize = 15f
                gravity = Gravity.CENTER
                setPadding(0, 14, 0, 4)
            })
            addView(TextView(this@MainActivity).apply {
                text = sub
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 11f
                gravity = Gravity.CENTER
            })
            setOnClickListener { onClick() }
        }
    }

    private fun openBrowserAt(url: String, showPanel: Boolean) {
        homeScreen.visibility = View.GONE
        browserScreen.visibility = View.VISIBLE
        panelBody.visibility = if (showPanel) View.VISIBLE else View.GONE
        etUrl.setText(url)
        webView.loadUrl(url)
    }

    private fun buildUI() {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0B1120"))
        }

        homeScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 28)
            setBackgroundColor(Color.parseColor("#0B1120"))
        }

        val brandCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg("#131C31", 16f).apply { setStroke(2, Color.parseColor("#1E293B")) }
            setPadding(24, 24, 24, 24)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = 28
            }
        }
        brandCard.addView(TextView(this).apply {
            text = "N"
            textSize = 20f
            setTextColor(Color.parseColor("#38BDF8"))
            gravity = Gravity.CENTER
            background = pillBg("#0F172A", 24f).apply { setStroke(3, Color.parseColor("#38BDF8")) }
            layoutParams = LinearLayout.LayoutParams(96, 96).apply { marginEnd = 20 }
        })
        val brandTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        brandTextCol.addView(TextView(this).apply {
            text = "NEXOR Browser"
            setTextColor(Color.WHITE)
            textSize = 18f
        })
        brandTextCol.addView(TextView(this).apply {
            text = "Active • Anti-Detect TLS & Automation"
            setTextColor(Color.parseColor("#10B981"))
            textSize = 12f
        })
        brandCard.addView(brandTextCol)
        homeScreen.addView(brandCard)

        homeScreen.addView(TextView(this).apply {
            text = "TOOLS & WORKSPACE"
            setTextColor(Color.parseColor("#64748B"))
            textSize = 11f
            setPadding(8, 0, 0, 12)
        })

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(makeDashboardCard("f", "Facebook Forget", "Auto SMS OTP Tool", "#38BDF8") {
            openBrowserAt("https://m.facebook.com/login/identify", true)
        })
        row1.addView(makeDashboardCard("🛡", "TLS & New Device", "Rotate TLS + Wipe Session", "#10B981") {
            triggerManualNewDevice()
        })
        homeScreen.addView(row1)

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(makeDashboardCard("🌐", "Web Browser", "Browse Any Site Fresh", "#A855F7") {
            openBrowserAt("https://www.google.com", false)
        })
        row2.addView(makeDashboardCard("✦", "More Tools Soon", "Coming in next update", "#F59E0B") {
            Toast.makeText(this, "More anti-detect tools coming soon!", Toast.LENGTH_SHORT).show()
        })
        homeScreen.addView(row2)
        root.addView(homeScreen)

        browserScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F172A"))
            visibility = View.GONE
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12, 10, 12, 10)
            setBackgroundColor(Color.parseColor("#0F172A"))
        }

        val btnHome = makeSmallBtn("⌂", "#1E293B") {
            browserScreen.visibility = View.GONE
            homeScreen.visibility = View.VISIBLE
        }
        val btnBack = makeSmallBtn("<", "#1E293B") { if (webView.canGoBack()) webView.goBack() }
        val btnFwd = makeSmallBtn(">", "#1E293B") { if (webView.canGoForward()) webView.goForward() }

        etUrl = EditText(this).apply {
            setText("https://m.facebook.com/login/identify")
            setTextColor(Color.parseColor("#E2E8F0"))
            setHintTextColor(Color.parseColor("#64748B"))
            hint = "Search or enter URL"
            textSize = 12f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            background = pillBg("#1E293B", 18f)
            setPadding(24, 12, 24, 12)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = 6
                marginEnd = 6
            }
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE ||
                    (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                ) {
                    navigateFromUrlBar()
                    true
                } else false
            }
        }

        val btnReload = makeSmallBtn("↻", "#1E293B") { webView.reload() }
        val btnNewSession = makeSmallBtn("New", "#0F766E") { triggerManualNewDevice() }
        btnTogglePanel = makeSmallBtn("NEXOR (0)", "#2563EB") {
            panelBody.visibility = if (panelBody.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        topBar.addView(btnHome)
        topBar.addView(btnBack)
        topBar.addView(btnFwd)
        topBar.addView(etUrl)
        topBar.addView(btnReload)
        topBar.addView(btnNewSession)
        topBar.addView(btnTogglePanel)
        browserScreen.addView(topBar)

        val contentFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        contentFrame.addView(webView)

        panelBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pillBg("#0F172A", 14f).apply { setStroke(2, Color.parseColor("#334155")) }
            setPadding(20, 16, 20, 16)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            ).apply {
                setMargins(18, 12, 18, 12)
            }
        }

        val panelHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 8)
        }
        val title = TextView(this).apply {
            text = "NEXOR SMS"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnLoad = makeSmallBtn("Load .txt", "#334155") { filePicker.launch("text/*") }
        val btnCopy = makeSmallBtn("Copy Sent", "#065F46") { copySentNumbers() }
        val btnHide = makeSmallBtn("_", "#334155") { panelBody.visibility = View.GONE }
        panelHeader.addView(title)
        panelHeader.addView(btnLoad)
        panelHeader.addView(btnCopy)
        panelHeader.addView(btnHide)
        panelBody.addView(panelHeader)

        tvStatus = TextView(this).apply {
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11f
            setPadding(0, 0, 0, 8)
        }
        panelBody.addView(tvStatus)

        etNumbers = EditText(this).apply {
            hint = "+393713429262\n+393715070841"
            setHintTextColor(Color.parseColor("#475569"))
            setTextColor(Color.parseColor("#E2E8F0"))
            setBackgroundColor(Color.parseColor("#020617"))
            textSize = 12f
            minLines = 3
            maxLines = 4
            setPadding(16, 12, 16, 12)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) { updateStatusUI() }
            })
        }
        panelBody.addView(etNumbers)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 10, 0, 10)
        }

        btnStart = makeActionBtn("Start", "#10B981") { startOrResumeAutomation() }
        val btnPause = makeActionBtn("Pause", "#6366F1") { pauseAutomation() }
        val btnSkip = makeActionBtn("Skip", "#0EA5E9") { skipAutomation() }
        val btnStop = makeActionBtn("Stop", "#EF4444") { stopAutomation() }
        val btnClear = makeActionBtn("Clear", "#334155") { clearAutomation() }

        btnRow.addView(btnStart)
        btnRow.addView(btnPause)
        btnRow.addView(btnSkip)
        btnRow.addView(btnStop)
        btnRow.addView(btnClear)
        panelBody.addView(btnRow)

        tvLogs = TextView(this).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            setBackgroundColor(Color.parseColor("#020617"))
            textSize = 11f
            setPadding(14, 10, 14, 10)
            maxLines = 5
            text = "No results yet"
        }
        panelBody.addView(tvLogs)
        contentFrame.addView(panelBody)

        browserScreen.addView(contentFrame)
        root.addView(browserScreen)
        setContentView(root)
        updateStatusUI()
    }

    private fun makeSmallBtn(label: String, hex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 10f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor(hex))
            setPadding(14, 6, 14, 6)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginStart = 8
            layoutParams = lp
            setOnClickListener { onClick() }
        }
    }

    private fun makeActionBtn(label: String, hex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 11f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor(hex))
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginEnd = 6
            layoutParams = lp
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val ws = webView.settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        ws.cacheMode = WebSettings.LOAD_NO_CACHE
        ws.userAgentString = androidUserAgents[0]

        webView.addJavascriptInterface(NexorBridge(), "NexorNative")
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (!url.isNullOrBlank() && !etUrl.hasFocus()) {
                    etUrl.setText(url)
                }
                view?.evaluateJavascript(buildFingerprintJS(fpSeed), null)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!url.isNullOrBlank() && !etUrl.hasFocus()) {
                    etUrl.setText(url)
                }
                view?.evaluateJavascript(buildFingerprintJS(fpSeed), null)
                view?.evaluateJavascript(engineScript, null)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return false
            }

            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                val ca = localProxyCaCert
                val sslCert = error?.certificate
                if (ca != null && sslCert != null && isIssuedByLocalCA(sslCert, ca)) {
                    handler?.proceed()
                } else {
                    handler?.cancel()
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: android.webkit.WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    mainHandler.post {
                        tvLogs.text = "Load error: ${error?.description}"
                    }
                }
            }
        }
    }

    private fun isIssuedByLocalCA(sslCert: SslCertificate, ca: X509Certificate): Boolean {
        return try {
            val bundle = SslCertificate.saveState(sslCert)
            val bytes = bundle.getByteArray("x509-certificate") ?: return false
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate
            cert.verify(ca.publicKey)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun startLocalTLSProxy() {
        bgExec.execute {
            try {
                val port = Utlsproxy.startProxy().toInt()
                val pem = Utlsproxy.getRootCAPEM()
                val cf = CertificateFactory.getInstance("X.509")
                localProxyCaCert = cf.generateCertificate(ByteArrayInputStream(pem.toByteArray())) as X509Certificate
                mainHandler.post {
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                        val proxyCfg = ProxyConfig.Builder()
                            .addProxyRule("127.0.0.1:$port")
                            .build()
                        ProxyController.getInstance().setProxyOverride(proxyCfg, bgExec) {
                            mainHandler.post {
                                webView.loadUrl("https://m.facebook.com/login/identify")
                            }
                        }
                    } else {
                        Toast.makeText(this, "ProxyOverride unsupported on this WebView", Toast.LENGTH_LONG).show()
                        webView.loadUrl("https://m.facebook.com/login/identify")
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    Toast.makeText(this, "TLS Proxy error: ${e.message}", Toast.LENGTH_LONG).show()
                    webView.loadUrl("https://m.facebook.com/login/identify")
                }
            }
        }
    }

    private fun parseInputNumbers(): List<String> {
        return etNumbers.text.toString()
            .split(Regex("\\r?\\n"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private fun startOrResumeAutomation() {
        if (paused) {
            paused = false
            consecutiveErrors = 0
            running = true
            step = "NEXT_NUMBER"
            waitUntil = 0L
            syncKeepScreenOn(true)
            panelBody.visibility = View.GONE
            updateStatusUI()
            triggerNextCycle()
            return
        }
        val list = parseInputNumbers()
        if (list.isEmpty()) {
            Toast.makeText(this, "Please enter phone numbers first.", Toast.LENGTH_SHORT).show()
            return
        }
        numbers = list.toMutableList()
        index = 0
        results.clear()
        consecutiveErrors = 0
        running = true
        paused = false
        step = "NEXT_NUMBER"
        waitUntil = 0L
        syncKeepScreenOn(true)
        panelBody.visibility = View.GONE
        updateStatusUI()
        triggerNextCycle()
    }

    private fun pauseAutomation() {
        if (running) {
            paused = true
            syncKeepScreenOn(false)
            updateStatusUI()
        }
    }

    private fun skipAutomation() {
        if ((running || paused) && index < numbers.size) {
            paused = false
            running = true
            recordAndNext("SKIPPED", "Skipped manually", 300L)
        }
    }

    private fun stopAutomation() {
        running = false
        paused = false
        step = "IDLE"
        waitUntil = 0L
        resendReadyAt = 0L
        syncKeepScreenOn(false)
        updateStatusUI()
    }

    private fun clearAutomation() {
        running = false
        paused = false
        step = "IDLE"
        numbers.clear()
        results.clear()
        index = 0
        consecutiveErrors = 0
        didResend = false
        didSeeMore = false
        waitUntil = 0L
        resendReadyAt = 0L
        etNumbers.setText("")
        syncKeepScreenOn(false)
        updateStatusUI()
    }

    private fun copySentNumbers() {
        val sent = results.filter { it.optString("status") == "OTP SENT" }
            .map { it.optString("num") }
        if (sent.isEmpty()) {
            Toast.makeText(this, "No OTP SENT numbers yet.", Toast.LENGTH_SHORT).show()
            return
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("NEXOR Sent", sent.joinToString("\n")))
        Toast.makeText(this, "Copied ${sent.size} number(s)!", Toast.LENGTH_SHORT).show()
    }

    private fun syncKeepScreenOn(keepOn: Boolean) {
        if (keepOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun playAlert(isError: Boolean) {
        try {
            val vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            val pattern = if (isError) longArrayOf(0, 250, 120, 250, 120, 250) else longArrayOf(0, 200, 100, 350)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(pattern, -1)
            }
        } catch (_: Exception) {}
        try {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90)
            tone.startTone(if (isError) ToneGenerator.TONE_PROP_BEEP2 else ToneGenerator.TONE_PROP_ACK, 400)
        } catch (_: Exception) {}
    }

    private fun triggerManualNewDevice() {
        fpSeed = System.nanoTime() xor (Math.random() * 1e9).toLong()
        val currentUrl = webView.url ?: "https://m.facebook.com/login/identify"
        bgExec.execute {
            tlsProfileName = Utlsproxy.rotateTLSProfile(abs(fpSeed))
            mainHandler.post {
                val cm = CookieManager.getInstance()
                cm.removeAllCookies {
                    cm.flush()
                    WebStorage.getInstance().deleteAllData()
                    webView.clearCache(true)
                    webView.clearHistory()
                    webView.clearFormData()
                    val uaIdx = (abs(fpSeed) % androidUserAgents.size).toInt()
                    webView.settings.userAgentString = androidUserAgents[uaIdx]
                    updateStatusUI()
                    Toast.makeText(this, "New Device: $tlsProfileName", Toast.LENGTH_SHORT).show()
                    webView.loadUrl(currentUrl)
                }
            }
        }
    }

    private fun triggerNextCycle() {
        if (!running || paused) return
        if (index >= numbers.size) {
            running = false
            paused = false
            step = "DONE"
            syncKeepScreenOn(false)
            playAlert(false)
            updateStatusUI()
            return
        }
        didResend = false
        didSeeMore = false
        resendReadyAt = 0L
        fpSeed = System.nanoTime() xor (Math.random() * 1e9).toLong()
        step = "ENTER_NUMBER"
        lastActionAt = System.currentTimeMillis()
        waitUntil = System.currentTimeMillis() + 1200L

        bgExec.execute {
            tlsProfileName = Utlsproxy.rotateTLSProfile(abs(fpSeed))
            mainHandler.post {
                val cm = CookieManager.getInstance()
                cm.removeAllCookies {
                    cm.flush()
                    WebStorage.getInstance().deleteAllData()
                    webView.clearCache(true)
                    webView.clearHistory()
                    webView.clearFormData()
                    val uaIdx = (abs(fpSeed) % androidUserAgents.size).toInt()
                    webView.settings.userAgentString = androidUserAgents[uaIdx]
                    updateStatusUI()
                    webView.loadUrl("https://m.facebook.com/login/identify")
                }
            }
        }
    }

    private fun recordAndNext(status: String, detail: String, waitMs: Long = 1300L) {
        val num = numbers.getOrNull(index) ?: ""
        val row = JSONObject().apply {
            put("num", num)
            put("status", status)
            put("detail", detail)
        }
        results.add(0, row)
        consecutiveErrors = if (status == "OTP SENT" || status == "NOT FOUND") 0 else consecutiveErrors + 1
        index += 1
        if (index >= numbers.size) {
            running = false
            paused = false
            step = "DONE"
            syncKeepScreenOn(false)
            playAlert(false)
            updateStatusUI()
            return
        }
        if (consecutiveErrors >= 10) {
            paused = true
            step = "NEXT_NUMBER"
            syncKeepScreenOn(false)
            playAlert(true)
            updateStatusUI()
            return
        }
        step = "NEXT_NUMBER"
        updateStatusUI()
        mainHandler.postDelayed({ triggerNextCycle() }, waitMs)
    }

    private fun updateStatusUI() {
        val boxCount = parseInputNumbers().size
        val sentCount = results.count { it.optString("status") == "OTP SENT" }
        val nfCount = results.count { it.optString("status") == "NOT FOUND" }
        val stateLabel = when {
            paused -> if (consecutiveErrors >= 10) "Paused (10 errors - Refresh IP)" else "Paused"
            running -> "Running (${(index + 1).coerceAtMost(numbers.size)}/${numbers.size}) • $step • Err: $consecutiveErrors/10"
            step == "DONE" -> "Done (${results.size}/${numbers.size})"
            else -> "Idle"
        }
        tvStatus.text = "$stateLabel | Nums: $boxCount | Sent: $sentCount | NF: $nfCount | TLS: $tlsProfileName"
        btnTogglePanel.text = "NEXOR ($sentCount) • ${if (running && !paused) step else if (paused) "PAUSED" else "IDLE"}"
        btnStart.text = if (paused) "Resume" else if (running) "Running" else "Start"
        tvLogs.text = if (results.isEmpty()) {
            "No results yet"
        } else {
            results.take(5).joinToString("\n") {
                "${it.optString("num")} → ${it.optString("status")} (${it.optString("detail")})"
            }
        }
    }

    private fun buildFingerprintJS(seed: Long): String {
        val s = abs(seed)
        return """
            (function(seed){
                try{
                    if(window.__nexorFpApplied) return;
                    window.__nexorFpApplied = true;
                    const cores=[4,6,8], rams=[3,4,6,8];
                    const gpus=[["Qualcomm","Adreno (TM) 610"],["Qualcomm","Adreno (TM) 619"],["Qualcomm","Adreno (TM) 640"],["ARM","Mali-G57 MC2"],["ARM","Mali-G68 MC4"],["ARM","Mali-G76 MC4"]];
                    const c=cores[seed%cores.length], m=rams[(seed>>2)%rams.length], g=gpus[(seed>>4)%gpus.length];
                    try{Object.defineProperty(navigator,"hardwareConcurrency",{get:()=>c,configurable:true});}catch(e){}
                    try{Object.defineProperty(navigator,"deviceMemory",{get:()=>m,configurable:true});}catch(e){}
                    const nR=(seed%5)-2, nG=((seed>>3)%5)-2;
                    const oGID=CanvasRenderingContext2D.prototype.getImageData;
                    CanvasRenderingContext2D.prototype.getImageData=function(){const img=oGID.apply(this,arguments);if(img&&img.data&&img.data.length>=4){img.data[0]=(img.data[0]+nR+256)%256;img.data[1]=(img.data[1]+nG+256)%256;}return img;};
                    const oTDU=HTMLCanvasElement.prototype.toDataURL;
                    HTMLCanvasElement.prototype.toDataURL=function(){try{if(this.width>0&&this.width<=400){const ctx=this.getContext("2d");if(ctx){const px=oGID.call(ctx,0,0,1,1);px.data[0]=(px.data[0]+nR+256)%256;ctx.putImageData(px,0,0);}}}catch(e){}return oTDU.apply(this,arguments);};
                    const pGL=(P)=>{if(!P||!P.prototype||!P.prototype.getParameter)return;const o=P.prototype.getParameter;P.prototype.getParameter=function(p){if(p===37445)return g[0];if(p===37446)return g[1];return o.apply(this,arguments);};};
                    pGL(window.WebGLRenderingContext);pGL(window.WebGL2RenderingContext);
                    if(window.AudioBuffer&&AudioBuffer.prototype.getChannelData){const oGCD=AudioBuffer.prototype.getChannelData;AudioBuffer.prototype.getChannelData=function(){const a=oGCD.apply(this,arguments);if(a&&a.length>0&&!a.__nx){a.__nx=true;a[0]=a[0]+((seed%7)-3)*1e-7;}return a;};}
                }catch(e){}
            })($s);
        """.trimIndent()
    }

    inner class NexorBridge {
        @JavascriptInterface
        fun getStateJson(): String {
            return JSONObject().apply {
                put("running", running)
                put("paused", paused)
                put("step", step)
                put("currentNumber", numbers.getOrNull(index) ?: "")
                put("didResend", didResend)
                put("didSeeMore", didSeeMore)
                put("resendReadyAt", resendReadyAt)
                put("waitUntil", waitUntil)
                put("lastActionAt", lastActionAt)
            }.toString()
        }

        @JavascriptInterface
        fun updateState(newStep: String, newWaitUntil: Long, newLastActionAt: Long, newDidResend: Boolean, newDidSeeMore: Boolean, newResendReadyAt: Long) {
            mainHandler.post {
                step = newStep
                waitUntil = newWaitUntil
                lastActionAt = newLastActionAt
                didResend = newDidResend
                didSeeMore = newDidSeeMore
                resendReadyAt = newResendReadyAt
                updateStatusUI()
            }
        }

        @JavascriptInterface
        fun recordAndNext(status: String, detail: String, waitMs: Long) {
            mainHandler.post {
                this@MainActivity.recordAndNext(status, detail, waitMs)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        Utlsproxy.stopProxy()
        bgExec.shutdownNow()
    }
}

package com.inflow.premium.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.inflow.premium.R
import com.inflow.premium.data.ApiClient
import com.inflow.premium.data.SessionManager
import com.inflow.premium.databinding.ActivityInvoicePrintBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

class InvoicePrintActivity : AppCompatActivity() {

    private lateinit var binding: ActivityInvoicePrintBinding
    private lateinit var session: SessionManager
    private lateinit var api: ApiClient
    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private var orderNumber: String = "Invoice"
    private var printUrl: String = ""
    private var telegramUrl: String = ""
    private var shareCaption: String = ""
    private var autoExportJpg: Boolean = false
    private var autoShareJpg: Boolean = false
    private var branchId: Int = 0
    private var showSignature: Boolean = true
    private var isLabelPreview: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val isDark = ThemeHelper.isNightMode(this)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }

        binding = ActivityInvoicePrintBinding.inflate(layoutInflater)
        setContentView(binding.root)
        session = SessionManager(this)
        api = ApiClient(session)

        applyFloatingInsets()

        orderNumber = intent.getStringExtra(EXTRA_ORDER_NUMBER) ?: "Invoice"
        val rawPrintUrl = intent.getStringExtra(EXTRA_PRINT_URL).orEmpty()
        autoExportJpg = intent.getBooleanExtra(EXTRA_AUTO_EXPORT_JPG, false)
        autoShareJpg = intent.getBooleanExtra(EXTRA_AUTO_SHARE_JPG, false)
        branchId = intent.getIntExtra(EXTRA_BRANCH_ID, 0)
        val hasSigExtra = intent.hasExtra(EXTRA_SHOW_SIGNATURE)
        showSignature = intent.getBooleanExtra(EXTRA_SHOW_SIGNATURE, true)

        val wantsAutoJpg = autoExportJpg || autoShareJpg
        var resolvedUrl = if (rawPrintUrl.startsWith("http")) rawPrintUrl else "${session.baseUrl}$rawPrintUrl"
        isLabelPreview = resolvedUrl.contains("type=label", ignoreCase = true)

        if (resolvedUrl.isNotBlank()) {
            resolvedUrl = appendQueryParam(resolvedUrl, "mobile", "1")
            if (!isLabelPreview && hasSigExtra) {
                resolvedUrl = appendQueryParam(resolvedUrl, "sig", if (showSignature) "1" else "0")
            }
            if (wantsAutoJpg) {
                resolvedUrl = appendQueryParam(resolvedUrl, "autojpg", "1")
            }
        }
        printUrl = resolvedUrl

        telegramUrl = intent.getStringExtra(EXTRA_TELEGRAM_URL).orEmpty()
        shareCaption = intent.getStringExtra(EXTRA_SHARE_CAPTION).orEmpty()
        val customTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val customPrintBtnText = intent.getStringExtra(EXTRA_PRINT_BTN_TEXT).orEmpty()

        binding.tvTitle.text = customTitle.ifBlank { orderNumber }
        if (customPrintBtnText.isNotBlank()) {
            binding.btnPrintInvoice.text = customPrintBtnText
        }

        // Delivery labels don't need invoice signature toggle, JPG or PDF buttons
        if (isLabelPreview) {
            binding.btnToggleSig.visibility = View.GONE
            binding.btnExportJpg.visibility = View.GONE
            binding.btnExportPdf.visibility = View.GONE
        } else {
            renderSigCapsule()
            if (!hasSigExtra) {
                uiScope.launch {
                    try {
                        showSignature = api.getInvoiceShowSignature(if (branchId > 0) branchId else null)
                        renderSigCapsule()
                    } catch (_: Exception) {
                    }
                }
            }
        }

        binding.btnBack.setOnClickListener { finish() }
        binding.btnToggleSig.setOnClickListener { toggleSignatureLive() }
        binding.btnShareInvoice.setOnClickListener { shareInvoice() }
        binding.btnExportJpg.setOnClickListener { exportJpgToGallery() }
        binding.btnExportPdf.setOnClickListener { exportPdfOrPrint() }
        binding.btnPrintInvoice.setOnClickListener { printWebPage() }

        binding.webInvoice.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
        }

        binding.webInvoice.addJavascriptInterface(
            GallerySaver.AndroidGalleryBridge(
                context = this,
                saveToGallery = !autoShareJpg,
                onCompleteWithFile = { ok, info, cachedFile ->
                    if (autoShareJpg) {
                        if (ok && cachedFile != null) {
                            launchImageShareChooser(cachedFile)
                            Handler(Looper.getMainLooper()).postDelayed({ finish() }, 400)
                        } else {
                            Toast.makeText(this, "Share failed: $info", Toast.LENGTH_LONG).show()
                        }
                    } else {
                        val msg = if (ok) "Saved $info to Gallery!" else "Export failed: $info"
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                        if (autoExportJpg) {
                            Handler(Looper.getMainLooper()).postDelayed({ finish() }, 1200)
                        }
                    }
                }
            ),
            "AndroidGalleryBridge"
        )

        binding.webInvoice.setDownloadListener { url, _, _, _, _ ->
            if (url != null && url.startsWith("data:image/")) {
                if (autoShareJpg) {
                    val (ok, cachedFile) = GallerySaver.saveDataUrlToCache(this, "Invoice_$orderNumber.jpg", url)
                    if (ok && cachedFile != null) {
                        launchImageShareChooser(cachedFile)
                        Handler(Looper.getMainLooper()).postDelayed({ finish() }, 400)
                    } else {
                        Toast.makeText(this, "Share image failed", Toast.LENGTH_LONG).show()
                    }
                } else {
                    val (ok, info) = GallerySaver.saveDataUrlToGallery(this, "Invoice_$orderNumber.jpg", url)
                    val msg = if (ok) "Saved $info to Gallery!" else "Export failed: $info"
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    if (autoExportJpg) {
                        Handler(Looper.getMainLooper()).postDelayed({ finish() }, 1200)
                    }
                }
            }
        }

        binding.webInvoice.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (!isLabelPreview) {
                    val isDarkTheme = ThemeHelper.isNightMode(this@InvoicePrintActivity)
                    view?.evaluateJavascript(
                        """
                        (function() {
                            document.body.classList.add('mobile-app-preview');
                            if ($isDarkTheme) {
                                document.body.classList.add('mobile-theme-dark');
                            } else {
                                document.body.classList.remove('mobile-theme-dark');
                            }
                            if (typeof setInvoiceZoom === 'function') { setInvoiceZoom('fit', true); }
                            ${if (hasSigExtra) "if (typeof setInvoiceSignatureVisible === 'function') { setInvoiceSignatureVisible($showSignature); }" else ""}
                        })();
                        """.trimIndent(),
                        null
                    )
                }
            }
        }

        if (printUrl.isNotBlank()) {
            when {
                autoShareJpg -> Toast.makeText(this, "Preparing invoice image to share...", Toast.LENGTH_SHORT).show()
                autoExportJpg -> Toast.makeText(this, "Exporting invoice JPG to Gallery...", Toast.LENGTH_SHORT).show()
            }
            binding.webInvoice.loadUrl(printUrl)
        } else {
            Toast.makeText(this, "Print URL unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    private fun applyFloatingInsets() {
        val dp = resources.displayMetrics.density
        ViewCompat.setOnApplyWindowInsetsListener(binding.invoiceRoot) { _, windowInsets ->
            val bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.topFloatingBar.setPadding(
                (14 * dp).toInt(),
                bars.top + (8 * dp).toInt(),
                (14 * dp).toInt(),
                (6 * dp).toInt()
            )
            val topScrimLp = binding.topScrim.layoutParams
            topScrimLp.height = bars.top + (68 * dp).toInt()
            binding.topScrim.layoutParams = topScrimLp

            binding.bottomFloatingBar.setPadding(
                (14 * dp).toInt(),
                0,
                (14 * dp).toInt(),
                bars.bottom + (10 * dp).toInt()
            )
            val botScrimLp = binding.bottomScrim.layoutParams
            botScrimLp.height = bars.bottom + (86 * dp).toInt()
            binding.bottomScrim.layoutParams = botScrimLp
            windowInsets
        }
        ViewCompat.requestApplyInsets(binding.invoiceRoot)
    }

    private fun appendQueryParam(url: String, key: String, value: String): String {
        if (url.contains("$key=", ignoreCase = true)) return url
        return if (url.contains("?")) "$url&$key=$value" else "$url?$key=$value"
    }

    private fun renderSigCapsule() {
        val btn = binding.btnToggleSig
        if (showSignature) {
            val active = ContextCompat.getColor(this, R.color.primary)
            val bg = ContextCompat.getColor(this, R.color.pill_teal_soft_bg)
            btn.backgroundTintList = ColorStateList.valueOf(bg)
            btn.strokeColor = ColorStateList.valueOf(active)
            btn.setTextColor(active)
            btn.iconTint = ColorStateList.valueOf(active)
            btn.alpha = 1f
        } else {
            val muted = ContextCompat.getColor(this, R.color.text_secondary)
            val bg = ContextCompat.getColor(this, R.color.surface_card)
            val stroke = ContextCompat.getColor(this, R.color.surface_stroke)
            btn.backgroundTintList = ColorStateList.valueOf(bg)
            btn.strokeColor = ColorStateList.valueOf(stroke)
            btn.setTextColor(muted)
            btn.iconTint = ColorStateList.valueOf(muted)
            btn.alpha = 0.8f
        }
    }

    private fun toggleSignatureLive() {
        val next = !showSignature
        showSignature = next
        renderSigCapsule()
        binding.webInvoice.evaluateJavascript(
            "if (typeof setInvoiceSignatureVisible === 'function') { setInvoiceSignatureVisible($next); } else if (typeof toggleSignatureDisplay === 'function') { toggleSignatureDisplay($next); }",
            null
        )
        uiScope.launch {
            try {
                api.setInvoiceShowSignature(next, if (branchId > 0) branchId else null)
                Toast.makeText(
                    this@InvoicePrintActivity,
                    if (next) "Signature shown" else "Signature hidden",
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Toast.makeText(this@InvoicePrintActivity, e.message ?: "Failed to save signature setting", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun launchImageShareChooser(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("Invoice Image", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, null).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(chooser)
    }

    private fun shareInvoice() {
        autoShareJpg = true
        Toast.makeText(this, "Preparing invoice image to share...", Toast.LENGTH_SHORT).show()
        binding.webInvoice.evaluateJavascript(
            """
            (function() {
                if (typeof exportInvoiceToJpg === 'function') { exportInvoiceToJpg(); return 'fn'; }
                if (typeof exportInvoiceAsJpg === 'function') { exportInvoiceAsJpg(); return 'fn'; }
                var btn = document.querySelector('#exportInvoiceJpgBtn, [onclick*="exportInvoiceToJpg"], #btnExportJpg, .btn-export-jpg');
                if (btn) { btn.click(); return 'btn'; }
                return 'none';
            })();
            """.trimIndent()
        ) { result ->
            if (result == "\"none\"" || result == "null") {
                val base = printUrl.replace("&autojpg=1", "").replace("?autojpg=1", "")
                if (base.isNotBlank()) {
                    val reloadUrl = appendQueryParam(base, "autojpg", "1")
                    binding.webInvoice.loadUrl(reloadUrl)
                }
            }
        }
    }

    private fun exportJpgToGallery() {
        autoShareJpg = false
        Toast.makeText(this, "Saving invoice JPG to Gallery...", Toast.LENGTH_SHORT).show()
        binding.webInvoice.evaluateJavascript(
            """
            (function() {
                if (typeof exportInvoiceToJpg === 'function') { exportInvoiceToJpg(); return 'fn'; }
                if (typeof exportInvoiceAsJpg === 'function') { exportInvoiceAsJpg(); return 'fn'; }
                return 'none';
            })();
            """.trimIndent(),
            null
        )
    }

    private fun exportPdfOrPrint() {
        // Android's Print Manager generates crisp vector PDF ("Save as PDF") natively & reliably
        printWebPage()
    }

    private fun printWebPage() {
        val printManager = getSystemService(Context.PRINT_SERVICE) as? PrintManager
        if (printManager == null) {
            Toast.makeText(this, "Print service not available", Toast.LENGTH_SHORT).show()
            return
        }
        val attrsBuilder = PrintAttributes.Builder()
            .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
        if (!isLabelPreview) {
            attrsBuilder.setMediaSize(PrintAttributes.MediaSize.ISO_A5)
            attrsBuilder.setMinMargins(PrintAttributes.Margins.NO_MARGINS)
        }
        val attrs = attrsBuilder.build()

        // Ensure mobile-app-preview dark background & fit-zoom are cleared BEFORE Android renders PDF pages
        binding.webInvoice.evaluateJavascript(
            "if (typeof window.prepareForNativePrint === 'function') { window.prepareForNativePrint(); } else { 'ok'; }"
        ) {
            val jobName = "inFlow_$orderNumber"
            val adapter = binding.webInvoice.createPrintDocumentAdapter(jobName)
            printManager.print(jobName, adapter, attrs)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) {
            binding.webInvoice.onResume()
            if (!isLabelPreview) {
                binding.webInvoice.evaluateJavascript(
                    "if (typeof window.restoreAfterNativePrint === 'function') { window.restoreAfterNativePrint(); }",
                    null
                )
            }
        }
    }

    override fun onPause() {
        if (::binding.isInitialized) {
            binding.webInvoice.onPause()
        }
        super.onPause()
    }

    override fun onDestroy() {
        uiScope.cancel()
        if (::binding.isInitialized) {
            binding.webInvoice.stopLoading()
            binding.webInvoice.loadUrl("about:blank")
            binding.webInvoice.removeAllViews()
            binding.webInvoice.destroy()
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ORDER_NUMBER = "extra_order_number"
        const val EXTRA_PRINT_URL = "extra_print_url"
        const val EXTRA_TELEGRAM_URL = "extra_telegram_url"
        const val EXTRA_SHARE_CAPTION = "extra_share_caption"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_PRINT_BTN_TEXT = "extra_print_btn_text"
        const val EXTRA_AUTO_EXPORT_JPG = "extra_auto_export_jpg"
        const val EXTRA_AUTO_SHARE_JPG = "extra_auto_share_jpg"
        const val EXTRA_BRANCH_ID = "extra_branch_id"
        const val EXTRA_SHOW_SIGNATURE = "extra_show_signature"
    }
}

package com.inflow.premium.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.inflow.premium.MainActivity
import com.inflow.premium.R
import com.inflow.premium.data.ApiClient
import com.inflow.premium.data.ChatAccountItem
import com.inflow.premium.data.ChatConversationItem
import com.inflow.premium.data.SessionManager
import com.inflow.premium.databinding.ActivityChatControlBinding
import com.inflow.premium.databinding.ItemChatConversationBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

class ChatControlActivity : AppCompatActivity() {

    private lateinit var binding: ActivityChatControlBinding
    private lateinit var session: SessionManager
    private lateinit var api: ApiClient
    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private var activeFilter: String = "all" // all | telegram | facebook | unread
    private var directWebMode: String? = null // null | telegram | facebook
    private var telegramWebLoaded: Boolean = false
    private var facebookWebLoaded: Boolean = false
    private var connectedApiAccounts: Int = 0
    private var currentQuery: String = ""
    private var searchJob: Job? = null
    private var pollJob: Job? = null
    private lateinit var adapter: ConversationAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = SessionManager(this)
        if (!session.isLoggedIn()) {
            finish()
            return
        }
        binding = ActivityChatControlBinding.inflate(layoutInflater)
        setContentView(binding.root)
        api = ApiClient(session)

        EdgeToEdgeHelper.apply(
            activity = this,
            rootView = binding.root,
            topContentView = binding.topHeader,
            topScrimView = binding.topScrim,
            bottomNavContainer = null,
            bottomScrimView = null,
            scrollableView = binding.scrollChatInbox,
            extraTopDp = 4,
            extraBottomScrollDp = 32
        )
        binding.topHeader.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val topH = v.height
            if (topH > 0) {
                if (binding.scrollChatInbox.paddingTop != topH + 8) {
                    binding.scrollChatInbox.setPadding(
                        binding.scrollChatInbox.paddingLeft,
                        topH + 8,
                        binding.scrollChatInbox.paddingRight,
                        binding.scrollChatInbox.paddingBottom
                    )
                }
                if (binding.directWebContainer.paddingTop != topH) {
                    binding.directWebContainer.setPadding(0, topH, 0, 0)
                }
            }
        }

        setupDirectWebView(binding.webTelegramDirect)
        setupDirectWebView(binding.webFacebookDirect)

        adapter = ConversationAdapter(
            uiScope,
            session.baseUrl,
            onClick = { conv ->
                startActivity(
                    Intent(this, ChatThreadActivity::class.java)
                        .putExtra(ChatThreadActivity.EXTRA_CONVERSATION_ID, conv.id)
                        .putExtra(ChatThreadActivity.EXTRA_PARTICIPANT_NAME, conv.participantName)
                        .putExtra(ChatThreadActivity.EXTRA_PLATFORM, conv.platform)
                        .putExtra(ChatThreadActivity.EXTRA_CHANNEL_SUB, conv.accountName)
                )
            },
            onLongClick = { conv -> openConversationActions(conv) }
        )
        binding.rvChatInbox.layoutManager = LinearLayoutManager(this)
        binding.rvChatInbox.adapter = adapter

        binding.btnChatBack.setOnClickListener { handleBackAction() }
        binding.btnChatSync.setOnClickListener {
            when (directWebMode) {
                "telegram" -> binding.webTelegramDirect.reload()
                "facebook" -> binding.webFacebookDirect.reload()
                else -> {
                    Toast.makeText(this, "Syncing Telegram & Facebook messages...", Toast.LENGTH_SHORT).show()
                    loadInbox(syncNow = true)
                }
            }
        }
        binding.btnChatAccounts.setOnClickListener { openAccountsMenu() }
        binding.btnEmptyConnect.setOnClickListener { openAccountsMenu() }
        binding.btnQuickLoginFacebook.setOnClickListener { openDirectWebChannel("facebook") }
        binding.btnQuickLoginTelegram.setOnClickListener { openDirectWebChannel("telegram") }
        binding.btnWebNewSo.setOnClickListener {
            startActivity(
                Intent(this, SalesOrderDetailActivity::class.java)
                    .putExtra(SalesOrderDetailActivity.EXTRA_ORDER_ID, 0)
            )
        }
        binding.swipeChatInbox.setOnRefreshListener { loadInbox(syncNow = true) }

        binding.chipFilterAll.setOnClickListener { closeDirectWebToInbox("all") }
        binding.chipFilterTelegram.setOnClickListener {
            if (connectedApiAccounts == 0) openDirectWebChannel("telegram") else closeDirectWebToInbox("telegram")
        }
        binding.chipFilterFacebook.setOnClickListener {
            if (connectedApiAccounts == 0) openDirectWebChannel("facebook") else closeDirectWebToInbox("facebook")
        }
        binding.chipFilterUnread.setOnClickListener { closeDirectWebToInbox("unread") }

        binding.etChatSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim().orEmpty()
                if (q == currentQuery) return
                currentQuery = q
                searchJob?.cancel()
                searchJob = uiScope.launch {
                    delay(260)
                    loadInbox(syncNow = false)
                }
            }
        })

        updateFilterUi()
        loadInbox(syncNow = true)
    }

    override fun onResume() {
        super.onResume()
        loadInbox(syncNow = false)
        startPolling()
    }

    override fun onPause() {
        super.onPause()
        pollJob?.cancel()
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = uiScope.launch {
            while (isActive) {
                delay(10_000)
                loadInbox(syncNow = false, silent = true)
            }
        }
    }

    @Suppress("SetJavaScriptEnabled")
    private fun setupDirectWebView(wv: WebView) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(wv, true)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            userAgentString = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        }
        wv.webChromeClient = WebChromeClient()
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString().orEmpty()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    return false
                }
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                CookieManager.getInstance().flush()
            }
        }
    }

    private fun openDirectWebChannel(channel: String) {
        directWebMode = channel
        activeFilter = channel
        updateFilterUi()
        binding.etChatSearch.visibility = View.GONE
        binding.swipeChatInbox.visibility = View.GONE
        binding.directWebContainer.visibility = View.VISIBLE

        if (channel == "facebook") {
            binding.webTelegramDirect.visibility = View.GONE
            binding.webFacebookDirect.visibility = View.VISIBLE
            binding.tvChatStatusSub.text = "Facebook Page • Normal Login"
            if (!facebookWebLoaded) {
                facebookWebLoaded = true
                binding.webFacebookDirect.loadUrl("https://business.facebook.com/latest/inbox/all")
            }
        } else {
            binding.webFacebookDirect.visibility = View.GONE
            binding.webTelegramDirect.visibility = View.VISIBLE
            binding.tvChatStatusSub.text = "Telegram • Normal Login"
            if (!telegramWebLoaded) {
                telegramWebLoaded = true
                binding.webTelegramDirect.loadUrl("https://web.telegram.org/k/")
            }
        }
    }

    private fun closeDirectWebToInbox(filter: String) {
        directWebMode = null
        binding.directWebContainer.visibility = View.GONE
        binding.etChatSearch.visibility = View.VISIBLE
        binding.swipeChatInbox.visibility = View.VISIBLE
        setFilter(filter)
    }

    private fun handleBackAction() {
        when (directWebMode) {
            "facebook" -> {
                if (binding.webFacebookDirect.canGoBack()) {
                    binding.webFacebookDirect.goBack()
                    return
                }
                closeDirectWebToInbox("all")
            }
            "telegram" -> {
                if (binding.webTelegramDirect.canGoBack()) {
                    binding.webTelegramDirect.goBack()
                    return
                }
                closeDirectWebToInbox("all")
            }
            else -> finish()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        handleBackAction()
    }

    private fun setFilter(f: String) {
        activeFilter = f
        updateFilterUi()
        loadInbox(syncNow = false)
    }

    private fun updateFilterUi() {
        val activeBg = Color.parseColor("#0A6E80")
        val bodyColor = ContextCompat.getColor(this, R.color.text_body)

        fun styleTextChip(tv: TextView, selected: Boolean) {
            if (selected) {
                tv.setBackgroundResource(R.drawable.bg_pill_teal_solid)
                tv.backgroundTintList = ColorStateList.valueOf(activeBg)
                tv.setTextColor(Color.WHITE)
            } else {
                tv.setBackgroundResource(R.drawable.bg_floating_top_capsule)
                tv.backgroundTintList = null
                tv.setTextColor(bodyColor)
            }
        }

        fun styleIconChip(box: LinearLayout, tv: TextView, selected: Boolean) {
            if (selected) {
                box.setBackgroundResource(R.drawable.bg_pill_teal_solid)
                box.backgroundTintList = ColorStateList.valueOf(activeBg)
                tv.setTextColor(Color.WHITE)
            } else {
                box.setBackgroundResource(R.drawable.bg_floating_top_capsule)
                box.backgroundTintList = null
                tv.setTextColor(bodyColor)
            }
        }

        styleTextChip(binding.chipFilterAll, activeFilter == "all")
        styleIconChip(binding.chipFilterTelegram, binding.tvFilterTelegram, activeFilter == "telegram")
        styleIconChip(binding.chipFilterFacebook, binding.tvFilterFacebook, activeFilter == "facebook")
        styleTextChip(binding.chipFilterUnread, activeFilter == "unread")
    }

    private fun loadInbox(syncNow: Boolean, silent: Boolean = false) {
        if (!silent) binding.swipeChatInbox.isRefreshing = true
        val plat = if (activeFilter == "telegram" || activeFilter == "facebook") activeFilter else "all"
        val unreadOnly = activeFilter == "unread"

        uiScope.launch {
            try {
                val res = api.getChatInbox(
                    platform = plat,
                    unreadOnly = unreadOnly,
                    query = currentQuery,
                    syncNow = syncNow
                )
                connectedApiAccounts = res.connectedAccountsCount
                if (directWebMode == null) {
                    binding.tvChatStatusSub.text = when {
                        res.connectedAccountsCount == 0 -> "Telegram & Facebook"
                        res.totalUnread > 0 -> "${res.connectedAccountsCount} channels • ${res.totalUnread} unread"
                        else -> "${res.connectedAccountsCount} channels active"
                    }
                }
                binding.btnChatAccounts.text = if (res.connectedAccountsCount > 0) "Channels (${res.connectedAccountsCount})" else "Login"

                adapter.submitList(res.conversations)
                if (res.conversations.isEmpty()) {
                    binding.cardConversationsList.visibility = View.GONE
                    binding.cardChatEmpty.visibility = View.VISIBLE
                    if (res.connectedAccountsCount > 0) {
                        binding.tvChatEmptyTitle.text = "No matching conversations"
                        binding.tvChatEmptySub.text = "Pull down to sync or wait for incoming customer messages on your connected Telegram & Facebook channels."
                        binding.btnEmptyConnect.text = "Manage Connected Channels"
                    } else {
                        binding.tvChatEmptyTitle.text = "Chat Box • Unified Inbox"
                        binding.tvChatEmptySub.text = "Connect your Telegram account (Phone OTP or Bot) and Facebook Page Inbox to manage all customer chats mixed in chronological order."
                        binding.btnEmptyConnect.text = "+ Connect Telegram / Facebook"
                    }
                } else {
                    binding.cardChatEmpty.visibility = View.GONE
                    binding.cardConversationsList.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                if (!silent) {
                    Toast.makeText(this@ChatControlActivity, e.message ?: "Failed to load inbox", Toast.LENGTH_SHORT).show()
                }
            } finally {
                binding.swipeChatInbox.isRefreshing = false
            }
        }
    }

    private fun openAccountsMenu() {
        uiScope.launch {
            val accResp = try {
                api.getChatAccounts()
            } catch (_: Exception) {
                null
            }
            val accounts = accResp?.accounts.orEmpty()
            val items = mutableListOf<String>()
            items.add("Facebook Normal Login (Email & Password)")
            items.add("Telegram Normal Login (Phone / QR)")
            items.add("API Sync: Telegram Phone + OTP (Telethon)")
            items.add("API Sync: Telegram Bot (@BotFather Token)")
            items.add("API Sync: Facebook Page Token")
            for (a in accounts) {
                val pLabel = if (a.platform == "facebook") "Connected FB" else "Connected TG"
                items.add("$pLabel: ${a.displayName} (Tap to disconnect)")
            }

            LiquidGlassDialog.builder(this@ChatControlActivity)
                .setTitle("Chat Box Login")
                .setItems(items.toTypedArray()) { _, which ->
                    when (which) {
                        0 -> openDirectWebChannel("facebook")
                        1 -> openDirectWebChannel("telegram")
                        2 -> showTelegramPhoneLoginStep1()
                        3 -> showTelegramBotDialog()
                        4 -> showFacebookPageConnectDialog(accResp?.fbWebhookUrl.orEmpty(), accResp?.fbVerifyToken.orEmpty())
                        else -> {
                            val acc = accounts.getOrNull(which - 5)
                            if (acc != null) confirmDisconnectAccount(acc)
                        }
                    }
                }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    private fun showDirectWebInboxPicker() {
        val opts = arrayOf(
            "Telegram Web: web.telegram.org",
            "Facebook Page Inbox: Meta Business Suite"
        )
        LiquidGlassDialog.builder(this)
            .setTitle("Open Direct Web Login")
            .setItems(opts) { _, which ->
                val url = if (which == 0) "https://web.telegram.org/k/" else "https://business.facebook.com/latest/inbox/all"
                startActivity(Intent(this, MainActivity::class.java).putExtra("extra_url", url))
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun confirmDisconnectAccount(acc: ChatAccountItem) {
        LiquidGlassDialog.builder(this)
            .setTitle("Disconnect ${acc.displayName}?")
            .setMessage("Remove this ${acc.platform.uppercase(Locale.US)} channel and its synced chats from Chat Box?")
            .setPositiveButton("Disconnect") { _, _ ->
                uiScope.launch {
                    try {
                        val msg = api.deleteChatAccount(acc.id)
                        Toast.makeText(this@ChatControlActivity, msg, Toast.LENGTH_SHORT).show()
                        loadInbox(syncNow = false)
                    } catch (e: Exception) {
                        Toast.makeText(this@ChatControlActivity, e.message ?: "Failed", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun makeStyledInput(hintText: String, inputTypeFlags: Int = InputType.TYPE_CLASS_TEXT): EditText {
        val dp = resources.displayMetrics.density
        return EditText(this).apply {
            hint = hintText
            inputType = inputTypeFlags
            setBackgroundResource(R.drawable.bg_search_box_clean)
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            setTextColor(ContextCompat.getColor(this@ChatControlActivity, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(this@ChatControlActivity, R.color.text_muted))
            textSize = 13.5f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * dp).toInt(); bottomMargin = (10 * dp).toInt() }
        }
    }

    private fun showTelegramPhoneLoginStep1() {
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), 0)
        }
        box.addView(TextView(this).apply {
            text = "Get your API ID & API Hash once at my.telegram.org → API development tools, then enter your phone number to receive an OTP login code."
            setTextColor(ContextCompat.getColor(this@ChatControlActivity, R.color.text_secondary))
            textSize = 12f
            setPadding(0, 0, 0, (8 * dp).toInt())
        })
        val etApiId = makeStyledInput("Telegram API ID (e.g. 12345678)", InputType.TYPE_CLASS_NUMBER)
        val etApiHash = makeStyledInput("Telegram API Hash (32-char hex)")
        val etPhone = makeStyledInput("Phone Number (e.g. +85512345678)", InputType.TYPE_CLASS_PHONE)
        box.addView(etApiId)
        box.addView(etApiHash)
        box.addView(etPhone)

        LiquidGlassDialog.builder(this)
            .setTitle("Login Telegram Account")
            .setView(box)
            .setPositiveButton("Send OTP Code") { _, _ ->
                val apiId = etApiId.text.toString().trim()
                val apiHash = etApiHash.text.toString().trim()
                val phone = etPhone.text.toString().trim()
                if (apiId.isBlank() || apiHash.isBlank() || phone.isBlank()) {
                    Toast.makeText(this, "Fill in API ID, API Hash, and Phone", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Toast.makeText(this, "Requesting Telegram OTP...", Toast.LENGTH_SHORT).show()
                uiScope.launch {
                    try {
                        val (codeHash, tempSession, msg) = api.sendTelegramPhoneCode(apiId, apiHash, phone)
                        Toast.makeText(this@ChatControlActivity, msg, Toast.LENGTH_LONG).show()
                        showTelegramPhoneLoginStep2(apiId, apiHash, phone, codeHash, tempSession)
                    } catch (e: Exception) {
                        Toast.makeText(this@ChatControlActivity, e.message ?: "Failed to send OTP", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showTelegramPhoneLoginStep2(
        apiId: String,
        apiHash: String,
        phone: String,
        codeHash: String,
        tempSession: String
    ) {
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), 0)
        }
        val etCode = makeStyledInput("Enter Telegram OTP Code", InputType.TYPE_CLASS_NUMBER)
        val et2fa = makeStyledInput("2FA Cloud Password (leave blank if none)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        box.addView(etCode)
        box.addView(et2fa)

        LiquidGlassDialog.builder(this)
            .setTitle("Verify Telegram OTP ($phone)")
            .setView(box)
            .setPositiveButton("Verify & Sync Chats") { _, _ ->
                val code = etCode.text.toString().trim()
                val pw = et2fa.text.toString().trim()
                if (code.isBlank()) {
                    Toast.makeText(this, "Enter the OTP code", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Toast.makeText(this, "Signing in & syncing Telegram chats...", Toast.LENGTH_SHORT).show()
                uiScope.launch {
                    try {
                        val msg = api.verifyTelegramPhoneCode(apiId, apiHash, phone, code, codeHash, tempSession, pw)
                        Toast.makeText(this@ChatControlActivity, msg, Toast.LENGTH_LONG).show()
                        loadInbox(syncNow = false)
                    } catch (e: Exception) {
                        Toast.makeText(this@ChatControlActivity, e.message ?: "OTP verification failed", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showTelegramBotDialog() {
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), 0)
        }
        box.addView(TextView(this).apply {
            text = "Paste your Telegram Bot Token from @BotFather. Live webhook will be registered automatically."
            setTextColor(ContextCompat.getColor(this@ChatControlActivity, R.color.text_secondary))
            textSize = 12f
        })
        val etToken = makeStyledInput("123456789:AAH...")
        box.addView(etToken)

        LiquidGlassDialog.builder(this)
            .setTitle("Connect Telegram Bot")
            .setView(box)
            .setPositiveButton("Connect Bot") { _, _ ->
                val tok = etToken.text.toString().trim()
                if (tok.isBlank()) return@setPositiveButton
                uiScope.launch {
                    try {
                        val msg = api.connectTelegramBot(tok)
                        Toast.makeText(this@ChatControlActivity, msg, Toast.LENGTH_LONG).show()
                        loadInbox(syncNow = false)
                    } catch (e: Exception) {
                        Toast.makeText(this@ChatControlActivity, e.message ?: "Bot connect failed", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showFacebookPageConnectDialog(webhookUrl: String, verifyToken: String) {
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), 0)
        }
        box.addView(TextView(this).apply {
            text = "Paste a Facebook Page Access Token (with pages_messaging & pages_manage_metadata). Existing Page Inbox messages sync immediately."
            setTextColor(ContextCompat.getColor(this@ChatControlActivity, R.color.text_secondary))
            textSize = 12f
        })
        val etPageToken = makeStyledInput("EAAG... Facebook Page Access Token")
        box.addView(etPageToken)

        if (webhookUrl.isNotBlank()) {
            val whInfo = TextView(this).apply {
                text = "Webhook URL (tap to copy):\n$webhookUrl\nVerify Token: $verifyToken"
                setTextColor(Color.parseColor("#0A6E80"))
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setPadding((8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
                setBackgroundResource(R.drawable.bg_product_thumb)
                setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("FB Webhook", "URL: $webhookUrl\nVerify Token: $verifyToken"))
                    Toast.makeText(this@ChatControlActivity, "Copied Webhook URL & Verify Token", Toast.LENGTH_SHORT).show()
                }
            }
            box.addView(whInfo)
        }

        LiquidGlassDialog.builder(this)
            .setTitle("Connect Facebook Page Inbox")
            .setView(box)
            .setPositiveButton("Connect & Sync Inbox") { _, _ ->
                val tok = etPageToken.text.toString().trim()
                if (tok.isBlank()) {
                    Toast.makeText(this, "Paste your Page Access Token", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Toast.makeText(this, "Connecting Facebook Page & syncing inbox...", Toast.LENGTH_SHORT).show()
                uiScope.launch {
                    try {
                        val msg = api.connectFacebookPage(tok)
                        Toast.makeText(this@ChatControlActivity, msg, Toast.LENGTH_LONG).show()
                        loadInbox(syncNow = false)
                    } catch (e: Exception) {
                        Toast.makeText(this@ChatControlActivity, e.message ?: "Facebook connect failed", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

    private fun openConversationActions(conv: ChatConversationItem) {
        val pinLabel = if (conv.isPinned) "📌  Unpin Conversation" else "📌  Pin to Top"
        val opts = arrayOf(
            pinLabel,
            "✉️  Mark as Unread",
            "🧾  Create New Sales Order"
        )
        LiquidGlassDialog.builder(this)
            .setTitle(conv.participantName.ifBlank { "Conversation" })
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> uiScope.launch {
                        try {
                            val pinned = api.toggleChatPin(conv.id)
                            Toast.makeText(this@ChatControlActivity, if (pinned) "Pinned to top" else "Unpinned", Toast.LENGTH_SHORT).show()
                            loadInbox(syncNow = false)
                        } catch (e: Exception) {
                            Toast.makeText(this@ChatControlActivity, e.message ?: "Failed", Toast.LENGTH_SHORT).show()
                        }
                    }
                    1 -> uiScope.launch {
                        try {
                            api.markChatUnread(conv.id)
                            loadInbox(syncNow = false)
                        } catch (_: Exception) {}
                    }
                    2 -> startActivity(
                        Intent(this, SalesOrderDetailActivity::class.java)
                            .putExtra(SalesOrderDetailActivity.EXTRA_ORDER_ID, 0)
                    )
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private class ConversationAdapter(
        private val scope: CoroutineScope,
        private val baseUrl: String,
        private val onClick: (ChatConversationItem) -> Unit,
        private val onLongClick: (ChatConversationItem) -> Unit
    ) : RecyclerView.Adapter<ConversationAdapter.VH>() {

        private val items = mutableListOf<ChatConversationItem>()

        fun submitList(newList: List<ChatConversationItem>) {
            items.clear()
            items.addAll(newList)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemChatConversationBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val c = items[position]
            val b = holder.binding
            val isFb = c.platform.equals("facebook", ignoreCase = true)

            val displayName = c.participantName.ifBlank { "Customer" }
            b.tvChatName.text = if (c.isPinned) "📌 $displayName" else displayName
            b.tvChatTime.text = c.lastMessageTime

            val initials = c.participantName.trim().split(Regex("\\s+"))
                .take(2)
                .mapNotNull { it.firstOrNull()?.uppercaseChar() }
                .joinToString("")
                .ifBlank { "CU" }
            b.tvChatInitials.text = initials

            if (isFb) {
                b.ivChatPlatformBadge.setImageResource(R.drawable.ic_badge_facebook)
                b.cardChatAvatar.setCardBackgroundColor(Color.parseColor("#DBEAFE"))
                b.tvChatInitials.setTextColor(Color.parseColor("#1877F2"))
                b.tvChatSourceSub.setTextColor(Color.parseColor("#1877F2"))
                b.tvChatSourceSub.text = "Facebook • ${c.accountName.ifBlank { "Page Inbox" }}"
            } else {
                b.ivChatPlatformBadge.setImageResource(R.drawable.ic_badge_telegram)
                b.cardChatAvatar.setCardBackgroundColor(Color.parseColor("#E0F2FE"))
                b.tvChatInitials.setTextColor(Color.parseColor("#0284C7"))
                b.tvChatSourceSub.setTextColor(Color.parseColor("#0284C7"))
                val subPart = c.participantHandle.ifBlank { c.accountName.ifBlank { "Direct Chat" } }
                b.tvChatSourceSub.text = "Telegram • $subPart"
            }

            ImageLoader.load(scope, baseUrl, c.participantAvatar, b.ivChatAvatar, b.tvChatInitials)

            val prefix = if (c.lastMessageDir == "out") "You: " else ""
            b.tvChatLastMsg.text = "$prefix${c.lastMessageText.ifBlank { "No messages yet" }}"

            if (c.unreadCount > 0) {
                b.tvChatUnreadBadge.visibility = View.VISIBLE
                b.tvChatUnreadBadge.text = if (c.unreadCount > 99) "99+" else c.unreadCount.toString()
                b.tvChatLastMsg.setTypeface(null, Typeface.BOLD)
            } else {
                b.tvChatUnreadBadge.visibility = View.GONE
                b.tvChatLastMsg.setTypeface(null, Typeface.NORMAL)
            }

            b.root.setOnClickListener { onClick(c) }
            b.root.setOnLongClickListener {
                onLongClick(c)
                true
            }
        }

        override fun getItemCount(): Int = items.size

        class VH(val binding: ItemChatConversationBinding) : RecyclerView.ViewHolder(binding.root)
    }
}

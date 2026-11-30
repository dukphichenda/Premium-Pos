package com.inflow.premium.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.inflow.premium.R
import com.inflow.premium.data.ApiClient
import com.inflow.premium.data.ChatMessageItem
import com.inflow.premium.data.SessionManager
import com.inflow.premium.databinding.ActivityChatThreadBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

class ChatThreadActivity : AppCompatActivity() {

    private lateinit var binding: ActivityChatThreadBinding
    private lateinit var session: SessionManager
    private lateinit var api: ApiClient
    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private var conversationId: Int = 0
    private var platform: String = "telegram"
    private var participantName: String = "Customer"
    private var participantPhone: String = ""
    private var isPinned: Boolean = false
    private var replyToText: String = ""
    private var pollJob: Job? = null
    private var lastMessageCount: Int = -1
    private var lastMessagesSnapshot: List<ChatMessageItem> = emptyList()

    private val galleryPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) sendPickedImage(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = SessionManager(this)
        if (!session.isLoggedIn()) {
            finish()
            return
        }
        binding = ActivityChatThreadBinding.inflate(layoutInflater)
        setContentView(binding.root)
        api = ApiClient(session)

        conversationId = intent.getIntExtra(EXTRA_CONVERSATION_ID, 0)
        platform = intent.getStringExtra(EXTRA_PLATFORM) ?: "telegram"
        participantName = intent.getStringExtra(EXTRA_PARTICIPANT_NAME) ?: "Customer"
        val chSub = intent.getStringExtra(EXTRA_CHANNEL_SUB) ?: ""

        applyThemeSurfaceColors()
        binding.tvThreadName.text = participantName
        binding.tvThreadInitials.text = buildInitials(participantName)
        binding.tvThreadChannelSub.text = if (platform == "facebook") {
            "Facebook Page • ${chSub.ifBlank { "History is on" }}"
        } else {
            "Telegram • ${chSub.ifBlank { "History is on" }}"
        }
        binding.ivThreadPlatformBadge.setImageResource(
            if (platform == "facebook") R.drawable.ic_badge_facebook else R.drawable.ic_badge_telegram
        )

        setupEdgeToEdgeWithComposer()
        setupEmojiStrip()
        setupComposerWatchers()

        binding.btnThreadBack.setOnClickListener { finish() }
        binding.btnThreadCall.setOnClickListener { handleCallAction() }
        binding.btnThreadNewSo.setOnClickListener { openNewSalesOrder() }
        binding.btnThreadMore.setOnClickListener { openMoreMenu() }
        binding.btnGchatPlus.setOnClickListener { openPlusActionSheet() }
        binding.btnGchatEmoji.setOnClickListener {
            binding.svEmojiStrip.visibility =
                if (binding.svEmojiStrip.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        binding.btnGchatGallery.setOnClickListener { galleryPicker.launch("image/*") }
        binding.btnGchatMic.setOnClickListener { openQuickRepliesSheet() }
        binding.btnSendChat.setOnClickListener { sendMessage() }
        binding.btnCancelReply.setOnClickListener { clearReplyBanner() }

        loadMessages(syncNow = true, scrollBottom = true)
    }

    private fun applyThemeSurfaceColors() {
        val isDark = ThemeHelper.isNightMode(this)
        if (isDark) {
            binding.rootChatThread.setBackgroundColor(Color.parseColor("#0B1220"))
            binding.tvThreadName.setTextColor(Color.parseColor("#F1F5F9"))
            binding.tvThreadChannelSub.setTextColor(Color.parseColor("#94A3B8"))
            binding.llInputPill.background = GradientDrawable().apply {
                cornerRadius = 26 * resources.displayMetrics.density
                setColor(Color.parseColor("#1E293B"))
            }
            binding.etChatMessage.setTextColor(Color.parseColor("#F1F5F9"))
            binding.etChatMessage.setHintTextColor(Color.parseColor("#94A3B8"))
        }
    }

    private fun buildInitials(name: String): String {
        val parts = name.trim().split(" ").filter { it.isNotBlank() }
        return when {
            parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
            parts.isNotEmpty() -> parts[0].take(2).uppercase()
            else -> "CU"
        }
    }

    private fun setupEmojiStrip() {
        val emojis = listOf("👍", "❤️", "🙏", "✅", "😂", "😊", "📦", "🧾", "🚚", "💵", "🔥", "👌")
        val dp = resources.displayMetrics.density
        binding.llEmojiStrip.removeAllViews()
        for (em in emojis) {
            val tv = TextView(this).apply {
                text = em
                textSize = 20f
                setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
                setOnClickListener {
                    val cur = binding.etChatMessage.text?.toString().orEmpty()
                    binding.etChatMessage.setText(cur + em)
                    binding.etChatMessage.setSelection(binding.etChatMessage.text.length)
                }
            }
            binding.llEmojiStrip.addView(tv)
        }
    }

    private fun setupComposerWatchers() {
        binding.etChatMessage.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val hasText = !s?.toString()?.trim().isNullOrEmpty()
                binding.llIdleActions.visibility = if (hasText) View.GONE else View.VISIBLE
                binding.btnSendChat.visibility = if (hasText) View.VISIBLE else View.GONE
            }
        })
    }

    private fun setupEdgeToEdgeWithComposer() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        val isDark = ThemeHelper.isNightMode(this)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
        val dp = resources.displayMetrics.density
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottomOffset = max(nav.bottom, ime.bottom)

            binding.topHeader.setPadding(
                binding.topHeader.paddingLeft,
                sys.top + (6 * dp).toInt(),
                binding.topHeader.paddingRight,
                (10 * dp).toInt()
            )
            binding.composerDock.setPadding(
                binding.composerDock.paddingLeft,
                (8 * dp).toInt(),
                binding.composerDock.paddingRight,
                bottomOffset + (10 * dp).toInt()
            )
            if (ime.bottom > 0) {
                binding.scrollChatMessages.post {
                    binding.scrollChatMessages.fullScroll(View.FOCUS_DOWN)
                }
            }
            insets
        }
    }

    override fun onResume() {
        super.onResume()
        pollJob?.cancel()
        pollJob = uiScope.launch {
            while (isActive) {
                delay(6_000)
                loadMessages(syncNow = true, scrollBottom = false)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        pollJob?.cancel()
    }

    private fun loadMessages(syncNow: Boolean, scrollBottom: Boolean) {
        if (conversationId <= 0) return
        uiScope.launch {
            try {
                val res = api.getChatMessages(conversationId, syncNow = syncNow)
                platform = res.platform
                participantName = res.participantName
                participantPhone = res.participantPhone
                isPinned = res.isPinned
                binding.tvThreadName.text = res.participantName
                binding.tvThreadInitials.text = buildInitials(res.participantName)
                if (res.participantAvatar.isNotBlank()) {
                    binding.ivThreadAvatar.visibility = View.VISIBLE
                    binding.tvThreadInitials.visibility = View.GONE
                    ImageLoader.load(uiScope, session.baseUrl, res.participantAvatar, binding.ivThreadAvatar, binding.tvThreadInitials)
                }
                binding.ivThreadPlatformBadge.setImageResource(
                    if (platform == "facebook") R.drawable.ic_badge_facebook else R.drawable.ic_badge_telegram
                )
                val shouldScroll = scrollBottom || res.messages.size != lastMessageCount
                lastMessageCount = res.messages.size
                lastMessagesSnapshot = res.messages
                renderMessages(res.messages)
                if (shouldScroll) {
                    binding.scrollChatMessages.post {
                        binding.scrollChatMessages.fullScroll(View.FOCUS_DOWN)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun renderMessages(msgs: List<ChatMessageItem>) {
        binding.llChatMessages.removeAllViews()
        val dp = resources.displayMetrics.density
        val isDark = ThemeHelper.isNightMode(this)
        val inBg = if (isDark) Color.parseColor("#1E293B") else Color.parseColor("#F0F4F9")
        val inText = if (isDark) Color.parseColor("#F1F5F9") else Color.parseColor("#1F2937")
        val outBg = if (isDark) Color.parseColor("#0F4C5C") else Color.parseColor("#D3E3FD")
        val outText = if (isDark) Color.parseColor("#F1F5F9") else Color.parseColor("#041E49")
        val mutedColor = if (isDark) Color.parseColor("#94A3B8") else Color.parseColor("#5F6368")
        val maxBubbleW = (resources.displayMetrics.widthPixels * 0.76f).toInt()

        // Google Chat "History is on" top notice
        val historyBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (18 * dp).toInt())
        }
        historyBox.addView(TextView(this).apply {
            text = "🕒  History is on"
            setTextColor(inText)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        historyBox.addView(TextView(this).apply {
            text = if (platform == "facebook") {
                "Messages sent with Facebook Page Inbox are saved in inFlow"
            } else {
                "Messages sent with Telegram are saved in inFlow"
            }
            setTextColor(mutedColor)
            textSize = 11.5f
            gravity = Gravity.CENTER
            setPadding(0, (3 * dp).toInt(), 0, 0)
        })
        binding.llChatMessages.addView(historyBox)

        for (m in msgs) {
            val isOut = m.direction == "out"
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = if (isOut) Gravity.END else Gravity.START
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * dp).toInt() }
            }

            if (!isOut) {
                val badge = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams((18 * dp).toInt(), (18 * dp).toInt()).apply {
                        gravity = Gravity.BOTTOM
                        marginEnd = (6 * dp).toInt()
                        bottomMargin = (4 * dp).toInt()
                    }
                    setImageResource(if (platform == "facebook") R.drawable.ic_badge_facebook else R.drawable.ic_badge_telegram)
                }
                row.addView(badge)
            }

            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = if (isOut) Gravity.END else Gravity.START
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            val bubble = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * dp).toInt(), (9 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
                background = GradientDrawable().apply {
                    val r = 20 * dp
                    val sm = 6 * dp
                    cornerRadii = if (isOut) {
                        floatArrayOf(r, r, r, r, sm, sm, r, r)
                    } else {
                        floatArrayOf(r, r, r, r, r, r, sm, sm)
                    }
                    setColor(if (isOut) outBg else inBg)
                }
                isClickable = true
                setOnClickListener { openMessageActionsSheet(m) }
                setOnLongClickListener {
                    openMessageActionsSheet(m)
                    true
                }
            }

            // Quoted reply preview inside bubble
            if (m.replyToText.isNotBlank()) {
                val quote = TextView(this).apply {
                    text = "↩ ${m.replyToText}"
                    maxWidth = maxBubbleW
                    maxLines = 2
                    setTextColor(if (isOut) Color.parseColor("#0B57D0") else mutedColor)
                    textSize = 11.5f
                    setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 10 * dp
                        setColor(if (isOut) Color.parseColor("#220B57D0") else Color.parseColor("#18000000"))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (5 * dp).toInt() }
                }
                bubble.addView(quote)
            }

            if (m.mediaUrl.isNotBlank()) {
                val ivMedia = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams((210 * dp).toInt(), (165 * dp).toInt()).apply {
                        bottomMargin = (6 * dp).toInt()
                    }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                ImageLoader.load(uiScope, session.baseUrl, m.mediaUrl, ivMedia, null)
                bubble.addView(ivMedia)
            }

            val bodyTxt = m.text.ifBlank { if (m.mediaType.isNotBlank()) "[${m.mediaType}]" else "" }
            if (bodyTxt.isNotBlank()) {
                bubble.addView(TextView(this).apply {
                    text = bodyTxt
                    maxWidth = maxBubbleW
                    setTextColor(if (isOut) outText else inText)
                    textSize = 14.5f
                })
            }

            bubble.addView(TextView(this).apply {
                text = if (isOut) "${m.time} ✓✓" else m.time
                setTextColor(mutedColor)
                textSize = 10f
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.END
                    topMargin = (3 * dp).toInt()
                }
            })

            col.addView(bubble)

            // Google Chat inline Emoji Reactions bar under bubble
            if (m.reactions.isNotEmpty()) {
                val rxRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (3 * dp).toInt() }
                }
                for ((em, cnt) in m.reactions) {
                    rxRow.addView(TextView(this).apply {
                        text = if (cnt > 1) "$em $cnt" else em
                        textSize = 11.5f
                        setTextColor(inText)
                        setPadding((8 * dp).toInt(), (2 * dp).toInt(), (8 * dp).toInt(), (2 * dp).toInt())
                        background = GradientDrawable().apply {
                            cornerRadius = 12 * dp
                            setColor(if (isDark) Color.parseColor("#1E293B") else Color.parseColor("#EEF3FA"))
                            setStroke((1 * dp).toInt(), if (isDark) Color.parseColor("#334155") else Color.parseColor("#D8E2F0"))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = (4 * dp).toInt() }
                        setOnClickListener { toggleReaction(m.id, em) }
                    })
                }
                col.addView(rxRow)
            }

            row.addView(col)
            binding.llChatMessages.addView(row)
        }
    }

    private fun openMessageActionsSheet(m: ChatMessageItem) {
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), 0)
        }
        val reactRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (4 * dp).toInt(), 0, (10 * dp).toInt())
        }
        val quickEmojis = listOf("👍", "❤️", "😂", "😮", "🙏", "✅")
        var dialogRef: androidx.appcompat.app.AlertDialog? = null
        for (em in quickEmojis) {
            reactRow.addView(TextView(this).apply {
                text = em
                textSize = 24f
                setPadding((9 * dp).toInt(), (5 * dp).toInt(), (9 * dp).toInt(), (5 * dp).toInt())
                setOnClickListener {
                    dialogRef?.dismiss()
                    toggleReaction(m.id, em)
                }
            })
        }
        box.addView(reactRow)

        val actions = listOf(
            "↩  Reply (Quote message)" to {
                replyToText = m.text.ifBlank { "[Media]" }
                binding.tvReplyHeader.text = "Replying to ${if (m.direction == "out") "You" else participantName}"
                binding.tvReplySnippet.text = replyToText
                binding.llReplyPreview.visibility = View.VISIBLE
                binding.etChatMessage.requestFocus()
            },
            "📋  Copy message" to {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("chat_msg", m.text))
                Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            },
            "🧾  Create New Sales Order" to { openNewSalesOrder() }
        )
        for ((label, handler) in actions) {
            box.addView(TextView(this).apply {
                text = label
                textSize = 14.5f
                setTextColor(ContextCompat.getColor(this@ChatThreadActivity, R.color.text_primary))
                setPadding((10 * dp).toInt(), (11 * dp).toInt(), (10 * dp).toInt(), (11 * dp).toInt())
                setOnClickListener {
                    dialogRef?.dismiss()
                    handler()
                }
            })
        }

        dialogRef = LiquidGlassDialog.builder(this)
            .setTitle("React or Reply")
            .setView(box)
            .setNegativeButton("Close", null)
            .show()
    }

    private fun toggleReaction(msgId: Int, emoji: String) {
        if (msgId <= 0) return
        uiScope.launch {
            try {
                api.reactChatMessage(msgId, emoji)
                loadMessages(syncNow = false, scrollBottom = false)
            } catch (e: Exception) {
                Toast.makeText(this@ChatThreadActivity, e.message ?: "Reaction failed", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openPlusActionSheet() {
        val opts = arrayOf(
            "📷  Send Photo from Gallery",
            "📦  Send Product Price & Stock",
            "🧾  Create New Sales Order",
            "⚡  Quick Business Replies"
        )
        LiquidGlassDialog.builder(this)
            .setTitle("Add to Chat")
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> galleryPicker.launch("image/*")
                    1 -> openSendProductPicker()
                    2 -> openNewSalesOrder()
                    3 -> openQuickRepliesSheet()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun openQuickRepliesSheet() {
        val templates = arrayOf(
            "សួស្តីបង! តើបងត្រូវការកម្ម៉ង់ទំនិញអ្វីដែរ?",
            "មានស្តុកបង! តើបងយកប៉ុន្មានកេសដែរ?",
            "វិក្កយបត្ររៀបចំរួចរាល់ហើយបង 🙏",
            "អ្នកដឹកកំពុងចេញទៅជូនបងហើយ 🚚",
            "Thank you! Your order is confirmed ✅"
        )
        LiquidGlassDialog.builder(this)
            .setTitle("Quick Replies")
            .setItems(templates) { _, which ->
                binding.etChatMessage.setText(templates[which])
                binding.etChatMessage.setSelection(binding.etChatMessage.text.length)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openSendProductPicker() {
        uiScope.launch {
            try {
                val items = api.searchProducts(query = "", schemeId = 0, locationId = 0).take(25)
                if (items.isEmpty()) {
                    Toast.makeText(this@ChatThreadActivity, "No products found", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val labels = items.map { p ->
                    val priceStr = String.format("$%.2f/%s", p.defaultPrice, p.uom.ifBlank { "pcs" })
                    "${p.name}\n${p.sku} • $priceStr • Avail: ${p.stockAvailable.toInt()}"
                }.toTypedArray()

                LiquidGlassDialog.builder(this@ChatThreadActivity)
                    .setTitle("Share Product Info")
                    .setItems(labels) { _, which ->
                        val p = items[which]
                        val msg = buildString {
                            append("📦 ${p.name}\n")
                            append("SKU: ${p.sku}\n")
                            append(String.format("Price: $%.2f / %s", p.defaultPrice, p.uom.ifBlank { "pcs" }))
                            if (p.salesUom.isNotBlank() && p.salesUomRatioStd > 1.0) {
                                append(String.format(" ($%.2f / %s)", p.defaultPrice * p.salesUomRatioStd, p.salesUom))
                            }
                        }
                        binding.etChatMessage.setText(msg)
                        binding.etChatMessage.setSelection(binding.etChatMessage.text.length)
                    }
                    .setNegativeButton("Close", null)
                    .show()
            } catch (e: Exception) {
                Toast.makeText(this@ChatThreadActivity, e.message ?: "Failed to load products", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openMoreMenu() {
        val pinLabel = if (isPinned) "📌  Unpin Conversation" else "📌  Pin Conversation to Top"
        val opts = arrayOf(
            pinLabel,
            "✉️  Mark as Unread",
            "🧾  Create New Sales Order",
            "🔄  Sync Latest Messages"
        )
        LiquidGlassDialog.builder(this)
            .setTitle(participantName)
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> uiScope.launch {
                        try {
                            isPinned = api.toggleChatPin(conversationId)
                            Toast.makeText(this@ChatThreadActivity, if (isPinned) "Pinned to top" else "Unpinned", Toast.LENGTH_SHORT).show()
                        } catch (e: Exception) {
                            Toast.makeText(this@ChatThreadActivity, e.message ?: "Failed", Toast.LENGTH_SHORT).show()
                        }
                    }
                    1 -> uiScope.launch {
                        try {
                            api.markChatUnread(conversationId)
                            Toast.makeText(this@ChatThreadActivity, "Marked as unread", Toast.LENGTH_SHORT).show()
                            finish()
                        } catch (_: Exception) {}
                    }
                    2 -> openNewSalesOrder()
                    3 -> {
                        Toast.makeText(this, "Syncing...", Toast.LENGTH_SHORT).show()
                        loadMessages(syncNow = true, scrollBottom = true)
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun handleCallAction() {
        if (participantPhone.isNotBlank()) {
            startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$participantPhone")))
        } else {
            Toast.makeText(this, "No phone number on this ${platform.uppercase()} profile", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openNewSalesOrder() {
        startActivity(
            Intent(this, SalesOrderDetailActivity::class.java)
                .putExtra(SalesOrderDetailActivity.EXTRA_ORDER_ID, 0)
        )
    }

    private fun clearReplyBanner() {
        replyToText = ""
        binding.llReplyPreview.visibility = View.GONE
    }

    private fun sendPickedImage(uri: Uri) {
        if (conversationId <= 0) return
        Toast.makeText(this, "Sending photo...", Toast.LENGTH_SHORT).show()
        uiScope.launch {
            try {
                val b64 = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: ""
                }
                if (b64.isBlank()) {
                    Toast.makeText(this@ChatThreadActivity, "Could not read image", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val caption = binding.etChatMessage.text?.toString()?.trim().orEmpty()
                binding.etChatMessage.setText("")
                val quote = replyToText
                clearReplyBanner()
                api.sendChatMessage(conversationId, caption, replyToText = quote, mediaBase64 = b64, mediaExt = "jpg")
                loadMessages(syncNow = false, scrollBottom = true)
            } catch (e: Exception) {
                Toast.makeText(this@ChatThreadActivity, e.message ?: "Photo send failed", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun sendMessage() {
        val txt = binding.etChatMessage.text?.toString()?.trim().orEmpty()
        if (txt.isBlank() || conversationId <= 0) return
        val quote = replyToText
        binding.etChatMessage.setText("")
        clearReplyBanner()
        binding.svEmojiStrip.visibility = View.GONE
        binding.btnSendChat.isEnabled = false

        uiScope.launch {
            try {
                api.sendChatMessage(conversationId, txt, replyToText = quote)
                loadMessages(syncNow = false, scrollBottom = true)
            } catch (e: Exception) {
                binding.etChatMessage.setText(txt)
                Toast.makeText(this@ChatThreadActivity, e.message ?: "Send failed", Toast.LENGTH_LONG).show()
            } finally {
                binding.btnSendChat.isEnabled = true
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

    companion object {
        const val EXTRA_CONVERSATION_ID = "extra_conversation_id"
        const val EXTRA_PARTICIPANT_NAME = "extra_participant_name"
        const val EXTRA_PLATFORM = "extra_platform"
        const val EXTRA_CHANNEL_SUB = "extra_channel_sub"
    }
}

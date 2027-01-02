package com.inflow.premium.ui

import android.app.Activity
import android.app.DatePickerDialog
import android.app.Dialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.inflow.premium.R
import com.inflow.premium.data.ApiClient
import com.inflow.premium.data.ApiException
import com.inflow.premium.data.CustomerItem
import com.inflow.premium.data.OrderLineItem
import com.inflow.premium.data.ProductItem
import com.inflow.premium.data.SalesOrderDetail
import com.inflow.premium.data.SessionManager
import com.inflow.premium.databinding.ActivitySalesOrderDetailBinding
import com.inflow.premium.databinding.DialogPickerBinding
import com.inflow.premium.databinding.DialogQuickCustomerBinding
import com.inflow.premium.databinding.ItemOrderLineBinding
import com.inflow.premium.databinding.ItemPickerRowBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class SalesOrderDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySalesOrderDetailBinding
    private lateinit var session: SessionManager
    private lateinit var api: ApiClient
    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private var orderId: Int = 0
    private var orderNumber: String = "New Order"
    private var orderDate: String = ""
    private var status: String = "OPEN"
    private var paymentStatus: String = "UNPAID"
    private var isPaid: Boolean = false

    private var customerId: Int? = null
    private var customerName: String = ""
    private var branchId: Int? = null
    private var locationId: Int = 100
    private var pricingSchemeId: Int = 100
    private var deliveryMan: String = ""
    private var paymentMethod: String = "ABA Bank"
    private var khrRate: Double = 4100.0
    private var printUrl: String = ""
    private var labelPrintUrl: String = ""
    private var telegramUrl: String = ""
    private var shareCaption: String = ""
    private var showInvoiceSignature: Boolean = true
    private var sigFetchedForBranch: Int? = -999
    private val lines = mutableListOf<OrderLineItem>()
    private var isSaving = false
    // Export JPG is handled by launching InvoicePrintActivity with auto-export flag

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = SessionManager(this)
        if (!session.isLoggedIn()) {
            finish()
            return
        }

        binding = ActivitySalesOrderDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        api = ApiClient(session)

        orderId = intent.getIntExtra(EXTRA_ORDER_ID, 0)
        khrRate = session.defaultKhrRate

        setupToolbar()
        setupListeners()
        EdgeToEdgeHelper.apply(
            activity = this,
            rootView = binding.root,
            topContentView = binding.topHeader,
            topScrimView = binding.topScrim,
            bottomNavContainer = binding.bottomDockGroup,
            bottomScrimView = binding.bottomScrim,
            scrollableView = binding.scrollDetail,
            extraTopDp = 2,
            extraBottomScrollDp = 140,
            keepBottomDockAboveIme = true
        )
        binding.topHeader.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val topH = v.height
            if (topH > 0 && binding.scrollDetail.paddingTop != topH) {
                binding.scrollDetail.setPadding(
                    binding.scrollDetail.paddingLeft,
                    topH,
                    binding.scrollDetail.paddingRight,
                    binding.scrollDetail.paddingBottom
                )
            }
        }

        if (orderId > 0) {
            loadOrderDetail()
        } else {
            initNewOrderDefaults()
        }
    }

    private fun setupToolbar() {
        binding.btnDetailBack.setOnClickListener { finish() }
        binding.btnDetailRefresh.setOnClickListener {
            if (orderId > 0) {
                loadOrderDetail()
            } else {
                Toast.makeText(this, "New draft order", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnDetailMore.setOnClickListener { anchor ->
            val popup = PopupMenu(this, anchor)
            val editable = isEditable()
            val canPrintLabel = orderId > 0 && (labelPrintUrl.isNotBlank() || printUrl.isNotBlank())
            popup.menu.add(0, 5, 1, "+ New Order")
            popup.menu.add(0, 6, 2, "Copy Order")
            if (orderId > 0 && printUrl.isNotBlank()) {
                popup.menu.add(0, 1, 3, "Preview / Print Invoice")
                popup.menu.add(0, 7, 4, "Export JPG to Gallery")
            }
            if (canPrintLabel) {
                popup.menu.add(0, 2, 5, "Print Delivery Label")
            }
            if (orderId > 0) {
                popup.menu.add(0, 3, 6, "Share / Telegram")
            }
            if (orderId > 0 && editable) {
                popup.menu.add(0, 4, 7, "Delete Order")
            }
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> openPrintPreview()
                    2 -> openLabelPrintPreview()
                    3 -> shareOrder()
                    4 -> confirmCancelOrder()
                    5 -> resetToNewOrder()
                    6 -> copyCurrentOrder()
                    7 -> openExportJpg()
                }
                true
            }
            popup.show()
        }
    }

    private fun setupListeners() {
        binding.btnOrderDate.setOnClickListener { if (isEditable()) showDatePicker() }
        binding.btnBranchSelect.setOnClickListener {
            if (isEditable() && session.isMainAdmin()) showBranchPicker()
        }
        binding.btnSchemeSelect.setOnClickListener { if (isEditable()) showSchemePicker() }
        binding.btnSelectCustomer.setOnClickListener { if (isEditable()) openCustomerPicker() }
        binding.btnAddCustomer.setOnClickListener {
            if (isEditable()) {
                openQuickAddCustomerDialog { created ->
                    applySelectedCustomer(created)
                    Toast.makeText(this, "Added ${created.name}", Toast.LENGTH_SHORT).show()
                }
            }
        }
        binding.llCustomerSummaryRow.setOnClickListener { if (isEditable()) openCustomerPicker() }
        binding.btnToggleCustEdit.setOnClickListener {
            val isShown = binding.llCustomerEditFields.visibility == View.VISIBLE
            binding.llCustomerEditFields.visibility = if (isShown) View.GONE else View.VISIBLE
            binding.btnToggleCustEdit.text = if (isShown) "Edit" else "Done"
        }
        binding.btnCallCustomer.setOnClickListener {
            val phone = binding.etPhone.text?.toString()?.trim().orEmpty()
            if (phone.isNotBlank()) {
                startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
            }
        }
        binding.btnAddProduct.setOnClickListener { if (isEditable()) openProductPicker() }
        binding.btnDeliveryMan.setOnClickListener { if (isEditable()) showDeliveryManPicker() }
        binding.btnPrintDeliveryLabel.setOnClickListener { openLabelPrintPreview() }

        binding.btnDockNew.setOnClickListener { resetToNewOrder() }
        binding.btnDockCopy.setOnClickListener { copyCurrentOrder() }
        binding.btnDockPreview.setOnClickListener { openPrintPreview() }
        binding.btnDockExportJpg.setOnClickListener { openExportJpg() }
        binding.btnActionSignature.setOnClickListener { toggleInvoiceSignature() }
        binding.btnActionShare.setOnClickListener { shareOrder() }

        binding.etDeliveryFee.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { recalculateTotals() }
        })
    }

    private fun resetToNewOrder() {
        orderId = 0
        orderNumber = "New Sales Order"
        customerId = null
        customerName = ""
        deliveryMan = ""
        printUrl = ""
        labelPrintUrl = ""
        telegramUrl = ""
        shareCaption = ""
        lines.clear()
        binding.tvSelectedCustomer.text = "No customer selected"
        binding.tvCustomerAddressSummary.text = "Tap Select Customer or Add New below"
        binding.tvCustomerAddressSummary.visibility = View.VISIBLE
        binding.etContact.setText("")
        binding.etPhone.setText("")
        binding.etAddress.setText("")
        binding.etDeliveryFee.setText("0")
        binding.etNotes.setText("")
        initNewOrderDefaults()
        Toast.makeText(this, "Started new draft Sales Order", Toast.LENGTH_SHORT).show()
    }

    private fun copyCurrentOrder() {
        orderId = 0
        orderNumber = "Copy • Draft"
        status = "OPEN"
        paymentStatus = "UNPAID"
        isPaid = false
        orderDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        deliveryMan = ""
        binding.etDeliveryFee.setText("0")
        printUrl = ""
        labelPrintUrl = ""
        telegramUrl = ""
        shareCaption = ""
        val copied = lines.map { it.copy(id = 0) }
        lines.clear()
        lines.addAll(copied)
        renderHeaderAndActions()
        renderLines()
        recalculateTotals()
        Toast.makeText(this, "Copied to new draft — tap Save to create", Toast.LENGTH_SHORT).show()
    }

    private fun initNewOrderDefaults() {
        orderDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        status = "OPEN"
        paymentStatus = "UNPAID"
        isPaid = false
        branchId = if (!session.isMainAdmin()) {
            session.getUserBranchId()
        } else {
            session.selectedBranch.toIntOrNull()?.takeIf { it > 0 }
        }
        locationId = session.getLocations().firstOrNull()?.id ?: 100
        pricingSchemeId = session.getPricingSchemes().firstOrNull()?.id ?: 100
        khrRate = session.defaultKhrRate

        renderHeaderAndActions()
        renderLines()
        recalculateTotals()
    }

    private fun loadOrderDetail() {
        setBusy(true)
        uiScope.launch {
            try {
                val d = api.getSalesOrderDetail(orderId)
                applyDetail(d)
            } catch (e: ApiException) {
                if (e.statusCode == 401) {
                    session.logout()
                    finish()
                    return@launch
                }
                Toast.makeText(this@SalesOrderDetailActivity, e.message ?: "Failed to load order", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Toast.makeText(this@SalesOrderDetailActivity, e.message ?: "Network error", Toast.LENGTH_SHORT).show()
            } finally {
                setBusy(false)
            }
        }
    }

    private fun applyDetail(d: SalesOrderDetail) {
        orderId = d.id
        orderNumber = d.orderNumber
        orderDate = d.orderDate
        status = d.status
        paymentStatus = d.paymentStatus
        isPaid = d.isPaid
        customerId = d.customerId
        customerName = d.customerName
        branchId = d.branchId
        locationId = d.locationId
        pricingSchemeId = d.pricingSchemeId
        deliveryMan = d.deliveryMan
        paymentMethod = d.paymentMethod
        khrRate = if (d.khrRate > 0) d.khrRate else session.defaultKhrRate
        printUrl = d.printUrl
        labelPrintUrl = d.labelPrintUrl
        telegramUrl = d.telegramUrl
        shareCaption = d.shareCaption

        lines.clear()
        lines.addAll(d.lines)

        binding.tvSelectedCustomer.text = customerName.ifBlank { "Tap 'Select Customer' to choose" }
        binding.etContact.setText(d.customerContact)
        binding.etPhone.setText(d.customerPhone)
        binding.etAddress.setText(d.customerAddress)
        binding.etDeliveryFee.setText(formatNumber(d.deliveryFeeKhr, 0))
        binding.etNotes.setText(d.notes)

        renderHeaderAndActions()
        renderLines()
        recalculateTotals()
    }

    private fun isEditable(): Boolean {
        val up = status.uppercase(Locale.US)
        return !isPaid && up != "CANCELLED" && up != "CANCELED"
    }

    private fun renderHeaderAndActions() {
        binding.tvDetailTitle.text = if (orderId > 0) orderNumber else "New Sales Order"
        binding.btnOrderDate.text = orderDate

        val branchLabel = if (branchId == null || branchId == 0) {
            "Main Store (HQ)"
        } else {
            session.getBranches().firstOrNull { it.id == branchId.toString() }?.name ?: "Branch #$branchId"
        }
        binding.btnBranchSelect.text = branchLabel

        val schemeLabel = session.getPricingSchemes().firstOrNull { it.id == pricingSchemeId }?.name ?: "Retail"
        binding.btnSchemeSelect.text = schemeLabel

        if (deliveryMan.equals("null", ignoreCase = true)) deliveryMan = ""
        binding.btnDeliveryMan.text = if (deliveryMan.isBlank()) "Delivery: Unassigned" else "Delivery: $deliveryMan"

        val phone = binding.etPhone.text?.toString()?.trim().orEmpty()
        binding.btnCallCustomer.text = phone
        binding.btnCallCustomer.visibility = if (phone.isNotBlank()) View.VISIBLE else View.GONE

        val addr = binding.etAddress.text?.toString()?.trim().orEmpty()
        val hasCust = (customerId != null && customerId != 0) || customerName.isNotBlank()
        val editable = isEditable()

        if (hasCust) {
            val parts = customerName.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
            val initials = when {
                parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase(Locale.US)
                parts.isNotEmpty() -> parts[0].take(2).uppercase(Locale.US)
                else -> "C"
            }
            binding.tvCustomerAvatar.text = initials
            binding.tvCustomerAvatar.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.pill_teal_soft_bg))
            binding.tvCustomerAvatar.setTextColor(ContextCompat.getColor(this, R.color.primary))
            binding.tvSelectedCustomer.text = customerName.ifBlank { "Customer #$customerId" }
            binding.tvSelectedCustomer.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            val subText = listOf(binding.etContact.text?.toString()?.trim().orEmpty(), addr).filter { it.isNotBlank() }.joinToString(" • ")
            binding.tvCustomerAddressSummary.text = subText.ifBlank { "No address saved" }
            binding.tvCustomerAddressSummary.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            binding.tvCustomerAddressSummary.visibility = View.VISIBLE

            binding.btnSelectCustomer.text = "Change Customer"
            binding.btnSelectCustomer.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.surface_subtle))
            binding.btnSelectCustomer.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            binding.btnSelectCustomer.iconTint = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.primary))
            binding.btnSelectCustomer.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.surface_stroke))
            binding.btnSelectCustomer.strokeWidth = (1f * resources.displayMetrics.density).toInt().coerceAtLeast(1)
        } else {
            binding.tvCustomerAvatar.text = "👤"
            binding.tvCustomerAvatar.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.surface_subtle))
            binding.tvCustomerAvatar.setTextColor(ContextCompat.getColor(this, R.color.text_muted))
            binding.tvSelectedCustomer.text = "No customer selected"
            binding.tvSelectedCustomer.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            binding.tvCustomerAddressSummary.text = "Tap Select Customer or Add New below"
            binding.tvCustomerAddressSummary.setTextColor(ContextCompat.getColor(this, R.color.text_muted))
            binding.tvCustomerAddressSummary.visibility = View.VISIBLE

            binding.btnSelectCustomer.text = "Select Customer"
            binding.btnSelectCustomer.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0A6C62"))
            binding.btnSelectCustomer.setTextColor(Color.WHITE)
            binding.btnSelectCustomer.iconTint = ColorStateList.valueOf(Color.WHITE)
            binding.btnSelectCustomer.strokeWidth = 0
        }

        val isCancelled = status.equals("CANCELLED", ignoreCase = true) || status.equals("CANCELED", ignoreCase = true)
        val (badgeLabel, fgRes, bgRes) = when {
            isCancelled -> Triple("CANCELLED", R.color.cancel_red, R.color.cancel_red_bg)
            isPaid -> Triple("PAID • $paymentMethod", R.color.paid_green, R.color.paid_green_bg)
            else -> Triple("OPEN", R.color.open_orange, R.color.open_orange_bg)
        }
        binding.tvDetailStatusBadge.text = badgeLabel
        binding.tvDetailStatusBadge.setTextColor(ContextCompat.getColor(this, fgRes))
        binding.tvDetailStatusBadge.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(this, bgRes))

        binding.btnOrderDate.isEnabled = editable
        binding.btnBranchSelect.isEnabled = editable && session.isMainAdmin()
        binding.btnSchemeSelect.isEnabled = editable
        binding.llCustomerActionRow.visibility = if (editable) View.VISIBLE else View.GONE
        binding.btnToggleCustEdit.visibility = if (editable && hasCust) View.VISIBLE else View.GONE
        binding.etContact.isEnabled = editable
        binding.etPhone.isEnabled = editable
        binding.etAddress.isEnabled = editable
        binding.btnAddProduct.visibility = if (editable) View.VISIBLE else View.GONE
        binding.btnDeliveryMan.isEnabled = editable
        binding.etDeliveryFee.isEnabled = editable
        binding.etNotes.isEnabled = editable

        val canPrintLabel = orderId > 0 && (labelPrintUrl.isNotBlank() || printUrl.isNotBlank())
        binding.btnPrintDeliveryLabel.visibility = if (canPrintLabel) View.VISIBLE else View.GONE

        renderSignatureButton()
        if (sigFetchedForBranch != (branchId ?: 0)) {
            syncInvoiceSignatureState()
        }

        when {
            isPaid -> {
                binding.btnActionShare.visibility = View.VISIBLE
                binding.btnActionLeft.text = "Print"
                binding.btnActionLeft.setOnClickListener { openPrintPreview() }

                binding.btnActionRight.text = "Reopen"
                binding.btnActionRight.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.open_orange))
                binding.btnActionRight.setOnClickListener { confirmReopenOrder() }
            }
            isCancelled -> {
                binding.btnActionShare.visibility = View.GONE
                binding.btnActionLeft.text = "Share"
                binding.btnActionLeft.setOnClickListener { shareOrder() }

                binding.btnActionRight.text = "Reopen"
                binding.btnActionRight.backgroundTintList =
                    ColorStateList.valueOf(ContextCompat.getColor(this, R.color.primary))
                binding.btnActionRight.setOnClickListener { confirmReopenOrder() }
            }
            else -> {
                binding.btnActionShare.visibility = View.VISIBLE
                binding.btnActionLeft.text = "Save"
                binding.btnActionLeft.setOnClickListener { saveOrder(markCompletePay = false) }

                binding.btnActionRight.text = "Complete"
                binding.btnActionRight.backgroundTintList =
                    ColorStateList.valueOf(android.graphics.Color.parseColor("#0A6C62"))
                binding.btnActionRight.setOnClickListener { showPaymentMethodDialog() }
            }
        }
    }

    private fun renderLines() {
        binding.llLinesContainer.removeAllViews()
        binding.tvItemsTitle.text = "ORDER ITEMS (${lines.size})"
        binding.tvNoItems.visibility = if (lines.isEmpty()) View.VISIBLE else View.GONE

        val editable = isEditable()
        val inflater = LayoutInflater.from(this)

        for (idx in lines.indices) {
            val line = lines[idx]
            val lb = ItemOrderLineBinding.inflate(inflater, binding.llLinesContainer, false)

            lb.tvLineSku.text = line.sku.ifBlank { "#${line.productId}" }
            lb.tvLineName.text = line.productName
            lb.tvLineSubtotal.text = String.format(Locale.US, "$%.2f", line.subtotal)
            ImageLoader.load(uiScope, session.baseUrl, line.imageUrl, lb.ivLineThumb, lb.ivLineThumbFallback)
            lb.flLineThumb.setOnClickListener {
                if (line.imageUrl.isNotBlank()) {
                    val dp = resources.displayMetrics.density
                    val frame = android.widget.FrameLayout(this).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            (260 * dp).toInt()
                        )
                        setBackgroundResource(R.drawable.bg_product_thumb)
                    }
                    val tvEmpty = TextView(this).apply {
                        layoutParams = android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            android.view.Gravity.CENTER
                        )
                        text = "No image"
                        setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_muted))
                    }
                    val ivFull = android.widget.ImageView(this).apply {
                        layoutParams = android.widget.FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        setPadding((8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
                        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                        visibility = View.GONE
                    }
                    frame.addView(tvEmpty)
                    frame.addView(ivFull)
                    ImageLoader.load(uiScope, session.baseUrl, line.imageUrl, ivFull, tvEmpty)
                    LiquidGlassDialog.builder(this)
                        .setTitle(line.productName.ifBlank { line.sku })
                        .setView(frame)
                        .setNegativeButton("Close", null)
                        .show()
                }
            }
            lb.etLineQty.setText(formatNumber(line.quantity, 2))
            lb.etLinePrice.setText(formatNumber(line.unitPrice, 4))
            lb.btnLineUom.text = line.uom.ifBlank { line.baseUom }

            val schemes = session.getPricingSchemes()
            val tierLabel = schemes.firstOrNull { it.id == line.pricingSchemeId }?.name ?: "Retail 1"
            lb.btnLineTier.text = "$tierLabel ▾"
            lb.btnLineTier.isEnabled = editable
            if (line.salesUom.isNotBlank() && !line.salesUom.equals(line.baseUom, ignoreCase = true) && line.salesUomRatioStd > 1.0) {
                lb.tvLinePackHint.visibility = View.VISIBLE
                lb.tvLinePackHint.text = "1 ${line.salesUom} = ${formatNumber(line.salesUomRatioStd, 0)} ${line.baseUom}"
            } else {
                lb.tvLinePackHint.visibility = View.GONE
            }

            lb.ivDragHandle.visibility = if (editable) View.VISIBLE else View.GONE
            lb.btnDeleteLine.visibility = if (editable) View.VISIBLE else View.GONE
            if (editable) {
                attachLineDragHandle(lb.ivDragHandle, lb.root, line)
            }
            lb.btnQtyMinus.isEnabled = editable
            lb.btnQtyPlus.isEnabled = editable
            lb.etLineQty.isEnabled = editable
            lb.etLinePrice.isEnabled = editable
            lb.btnLineUom.isEnabled = editable && line.salesUom.isNotBlank() &&
                !line.salesUom.equals(line.baseUom, ignoreCase = true)

            lb.btnLineTier.setOnClickListener {
                showLineTierPicker(line, lb)
            }

            lb.btnDeleteLine.setOnClickListener {
                val curIdx = lines.indexOf(line)
                if (curIdx >= 0) {
                    lines.removeAt(curIdx)
                    renderLines()
                    recalculateTotals()
                }
            }

            lb.btnQtyMinus.setOnClickListener {
                val next = (line.quantity - 1.0).coerceAtLeast(1.0)
                line.quantity = next
                lb.etLineQty.setText(formatNumber(next, 2))
                lb.tvLineSubtotal.text = String.format(Locale.US, "$%.2f", line.subtotal)
                recalculateTotals()
            }

            lb.btnQtyPlus.setOnClickListener {
                val next = line.quantity + 1.0
                line.quantity = next
                lb.etLineQty.setText(formatNumber(next, 2))
                lb.tvLineSubtotal.text = String.format(Locale.US, "$%.2f", line.subtotal)
                recalculateTotals()
            }

            lb.btnLineUom.setOnClickListener {
                if (line.salesUom.isBlank() || line.salesUom.equals(line.baseUom, ignoreCase = true)) {
                    return@setOnClickListener
                }
                val ratio = if (line.salesUomRatioStd > 0) line.salesUomRatioStd else 1.0
                if (line.uom.equals(line.baseUom, ignoreCase = true)) {
                    line.uom = line.salesUom
                    line.unitPrice = line.unitPrice * ratio
                } else {
                    line.uom = line.baseUom
                    line.unitPrice = line.unitPrice / ratio
                }
                lb.btnLineUom.text = line.uom
                lb.etLinePrice.setText(formatNumber(line.unitPrice, 4))
                lb.tvLineSubtotal.text = String.format(Locale.US, "$%.2f", line.subtotal)
                recalculateTotals()
            }

            lb.etLineQty.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val v = s?.toString()?.toDoubleOrNull() ?: 0.0
                    if (v != line.quantity) {
                        line.quantity = v
                        lb.tvLineSubtotal.text = String.format(Locale.US, "$%.2f", line.subtotal)
                        recalculateTotals()
                    }
                }
            })

            lb.etLinePrice.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val v = s?.toString()?.toDoubleOrNull() ?: 0.0
                    if (v != line.unitPrice) {
                        line.unitPrice = v
                        lb.tvLineSubtotal.text = String.format(Locale.US, "$%.2f", line.subtotal)
                        recalculateTotals()
                    }
                }
            })

            binding.llLinesContainer.addView(lb.root)
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun attachLineDragHandle(
        handle: View,
        card: com.google.android.material.card.MaterialCardView,
        line: OrderLineItem
    ) {
        val dp = resources.displayMetrics.density
        val defaultStroke = ContextCompat.getColor(this, R.color.surface_stroke)
        val activeStroke = ContextCompat.getColor(this, R.color.primary)
        val defaultStrokePx = (1f * dp).toInt().coerceAtLeast(1)
        val activeStrokePx = (1.8f * dp).toInt().coerceAtLeast(2)
        var startRawY = 0f
        var dragging = false

        handle.setOnTouchListener { v, event ->
            val container = binding.llLinesContainer
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    if (lines.size <= 1) return@setOnTouchListener false
                    dragging = true
                    startRawY = event.rawY
                    binding.scrollDetail.requestDisallowInterceptTouchEvent(true)
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    card.animate().cancel()
                    card.translationZ = 10f * dp
                    card.cardElevation = 10f * dp
                    card.scaleX = 1.02f
                    card.scaleY = 1.02f
                    card.alpha = 0.96f
                    card.strokeColor = activeStroke
                    card.strokeWidth = activeStrokePx
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (!dragging) return@setOnTouchListener false
                    val dy = event.rawY - startRawY
                    card.translationY = dy
                    val curIdx = container.indexOfChild(card)
                    if (curIdx < 0) return@setOnTouchListener true
                    val cardCenterY = card.top + dy + (card.height / 2f)

                    // Swap upward with previous item
                    if (curIdx > 0) {
                        val prevView = container.getChildAt(curIdx - 1)
                        val prevMid = prevView.top + (prevView.height / 2f)
                        if (cardCenterY < prevMid) {
                            val shift = prevView.height + (8f * dp)
                            java.util.Collections.swap(lines, curIdx, curIdx - 1)
                            container.removeViewAt(curIdx)
                            container.addView(card, curIdx - 1)
                            startRawY -= shift
                            card.translationY = event.rawY - startRawY
                            v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                            return@setOnTouchListener true
                        }
                    }

                    // Swap downward with next item
                    if (curIdx < container.childCount - 1) {
                        val nextView = container.getChildAt(curIdx + 1)
                        val nextMid = nextView.top + (nextView.height / 2f)
                        if (cardCenterY > nextMid) {
                            val shift = nextView.height + (8f * dp)
                            java.util.Collections.swap(lines, curIdx, curIdx + 1)
                            container.removeViewAt(curIdx)
                            container.addView(card, curIdx + 1)
                            startRawY += shift
                            card.translationY = event.rawY - startRawY
                            v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                            return@setOnTouchListener true
                        }
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    if (!dragging) return@setOnTouchListener false
                    dragging = false
                    binding.scrollDetail.requestDisallowInterceptTouchEvent(false)
                    card.animate()
                        .translationY(0f)
                        .translationZ(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(160L)
                        .withEndAction {
                            card.cardElevation = 0f
                            card.strokeColor = defaultStroke
                            card.strokeWidth = defaultStrokePx
                        }
                        .start()
                    // Keep line reference in sync just in case
                    if (lines.indexOf(line) >= 0) {
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun recalculateTotals() {
        val subtotalUsd = lines.sumOf { it.subtotal }
        val feeKhr = binding.etDeliveryFee.text?.toString()?.toDoubleOrNull() ?: 0.0
        val rate = if (khrRate > 0) khrRate else 4100.0
        val totalKhr = Math.round(subtotalUsd * rate) + Math.round(feeKhr)

        binding.tvSummaryTotalUsd.text = String.format(Locale.US, "$%.2f", subtotalUsd)
        val df = DecimalFormat("#,##0")
        binding.tvSummaryTotalKhr.text = "≈ ${df.format(totalKhr)} KHR"
    }

    private fun showDatePicker() {
        val cal = Calendar.getInstance()
        try {
            val parts = orderDate.split("-")
            if (parts.size == 3) {
                cal.set(parts[0].toInt(), parts[1].toInt() - 1, parts[2].toInt())
            }
        } catch (_: Exception) {
        }

        val dlg = DatePickerDialog(
            this,
            { _, year, month, dayOfMonth ->
                orderDate = String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, dayOfMonth)
                binding.btnOrderDate.text = orderDate
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH)
        )
        dlg.setCancelable(false)
        dlg.setCanceledOnTouchOutside(false)
        dlg.setOnKeyListener { d, keyCode, event ->
            if (event.action == KeyEvent.ACTION_UP &&
                (keyCode == KeyEvent.KEYCODE_ESCAPE || keyCode == KeyEvent.KEYCODE_BACK)
            ) {
                d.dismiss()
                true
            } else {
                false
            }
        }
        dlg.show()
    }

    private fun showBranchPicker() {
        val opts = mutableListOf<Pair<Int?, String>>()
        opts.add(null to "Main Store (HQ)")
        for (b in session.getBranches()) {
            val bid = b.id.toIntOrNull()
            if (bid != null && bid > 0) {
                opts.add(bid to b.name)
            }
        }
        val labels = opts.map { it.second }.toTypedArray()
        val checked = opts.indexOfFirst { it.first == branchId }.coerceAtLeast(0)

        val dlg = LiquidGlassDialog.builder(this)
            .setTitle("Store / Branch")
            .setSingleChoiceItems(labels, checked) { d, which ->
                branchId = opts[which].first
                binding.btnBranchSelect.text = opts[which].second
                d.dismiss()
            }
            .setNegativeButton("Close") { d, _ -> d.dismiss() }
            .setCancelable(false)
            .create()
        attachEscClose(dlg)
        dlg.setCanceledOnTouchOutside(false)
        dlg.show()
    }

    private fun priceForLineUom(pcsPrice: Double, line: OrderLineItem): Double {
        val ratio = if (line.salesUomRatioStd > 0) line.salesUomRatioStd else 1.0
        val isSalesUom = line.salesUom.isNotBlank() && line.uom.equals(line.salesUom, ignoreCase = true)
        return if (isSalesUom) pcsPrice * ratio else pcsPrice
    }

    private fun showLineTierPicker(line: OrderLineItem, lb: ItemOrderLineBinding) {
        val schemes = session.getPricingSchemes()
        if (schemes.isEmpty()) return
        val unitLabel = line.uom.ifBlank { line.baseUom.ifBlank { "pcs." } }
        val labels = schemes.map { s ->
            val pcs = line.schemePricesPcs[s.id.toString()]
            if (pcs != null) {
                val uomPrice = priceForLineUom(pcs, line)
                "${s.name}  •  $${formatNumber(uomPrice, 4)} / $unitLabel"
            } else {
                s.name
            }
        }.toTypedArray()
        val checked = schemes.indexOfFirst { it.id == line.pricingSchemeId }.coerceAtLeast(0)

        val dlg = LiquidGlassDialog.builder(this)
            .setTitle("Price Tier • ${line.sku.ifBlank { line.productName }}")
            .setSingleChoiceItems(labels, checked) { d, which ->
                val chosen = schemes[which]
                line.pricingSchemeId = chosen.id
                lb.btnLineTier.text = "${chosen.name} ▾"
                val pcs = line.schemePricesPcs[chosen.id.toString()]
                if (pcs != null) {
                    line.unitPrice = priceForLineUom(pcs, line)
                    lb.etLinePrice.setText(formatNumber(line.unitPrice, 4))
                    lb.tvLineSubtotal.text = String.format(Locale.US, "$%.2f", line.subtotal)
                    recalculateTotals()
                }
                d.dismiss()
            }
            .setNegativeButton("Close") { d, _ -> d.dismiss() }
            .setCancelable(false)
            .create()
        attachEscClose(dlg)
        dlg.setCanceledOnTouchOutside(false)
        dlg.show()
    }

    private fun showSchemePicker() {
        val schemes = session.getPricingSchemes()
        if (schemes.isEmpty()) return
        val labels = schemes.map { it.name }.toTypedArray()
        val checked = schemes.indexOfFirst { it.id == pricingSchemeId }.coerceAtLeast(0)

        val dlg = LiquidGlassDialog.builder(this)
            .setTitle("Price Group")
            .setSingleChoiceItems(labels, checked) { d, which ->
                pricingSchemeId = schemes[which].id
                binding.btnSchemeSelect.text = schemes[which].name
                d.dismiss()
            }
            .setNegativeButton("Close") { d, _ -> d.dismiss() }
            .setCancelable(false)
            .create()
        attachEscClose(dlg)
        dlg.setCanceledOnTouchOutside(false)
        dlg.show()
    }

    private fun showDeliveryManPicker() {
        val list = session.getDeliveryMen()
        val names = mutableListOf("Unassigned")
        names.addAll(list.map { it.name })
        val checked = names.indexOfFirst {
            if (deliveryMan.isBlank()) it == "Unassigned" else it.equals(deliveryMan, ignoreCase = true)
        }.coerceAtLeast(0)

        val dlg = LiquidGlassDialog.builder(this)
            .setTitle("Delivery Courier / Rider")
            .setSingleChoiceItems(names.toTypedArray(), checked) { d, which ->
                deliveryMan = if (which == 0) "" else names[which]
                binding.btnDeliveryMan.text =
                    if (deliveryMan.isBlank()) "Delivery: Unassigned" else "Delivery: $deliveryMan"
                d.dismiss()
            }
            .setNegativeButton("Close") { d, _ -> d.dismiss() }
            .setCancelable(false)
            .create()
        attachEscClose(dlg)
        dlg.setCanceledOnTouchOutside(false)
        dlg.show()
    }

    private fun openCustomerPicker() {
        val dp = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((2 * dp).toInt(), 0, (2 * dp).toInt(), 0)
        }
        val etSearch = EditText(this).apply {
            hint = "Search customer name, phone, or address..."
            isSingleLine = true
            setBackgroundResource(R.drawable.bg_search_box_clean)
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_muted))
            textSize = 13.5f
        }
        val tvHint = TextView(this).apply {
            text = "Tap a customer card to select for this order"
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_secondary))
            textSize = 11.5f
            setPadding((2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt(), (8 * dp).toInt())
        }
        val progress = android.widget.ProgressBar(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams((28 * dp).toInt(), (28 * dp).toInt()).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                bottomMargin = (6 * dp).toInt()
            }
        }
        val listWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = android.widget.ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (380 * dp).toInt()
            )
            addView(listWrap)
        }
        root.addView(etSearch)
        root.addView(tvHint)
        root.addView(progress)
        root.addView(scroll)

        val dlg = LiquidGlassDialog.builder(this)
            .setTitle("Select Customer")
            .setView(root)
            .setNegativeButton("Close") { d, _ -> d.dismiss() }
            .setCancelable(true)
            .create()
        attachEscClose(dlg)
        dlg.setCanceledOnTouchOutside(true)

        fun buildCustomerRow(c: CustomerItem): View {
            val isSelected = customerId != null && customerId == c.id
            val card = com.google.android.material.card.MaterialCardView(this).apply {
                radius = 14f * dp
                cardElevation = 0f
                setCardBackgroundColor(
                    ContextCompat.getColor(
                        this@SalesOrderDetailActivity,
                        if (isSelected) R.color.pill_teal_soft_bg else R.color.surface_subtle
                    )
                )
                strokeColor = ContextCompat.getColor(
                    this@SalesOrderDetailActivity,
                    if (isSelected) R.color.primary else R.color.surface_stroke
                )
                strokeWidth = (if (isSelected) 1.5f else 1f).let { (it * dp).toInt().coerceAtLeast(1) }
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
            }
            val nameParts = c.name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
            val initials = when {
                nameParts.size >= 2 -> "${nameParts[0].first()}${nameParts[1].first()}".uppercase(Locale.US)
                nameParts.isNotEmpty() -> nameParts[0].take(2).uppercase(Locale.US)
                else -> "C"
            }
            val avatar = TextView(this).apply {
                text = initials
                gravity = android.view.Gravity.CENTER
                textSize = 13f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.primary))
                setBackgroundResource(R.drawable.bg_pill_teal_solid)
                backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.surface_card)
                )
                layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (42 * dp).toInt()).apply {
                    marginEnd = (10 * dp).toInt()
                }
            }
            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            infoCol.addView(TextView(this).apply {
                text = c.name.ifBlank { "Unnamed Customer" }
                setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_primary))
                textSize = 13.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
            val phoneLine = if (c.contactName.isNotBlank() && c.phone.isNotBlank()) {
                "${c.contactName} • ${c.phone}"
            } else {
                c.phone.ifBlank { c.contactName.ifBlank { "No phone number" } }
            }
            infoCol.addView(TextView(this).apply {
                text = phoneLine
                setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.primary))
                textSize = 11.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            if (c.address.isNotBlank()) {
                infoCol.addView(TextView(this).apply {
                    text = c.address
                    setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_secondary))
                    textSize = 11f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }
            val badge = TextView(this).apply {
                text = if (isSelected) "✓ Active" else "Select"
                textSize = 11f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
                setBackgroundResource(R.drawable.bg_pill_teal_solid)
                backgroundTintList = ColorStateList.valueOf(
                    Color.parseColor(if (isSelected) "#059669" else "#0A6C62")
                )
                setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (8 * dp).toInt() }
            }
            row.addView(avatar)
            row.addView(infoCol)
            row.addView(badge)
            card.addView(row)
            card.setOnClickListener {
                applySelectedCustomer(c)
                dlg.dismiss()
            }
            return card
        }

        var job: Job? = null
        fun runSearch(q: String) {
            job?.cancel()
            job = uiScope.launch {
                progress.visibility = View.VISIBLE
                try {
                    val branchParam = branchId?.toString() ?: session.selectedBranch
                    val res = api.searchCustomers(q, branchParam)
                    listWrap.removeAllViews()
                    if (res.isEmpty()) {
                        listWrap.addView(TextView(this@SalesOrderDetailActivity).apply {
                            text = "No matching customers found."
                            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_secondary))
                            gravity = android.view.Gravity.CENTER
                            setPadding(0, (24 * dp).toInt(), 0, (24 * dp).toInt())
                        })
                    } else {
                        for (c in res) {
                            listWrap.addView(buildCustomerRow(c))
                        }
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Toast.makeText(this@SalesOrderDetailActivity, e.message ?: "Search failed", Toast.LENGTH_SHORT).show()
                } finally {
                    progress.visibility = View.GONE
                }
            }
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim().orEmpty()
                job?.cancel()
                job = uiScope.launch {
                    delay(280)
                    runSearch(q)
                }
            }
        })

        runSearch("")
        dlg.show()
    }

    private fun applySelectedCustomer(c: CustomerItem) {
        customerId = c.id
        customerName = c.name
        binding.tvSelectedCustomer.text = c.name
        binding.etContact.setText(c.contactName)
        binding.etPhone.setText(c.phone)
        binding.etAddress.setText(c.address)
        if (c.defaultPricingSchemeId > 0) {
            pricingSchemeId = c.defaultPricingSchemeId
        }
        renderHeaderAndActions()
    }

    private fun openQuickAddCustomerDialog(onCreated: (CustomerItem) -> Unit) {
        val qb = DialogQuickCustomerBinding.inflate(layoutInflater)
        val dlg = LiquidGlassDialog.builder(this)
            .setTitle("Quick Add Customer")
            .setView(qb.root)
            .setPositiveButton("Create Customer", null)
            .setNegativeButton("Cancel") { d, _ -> d.dismiss() }
            .setCancelable(false)
            .create()

        attachEscClose(dlg)
        dlg.setCanceledOnTouchOutside(false)
        dlg.setOnShowListener {
            val btnOk = dlg.getButton(AlertDialog.BUTTON_POSITIVE)
            btnOk.setOnClickListener {
                val name = qb.etQcName.text?.toString()?.trim().orEmpty()
                if (name.isBlank()) {
                    Toast.makeText(this, "Customer name is required", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                btnOk.isEnabled = false
                uiScope.launch {
                    try {
                        val created = api.quickAddCustomer(
                            name = name,
                            contactName = qb.etQcContact.text?.toString()?.trim().orEmpty(),
                            phone = qb.etQcPhone.text?.toString()?.trim().orEmpty(),
                            address = qb.etQcAddress.text?.toString()?.trim().orEmpty(),
                            branchId = branchId
                        )
                        dlg.dismiss()
                        onCreated(created)
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        btnOk.isEnabled = true
                        Toast.makeText(this@SalesOrderDetailActivity, e.message ?: "Failed to create customer", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        dlg.show()
    }

    private fun openProductPicker() {
        val dp = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((2 * dp).toInt(), 0, (2 * dp).toInt(), 0)
        }
        val etSearch = EditText(this).apply {
            hint = "Search SKU, product name, or barcode..."
            isSingleLine = true
            setBackgroundResource(R.drawable.bg_search_box_clean)
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_muted))
            textSize = 13.5f
        }
        val tvHint = TextView(this).apply {
            text = "Tap photo to preview image • Tap product to add to SO"
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_secondary))
            textSize = 11.5f
            setPadding((2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt(), (8 * dp).toInt())
        }
        val progress = android.widget.ProgressBar(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams((28 * dp).toInt(), (28 * dp).toInt()).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                bottomMargin = (6 * dp).toInt()
            }
        }
        val resultsScroll = androidx.core.widget.NestedScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (350 * dp).toInt()
            )
        }
        val resultsList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        resultsScroll.addView(resultsList)
        root.addView(etSearch)
        root.addView(tvHint)
        root.addView(progress)
        root.addView(resultsScroll)

        val dlg = LiquidGlassDialog.builder(this)
            .setTitle("Add Products to SO")
            .setView(root)
            .setPositiveButton("Done") { d, _ -> d.dismiss() }
            .create()
        attachEscClose(dlg)

        var job: Job? = null
        fun runSearch(q: String) {
            job?.cancel()
            job = uiScope.launch {
                if (q.isNotEmpty()) delay(220)
                progress.visibility = View.VISIBLE
                try {
                    val res = api.searchProducts(q, pricingSchemeId, locationId)
                    resultsList.removeAllViews()
                    if (res.isEmpty()) {
                        resultsList.addView(TextView(this@SalesOrderDetailActivity).apply {
                            text = "No products found"
                            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_secondary))
                            setPadding((8 * dp).toInt(), (20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt())
                        })
                    } else {
                        for (p in res) {
                            resultsList.addView(buildSoProductPickCard(p))
                        }
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Toast.makeText(this@SalesOrderDetailActivity, e.message ?: "Product lookup failed", Toast.LENGTH_SHORT).show()
                } finally {
                    progress.visibility = View.GONE
                }
            }
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                runSearch(s?.toString()?.trim().orEmpty())
            }
        })

        dlg.show()
        runSearch("")
    }

    private fun buildSoProductPickCard(p: ProductItem): View {
        val dp = resources.displayMetrics.density
        val card = com.google.android.material.card.MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8 * dp).toInt() }
            radius = 14 * dp
            cardElevation = 0f
            strokeWidth = (1 * dp).toInt()
            strokeColor = ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.surface_stroke)
            setCardBackgroundColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.surface_card))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
        }

        // Product thumbnail with tap-to-preview full image
        val thumbFrame = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt()).apply {
                marginEnd = (10 * dp).toInt()
            }
            setBackgroundResource(R.drawable.bg_product_thumb)
            isClickable = true
            isFocusable = true
        }
        val ivFallback = android.widget.ImageView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt(), android.view.Gravity.CENTER)
            setImageResource(R.drawable.ic_nav_product)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#94A3B8"))
        }
        val ivThumb = android.widget.ImageView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        thumbFrame.addView(ivFallback)
        thumbFrame.addView(ivThumb)
        ImageLoader.load(uiScope, session.baseUrl, p.imageUrl, ivThumb, ivFallback)
        thumbFrame.setOnClickListener {
            showProductImagePreviewDialog(p)
        }

        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        infoCol.addView(TextView(this).apply {
            text = p.name.ifBlank { p.sku }
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_primary))
            textSize = 13f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        val kitTag = if (p.isKit) "🧩 KIT • " else ""
        val pcsPrice = p.schemePricesPcs[pricingSchemeId.toString()] ?: p.pricePerPcs
        infoCol.addView(TextView(this).apply {
            text = "$kitTag${p.sku} • Avail: ${formatNumber(p.stockAvailable, 2)} ${p.uom}"
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_secondary))
            textSize = 11f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        infoCol.addView(TextView(this).apply {
            text = String.format(Locale.US, "$%.4f / %s", pcsPrice, p.uom)
            setTextColor(Color.parseColor("#0A6C62"))
            textSize = 11.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
        })

        val badge = TextView(this).apply {
            setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
            textSize = 11.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_pill_teal_solid)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (8 * dp).toInt() }
        }

        fun syncBadge() {
            val totalQty = lines.filter { it.productId == p.id && p.id > 0 }.sumOf { it.quantity }
            if (totalQty > 0.0) {
                badge.text = "✓ ${formatNumber(totalQty, 2)}"
                badge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
                badge.setTextColor(Color.WHITE)
                card.strokeColor = Color.parseColor("#0A6C62")
            } else {
                badge.text = "+ Add"
                badge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0A6C62"))
                badge.setTextColor(Color.WHITE)
                card.strokeColor = ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.surface_stroke)
            }
        }
        syncBadge()

        row.addView(thumbFrame)
        row.addView(infoCol)
        row.addView(badge)
        card.addView(row)
        card.setOnClickListener {
            showAddProductQtyUomDialog(p) {
                syncBadge()
            }
        }
        return card
    }

    private fun showProductImagePreviewDialog(p: ProductItem) {
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
        }
        val frame = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (260 * dp).toInt()
            ).apply { bottomMargin = (10 * dp).toInt() }
            setBackgroundResource(R.drawable.bg_product_thumb)
        }
        val tvEmpty = TextView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.CENTER
            )
            text = if (p.imageUrl.isBlank()) "No product image available" else "Loading image..."
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_secondary))
            textSize = 13f
        }
        val ivFull = android.widget.ImageView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setPadding((8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        frame.addView(tvEmpty)
        frame.addView(ivFull)
        ImageLoader.load(uiScope, session.baseUrl, p.imageUrl, ivFull, tvEmpty)
        box.addView(frame)

        val pcsPrice = p.schemePricesPcs[pricingSchemeId.toString()] ?: p.pricePerPcs
        box.addView(TextView(this).apply {
            text = "${p.sku}  •  Avail: ${formatNumber(p.stockAvailable, 2)} ${p.uom}  •  $${String.format(Locale.US, "%.4f", pcsPrice)}/${p.uom}"
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_secondary))
            textSize = 12f
            gravity = android.view.Gravity.CENTER
        })

        LiquidGlassDialog.builder(this)
            .setTitle(p.name.ifBlank { p.sku })
            .setView(box)
            .setPositiveButton("Add to SO") { d, _ ->
                d.dismiss()
                showAddProductQtyUomDialog(p) {}
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showAddProductQtyUomDialog(p: ProductItem, onAdded: () -> Unit) {
        val dp = resources.displayMetrics.density
        val baseUom = p.uom.ifBlank { "pcs." }
        val hasSalesUom = p.salesUom.isNotBlank() &&
            !p.salesUom.equals(baseUom, ignoreCase = true) &&
            p.salesUomRatioStd > 0.0
        val ratio = if (hasSalesUom) p.salesUomRatioStd else 1.0
        val basePrice = p.schemePricesPcs[pricingSchemeId.toString()] ?: p.pricePerPcs

        var selectedUom = baseUom
        var selectedQty = 1.0

        fun currentUnitPrice(): Double {
            return if (hasSalesUom && selectedUom.equals(p.salesUom, ignoreCase = true)) {
                basePrice * ratio
            } else {
                basePrice
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (4 * dp).toInt(), 0, (2 * dp).toInt())
        }

        // Compact Product Info Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.surface_subtle))
                cornerRadius = 12f * dp
                setStroke((1 * dp).toInt(), ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.surface_stroke))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (12 * dp).toInt() }
        }
        val thumb = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams((46 * dp).toInt(), (46 * dp).toInt()).apply {
                marginEnd = (10 * dp).toInt()
            }
            setBackgroundResource(R.drawable.bg_product_thumb)
        }
        val ivFallback = android.widget.ImageView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt(), android.view.Gravity.CENTER)
            setImageResource(R.drawable.ic_nav_product)
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_muted))
        }
        val ivPhoto = android.widget.ImageView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        thumb.addView(ivFallback)
        thumb.addView(ivPhoto)
        ImageLoader.load(uiScope, session.baseUrl, p.imageUrl, ivPhoto, ivFallback)

        val metaCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        metaCol.addView(TextView(this).apply {
            text = p.sku.ifBlank { "#${p.id}" }
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.primary))
            textSize = 11.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        metaCol.addView(TextView(this).apply {
            text = "Avail: ${formatNumber(p.stockAvailable, 2)} $baseUom" +
                if (hasSalesUom) " • 1 ${p.salesUom} = ${formatNumber(ratio, 0)} $baseUom" else ""
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_secondary))
            textSize = 11f
            maxLines = 2
        })
        header.addView(thumb)
        header.addView(metaCol)
        root.addView(header)

        // UOM Selector Label + Pills
        root.addView(TextView(this).apply {
            text = "UNIT (UOM)"
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_secondary))
            textSize = 10.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (6 * dp).toInt()
            }
        })

        val uomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (12 * dp).toInt()
            }
        }
        val uomOptions = if (hasSalesUom) listOf(baseUom, p.salesUom) else listOf(baseUom)
        val uomButtons = mutableListOf<Pair<String, com.google.android.material.button.MaterialButton>>()

        val tvUnitPrice = TextView(this).apply {
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_secondary))
            textSize = 11.5f
        }
        val tvLineTotal = TextView(this).apply {
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.primary))
            textSize = 17f
            setTypeface(null, android.graphics.Typeface.BOLD)
        }

        fun updateSummary() {
            val unit = currentUnitPrice()
            tvUnitPrice.text = String.format(Locale.US, "$%.4f / %s", unit, selectedUom)
            tvLineTotal.text = String.format(Locale.US, "$%.2f", unit * selectedQty)
        }

        fun styleUomPills() {
            val activeFg = ContextCompat.getColor(this, R.color.primary)
            val activeBg = ContextCompat.getColor(this, R.color.pill_teal_soft_bg)
            val idleFg = ContextCompat.getColor(this, R.color.text_body)
            val idleBg = ContextCompat.getColor(this, R.color.surface_subtle)
            val idleStroke = ContextCompat.getColor(this, R.color.surface_stroke)
            for ((u, b) in uomButtons) {
                val active = u.equals(selectedUom, ignoreCase = true)
                b.backgroundTintList = ColorStateList.valueOf(if (active) activeBg else idleBg)
                b.strokeColor = ColorStateList.valueOf(if (active) activeFg else idleStroke)
                b.strokeWidth = (if (active) 1.5f else 1f).let { (it * dp).toInt().coerceAtLeast(1) }
                b.setTextColor(if (active) activeFg else idleFg)
            }
        }

        uomOptions.forEachIndexed { i, u ->
            val btn = com.google.android.material.button.MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = if (hasSalesUom && u.equals(p.salesUom, ignoreCase = true)) {
                    "$u (${formatNumber(ratio, 0)} $baseUom)"
                } else {
                    u
                }
                isAllCaps = false
                textSize = 12f
                setTypeface(null, android.graphics.Typeface.BOLD)
                cornerRadius = (999 * dp).toInt()
                insetTop = 0
                insetBottom = 0
                minHeight = 0
                minimumHeight = 0
                layoutParams = LinearLayout.LayoutParams(0, (38 * dp).toInt(), 1f).apply {
                    if (i > 0) marginStart = (8 * dp).toInt()
                }
                setOnClickListener {
                    selectedUom = u
                    styleUomPills()
                    updateSummary()
                }
            }
            uomButtons.add(u to btn)
            uomRow.addView(btn)
        }
        styleUomPills()
        root.addView(uomRow)

        // Quantity Label + Stepper / Input
        root.addView(TextView(this).apply {
            text = "QUANTITY"
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_secondary))
            textSize = 10.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (6 * dp).toInt()
            }
        })

        val qtyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (12 * dp).toInt()
            }
        }
        val etQty = EditText(this).apply {
            setText("1")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            gravity = android.view.Gravity.CENTER
            textSize = 16f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_primary))
            setBackgroundResource(R.drawable.bg_search_box_clean)
            layoutParams = LinearLayout.LayoutParams(0, (44 * dp).toInt(), 1f).apply {
                marginStart = (8 * dp).toInt()
                marginEnd = (8 * dp).toInt()
            }
            selectAll()
        }
        val btnMinus = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = "−"
            textSize = 18f
            insetTop = 0
            insetBottom = 0
            setPadding(0, 0, 0, 0)
            cornerRadius = (12 * dp).toInt()
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.surface_subtle))
            strokeColor = ColorStateList.valueOf(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.surface_stroke))
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt())
            setOnClickListener {
                val next = (selectedQty - 1.0).coerceAtLeast(1.0)
                selectedQty = next
                etQty.setText(formatNumber(next, 2))
                etQty.setSelection(etQty.text.length)
                updateSummary()
            }
        }
        val btnPlus = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = "+"
            textSize = 18f
            insetTop = 0
            insetBottom = 0
            setPadding(0, 0, 0, 0)
            cornerRadius = (12 * dp).toInt()
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.surface_subtle))
            strokeColor = ColorStateList.valueOf(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.surface_stroke))
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt())
            setOnClickListener {
                val next = selectedQty + 1.0
                selectedQty = next
                etQty.setText(formatNumber(next, 2))
                etQty.setSelection(etQty.text.length)
                updateSummary()
            }
        }
        etQty.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val v = s?.toString()?.toDoubleOrNull() ?: 0.0
                selectedQty = if (v > 0.0) v else 0.0
                updateSummary()
            }
        })
        qtyRow.addView(btnMinus)
        qtyRow.addView(etQty)
        qtyRow.addView(btnPlus)
        root.addView(qtyRow)

        // Live Subtotal Row
        val summaryCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.pill_teal_soft_bg))
                cornerRadius = 12f * dp
            }
        }
        val priceCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        priceCol.addView(TextView(this).apply {
            text = "Unit Price"
            setTextColor(ContextCompat.getColor(this@SalesOrderDetailActivity, R.color.text_secondary))
            textSize = 10.5f
        })
        priceCol.addView(tvUnitPrice)
        summaryCard.addView(priceCol)
        summaryCard.addView(tvLineTotal)
        root.addView(summaryCard)

        updateSummary()

        val dlg = LiquidGlassDialog.builder(this)
            .setTitle(p.name.ifBlank { p.sku })
            .setView(root)
            .setPositiveButton("Add to SO") { d, _ ->
                val qty = etQty.text?.toString()?.toDoubleOrNull() ?: selectedQty
                if (qty <= 0.0) {
                    Toast.makeText(this, "Enter a quantity greater than 0", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val unit = currentUnitPrice()
                addProductWithQtyUom(p, qty, selectedUom, unit)
                onAdded()
                Toast.makeText(
                    this,
                    "Added ${formatNumber(qty, 2)} $selectedUom of ${p.sku}",
                    Toast.LENGTH_SHORT
                ).show()
                d.dismiss()
            }
            .setNegativeButton("Cancel") { d, _ -> d.dismiss() }
            .setCancelable(true)
            .create()
        attachEscClose(dlg)
        dlg.show()
    }

    private fun addProductWithQtyUom(p: ProductItem, qty: Double, uom: String, unitPrice: Double) {
        val base = p.uom.ifBlank { "pcs." }
        val existing = lines.firstOrNull { it.productId == p.id && it.uom.equals(uom, ignoreCase = true) }
        if (existing != null) {
            existing.quantity += qty
            existing.unitPrice = unitPrice
        } else {
            lines.add(
                OrderLineItem(
                    productId = p.id,
                    sku = p.sku,
                    productName = p.name,
                    quantity = qty,
                    uom = uom,
                    baseUom = base,
                    salesUom = p.salesUom,
                    salesUomRatioStd = p.salesUomRatioStd,
                    unitPrice = unitPrice,
                    pricingSchemeId = pricingSchemeId,
                    schemePricesPcs = p.schemePricesPcs,
                    imageUrl = p.imageUrl
                )
            )
        }
        renderLines()
        recalculateTotals()
    }

    private fun addOrIncrementProduct(p: ProductItem) {
        val base = p.uom.ifBlank { "pcs." }
        val pcsPrice = p.schemePricesPcs[pricingSchemeId.toString()] ?: p.pricePerPcs
        addProductWithQtyUom(p, 1.0, base, pcsPrice)
    }

    private fun showPaymentMethodDialog() {
        if (customerId == null || customerId == 0) {
            Toast.makeText(this, "Please select a customer first", Toast.LENGTH_SHORT).show()
            return
        }
        if (lines.isEmpty()) {
            Toast.makeText(this, "Please add at least one product", Toast.LENGTH_SHORT).show()
            return
        }
        val methods = arrayOf("ABA Bank", "Cash", "ACLEDA", "KB PRASAC")
        var selectedIdx = methods.indexOfFirst { it.equals(paymentMethod, ignoreCase = true) }.coerceAtLeast(0)

        val dlg = LiquidGlassDialog.builder(this)
            .setTitle("Complete & Pay")
            .setSingleChoiceItems(methods, selectedIdx) { _, which ->
                selectedIdx = which
            }
            .setPositiveButton("Confirm Payment") { _, _ ->
                paymentMethod = methods[selectedIdx]
                saveOrder(markCompletePay = true)
            }
            .setNegativeButton("Cancel") { d, _ -> d.dismiss() }
            .setCancelable(false)
            .create()
        attachEscClose(dlg)
        dlg.setCanceledOnTouchOutside(false)
        dlg.show()
    }

    private fun saveOrder(markCompletePay: Boolean) {
        if (isSaving) return
        val cid = customerId
        if (cid == null || cid == 0) {
            Toast.makeText(this, "Please select a customer", Toast.LENGTH_SHORT).show()
            return
        }
        if (lines.isEmpty()) {
            Toast.makeText(this, "Please add at least one product", Toast.LENGTH_SHORT).show()
            return
        }

        isSaving = true
        setBusy(true)
        val feeKhr = binding.etDeliveryFee.text?.toString()?.toDoubleOrNull() ?: 0.0
        val contact = binding.etContact.text?.toString()?.trim().orEmpty()
        val phone = binding.etPhone.text?.toString()?.trim().orEmpty()
        val address = binding.etAddress.text?.toString()?.trim().orEmpty()
        val notes = binding.etNotes.text?.toString()?.trim().orEmpty()

        uiScope.launch {
            try {
                val res = api.saveSalesOrder(
                    orderId = orderId,
                    customerId = cid,
                    branchId = branchId,
                    locationId = locationId,
                    orderDate = orderDate,
                    pricingSchemeId = pricingSchemeId,
                    contact = contact,
                    phone = phone,
                    address = address,
                    deliveryMan = deliveryMan,
                    deliveryFeeKhr = feeKhr,
                    paymentMethod = paymentMethod,
                    notes = notes,
                    lines = lines,
                    markCompletePay = markCompletePay
                )
                val returnedId = res.optInt("order_id", res.optInt("id", orderId))
                if (returnedId > 0) {
                    orderId = returnedId
                }
                setResult(Activity.RESULT_OK)
                Toast.makeText(
                    this@SalesOrderDetailActivity,
                    if (markCompletePay) "Order completed & paid!" else "Sales order saved!",
                    Toast.LENGTH_SHORT
                ).show()

                if (orderId > 0) {
                    val fresh = api.getSalesOrderDetail(orderId)
                    applyDetail(fresh)
                }
            } catch (e: ApiException) {
                Toast.makeText(this@SalesOrderDetailActivity, e.message ?: "Save failed", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Toast.makeText(this@SalesOrderDetailActivity, e.message ?: "Network error", Toast.LENGTH_LONG).show()
            } finally {
                isSaving = false
                setBusy(false)
            }
        }
    }

    private fun confirmReopenOrder() {
        if (orderId <= 0) return
        val dlg = LiquidGlassDialog.builder(this)
            .setTitle("Reopen Order")
            .setMessage("Reopen $orderNumber back to OPEN status for editing?")
            .setPositiveButton("Reopen") { _, _ ->
                setBusy(true)
                uiScope.launch {
                    try {
                        api.reopenOrder(orderId)
                        setResult(Activity.RESULT_OK)
                        val fresh = api.getSalesOrderDetail(orderId)
                        applyDetail(fresh)
                        Toast.makeText(this@SalesOrderDetailActivity, "Order reopened", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        Toast.makeText(this@SalesOrderDetailActivity, e.message ?: "Failed to reopen", Toast.LENGTH_LONG).show()
                    } finally {
                        setBusy(false)
                    }
                }
            }
            .setNegativeButton("Cancel") { d, _ -> d.dismiss() }
            .setCancelable(false)
            .create()
        attachEscClose(dlg)
        dlg.setCanceledOnTouchOutside(false)
        dlg.show()
    }

    private fun confirmCancelOrder() {
        if (orderId <= 0) return
        val dlg = LiquidGlassDialog.builder(this)
            .setTitle("Cancel Order")
            .setMessage("Are you sure you want to cancel $orderNumber?")
            .setPositiveButton("Cancel Order") { _, _ ->
                setBusy(true)
                uiScope.launch {
                    try {
                        api.cancelOrder(orderId)
                        setResult(Activity.RESULT_OK)
                        val fresh = api.getSalesOrderDetail(orderId)
                        applyDetail(fresh)
                        Toast.makeText(this@SalesOrderDetailActivity, "Order cancelled", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        Toast.makeText(this@SalesOrderDetailActivity, e.message ?: "Failed to cancel", Toast.LENGTH_LONG).show()
                    } finally {
                        setBusy(false)
                    }
                }
            }
            .setNegativeButton("Keep Order") { d, _ -> d.dismiss() }
            .setCancelable(false)
            .create()
        attachEscClose(dlg)
        dlg.setCanceledOnTouchOutside(false)
        dlg.show()
    }

    private fun renderSignatureButton() {
        val btn = binding.btnActionSignature
        if (showInvoiceSignature) {
            val activeColor = ContextCompat.getColor(this, R.color.primary)
            val bgColor = ContextCompat.getColor(this, R.color.pill_teal_soft_bg)
            btn.backgroundTintList = ColorStateList.valueOf(bgColor)
            btn.strokeColor = ColorStateList.valueOf(activeColor)
            btn.setTextColor(activeColor)
            btn.iconTint = ColorStateList.valueOf(activeColor)
            btn.text = "Sig"
            btn.alpha = 1f
        } else {
            val mutedColor = ContextCompat.getColor(this, R.color.text_secondary)
            val bgColor = ContextCompat.getColor(this, R.color.surface_card)
            val strokeColor = ContextCompat.getColor(this, R.color.surface_stroke)
            btn.backgroundTintList = ColorStateList.valueOf(bgColor)
            btn.strokeColor = ColorStateList.valueOf(strokeColor)
            btn.setTextColor(mutedColor)
            btn.iconTint = ColorStateList.valueOf(mutedColor)
            btn.text = "Sig"
            btn.alpha = 0.72f
        }
    }

    private fun syncInvoiceSignatureState() {
        val targetBranch = branchId ?: 0
        sigFetchedForBranch = targetBranch
        uiScope.launch {
            try {
                showInvoiceSignature = api.getInvoiceShowSignature(if (targetBranch > 0) targetBranch else null)
                renderSignatureButton()
            } catch (_: Exception) {
            }
        }
    }

    private fun toggleInvoiceSignature() {
        val next = !showInvoiceSignature
        showInvoiceSignature = next
        renderSignatureButton()
        val targetBranch = branchId?.takeIf { it > 0 }
        uiScope.launch {
            try {
                val saved = api.setInvoiceShowSignature(next, targetBranch)
                showInvoiceSignature = saved
                renderSignatureButton()
                Toast.makeText(
                    this@SalesOrderDetailActivity,
                    if (saved) "Signature: Shown on invoice" else "Signature: Hidden on invoice",
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                showInvoiceSignature = !next
                renderSignatureButton()
                Toast.makeText(
                    this@SalesOrderDetailActivity,
                    e.message ?: "Could not update signature setting",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun openPrintPreview() {
        if (orderId <= 0 || printUrl.isBlank()) {
            Toast.makeText(this, "Save the order first to preview", Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(
            Intent(this, InvoicePrintActivity::class.java)
                .putExtra(InvoicePrintActivity.EXTRA_ORDER_NUMBER, orderNumber)
                .putExtra(InvoicePrintActivity.EXTRA_PRINT_URL, printUrl)
                .putExtra(InvoicePrintActivity.EXTRA_TELEGRAM_URL, telegramUrl)
                .putExtra(InvoicePrintActivity.EXTRA_SHARE_CAPTION, shareCaption)
                .putExtra(InvoicePrintActivity.EXTRA_BRANCH_ID, branchId ?: 0)
                .putExtra(InvoicePrintActivity.EXTRA_SHOW_SIGNATURE, showInvoiceSignature)
        )
    }

    private fun openExportJpg() {
        if (orderId <= 0 || printUrl.isBlank()) {
            Toast.makeText(this, "Save the order first to export JPG", Toast.LENGTH_SHORT).show()
            return
        }
        // Launch InvoicePrintActivity with auto-export flag.
        // The visible WebView renders the invoice fully, html2canvas works correctly,
        // and the AndroidGalleryBridge JS interface saves the JPG directly to Gallery.
        val intent = Intent(this, InvoicePrintActivity::class.java).apply {
            putExtra(InvoicePrintActivity.EXTRA_ORDER_NUMBER, orderNumber)
            putExtra(InvoicePrintActivity.EXTRA_PRINT_URL, printUrl)
            putExtra(InvoicePrintActivity.EXTRA_TELEGRAM_URL, telegramUrl)
            putExtra(InvoicePrintActivity.EXTRA_SHARE_CAPTION, shareCaption)
            putExtra(InvoicePrintActivity.EXTRA_TITLE, "Exporting • $orderNumber")
            putExtra(InvoicePrintActivity.EXTRA_AUTO_EXPORT_JPG, true)
            putExtra(InvoicePrintActivity.EXTRA_BRANCH_ID, branchId ?: 0)
            putExtra(InvoicePrintActivity.EXTRA_SHOW_SIGNATURE, showInvoiceSignature)
        }
        startActivity(intent)
    }

    private fun openLabelPrintPreview() {
        val resolvedLabelUrl = when {
            labelPrintUrl.isNotBlank() -> labelPrintUrl
            printUrl.isNotBlank() -> printUrl.replace("type=invoice", "type=label")
            else -> ""
        }
        if (orderId <= 0 || resolvedLabelUrl.isBlank()) {
            Toast.makeText(this, "Save the order first to print delivery label", Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(
            Intent(this, InvoicePrintActivity::class.java)
                .putExtra(InvoicePrintActivity.EXTRA_ORDER_NUMBER, orderNumber)
                .putExtra(InvoicePrintActivity.EXTRA_PRINT_URL, resolvedLabelUrl)
                .putExtra(InvoicePrintActivity.EXTRA_TELEGRAM_URL, "")
                .putExtra(InvoicePrintActivity.EXTRA_SHARE_CAPTION, "Delivery Label $orderNumber")
                .putExtra(InvoicePrintActivity.EXTRA_TITLE, "Delivery Label • $orderNumber")
                .putExtra(InvoicePrintActivity.EXTRA_PRINT_BTN_TEXT, "Print Label")
        )
    }

    private fun shareOrder() {
        if (orderId <= 0 || printUrl.isBlank()) {
            Toast.makeText(this, "Save the order first to share", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, InvoicePrintActivity::class.java).apply {
            putExtra(InvoicePrintActivity.EXTRA_ORDER_NUMBER, orderNumber)
            putExtra(InvoicePrintActivity.EXTRA_PRINT_URL, printUrl)
            putExtra(InvoicePrintActivity.EXTRA_TELEGRAM_URL, telegramUrl)
            putExtra(InvoicePrintActivity.EXTRA_SHARE_CAPTION, shareCaption)
            putExtra(InvoicePrintActivity.EXTRA_TITLE, "Share • $orderNumber")
            putExtra(InvoicePrintActivity.EXTRA_AUTO_SHARE_JPG, true)
            putExtra(InvoicePrintActivity.EXTRA_BRANCH_ID, branchId ?: 0)
            putExtra(InvoicePrintActivity.EXTRA_SHOW_SIGNATURE, showInvoiceSignature)
        }
        startActivity(intent)
    }

    private fun setBusy(busy: Boolean) {
        binding.progressDetail.visibility = if (busy) View.VISIBLE else View.GONE
        binding.btnActionSignature.isEnabled = !busy
        binding.btnActionShare.isEnabled = !busy
        binding.btnActionLeft.isEnabled = !busy
        binding.btnActionRight.isEnabled = !busy
    }

    private fun attachEscClose(dialog: AlertDialog) {
        dialog.setOnKeyListener { d, keyCode, event ->
            if (event.action == KeyEvent.ACTION_UP &&
                (keyCode == KeyEvent.KEYCODE_ESCAPE || keyCode == KeyEvent.KEYCODE_BACK)
            ) {
                d.dismiss()
                true
            } else {
                false
            }
        }
    }

    private fun formatNumber(value: Double, decimals: Int): String {
        if (decimals == 0) return Math.round(value).toString()
        val s = String.format(Locale.US, "%.${decimals}f", value)
        return if (s.contains('.')) s.trimEnd('0').trimEnd('.') else s
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

    private class PickerAdapter(
        private val onPick: (Int) -> Unit
    ) : RecyclerView.Adapter<PickerAdapter.VH>() {

        private val data = mutableListOf<Triple<String, String, String>>()

        fun setItems(items: List<Triple<String, String, String>>) {
            data.clear()
            data.addAll(items)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val binding = ItemPickerRowBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return VH(binding)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val (title, sub, right) = data[position]
            holder.binding.tvPickTitle.text = title
            holder.binding.tvPickSub.text = sub
            holder.binding.tvPickRight.text = right
            holder.binding.tvPickRight.visibility = if (right.isBlank()) View.GONE else View.VISIBLE
            holder.binding.root.setOnClickListener { onPick(position) }
        }

        override fun getItemCount(): Int = data.size

        class VH(val binding: ItemPickerRowBinding) : RecyclerView.ViewHolder(binding.root)
    }

    companion object {
        const val EXTRA_ORDER_ID = "extra_order_id"
    }
}

package com.inflow.premium.ui

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView
import com.inflow.premium.MainActivity
import com.inflow.premium.R
import com.inflow.premium.data.ApiClient
import com.inflow.premium.data.ProductDetail
import com.inflow.premium.data.SessionManager
import com.inflow.premium.databinding.ActivityProductDetailBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ProductDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityProductDetailBinding
    private lateinit var session: SessionManager
    private lateinit var api: ApiClient
    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private var productId: Int = 0
    private var productSku: String = ""
    private var currentDetail: ProductDetail? = null
    private var activeTab = TAB_OVERVIEW
    private val numFmt = DecimalFormat("#,##0.##")
    private val moneyFmt = DecimalFormat("#,##0.00")

    private val requestLegacyStorageLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                savePriceTableAsJpg()
            } else {
                Toast.makeText(this, "Storage permission needed to save JPG to Pictures", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = SessionManager(this)
        if (!session.isLoggedIn()) {
            finish()
            return
        }

        binding = ActivityProductDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        api = ApiClient(session)

        productId = intent.getIntExtra(EXTRA_PRODUCT_ID, 0)
        productSku = intent.getStringExtra(EXTRA_PRODUCT_SKU).orEmpty()
        val initialName = intent.getStringExtra(EXTRA_PRODUCT_NAME).orEmpty()

        binding.tvProdDetHeaderSku.text = if (productSku.isNotBlank()) "$productSku â€¢" else "Product"
        if (initialName.isNotBlank()) binding.tvProdDetailName.text = initialName

        EdgeToEdgeHelper.apply(
            activity = this,
            rootView = binding.root,
            topContentView = binding.topHeader,
            topScrimView = binding.topScrim,
            bottomNavContainer = binding.bottomDockGroup,
            bottomScrimView = binding.bottomScrim,
            scrollableView = binding.scrollProductDetail,
            extraTopDp = 4,
            extraBottomScrollDp = 110
        )
        binding.topHeader.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val topH = v.height
            if (topH > 0 && binding.scrollProductDetail.paddingTop != topH) {
                binding.scrollProductDetail.setPadding(
                    binding.scrollProductDetail.paddingLeft,
                    topH,
                    binding.scrollProductDetail.paddingRight,
                    binding.scrollProductDetail.paddingBottom
                )
            }
        }

        binding.btnProdDetBack.setOnClickListener { finish() }
        binding.btnProdDetRefresh.setOnClickListener { loadDetail() }
        binding.btnProdDetMore.setOnClickListener { anchor ->
            val popup = PopupMenu(this, anchor)
            popup.menu.add(0, 1, 1, "Open in Web App")
            popup.menu.add(0, 2, 2, "Refresh")
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> openWebProduct()
                    2 -> loadDetail()
                }
                true
            }
            popup.show()
        }

        binding.tabOverview.setOnClickListener { switchTab(TAB_OVERVIEW) }
        binding.tabKit.setOnClickListener { switchTab(TAB_KIT) }
        binding.tabVendors.setOnClickListener { switchTab(TAB_VENDORS) }
        binding.tabOrderHistory.setOnClickListener { switchTab(TAB_ORDERS) }
        binding.tabPurchaseHistory.setOnClickListener { switchTab(TAB_PURCHASES) }
        binding.tabMovementHistory.setOnClickListener { switchTab(TAB_MOVEMENTS) }

        binding.btnEditProduct.setOnClickListener { openWebProduct() }
        binding.btnStockAdjust.setOnClickListener { openWebProduct() }
        binding.btnInvAdjust.setOnClickListener { openWebProduct() }
        binding.btnSavePriceJpg.setOnClickListener { savePriceTableAsJpg() }

        loadDetail()
    }

    private fun openWebProduct(hash: String = "") {
        val path = if (productId > 0) "/products/$productId$hash" else "/products"
        startActivity(
            Intent(this, MainActivity::class.java).putExtra("extra_url", api.buildWebPortalUrl(path))
        )
    }

    private fun loadDetail() {
        if (productId <= 0) return
        binding.progressProdDetail.visibility = View.VISIBLE
        uiScope.launch {
            try {
                val d = api.getProductDetail(productId)
                currentDetail = d
                bindDetail(d)
                renderActiveTab()
            } catch (e: Exception) {
                Toast.makeText(this@ProductDetailActivity, e.message ?: "Failed to load product", Toast.LENGTH_SHORT).show()
            } finally {
                binding.progressProdDetail.visibility = View.GONE
            }
        }
    }

    private fun switchTab(tab: String) {
        activeTab = tab
        renderActiveTab()
    }

    private fun styleTab(tv: TextView, selected: Boolean) {
        if (selected) {
            tv.setBackgroundResource(R.drawable.bg_pill_teal_solid)
            tv.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0284C7"))
            tv.setTextColor(Color.WHITE)
        } else {
            tv.setBackgroundResource(R.drawable.bg_floating_top_capsule)
            tv.backgroundTintList = null
            tv.setTextColor(Color.parseColor("#475569"))
        }
    }

    private fun renderActiveTab() {
        styleTab(binding.tabOverview, activeTab == TAB_OVERVIEW)
        styleTab(binding.tabKit, activeTab == TAB_KIT)
        styleTab(binding.tabVendors, activeTab == TAB_VENDORS)
        styleTab(binding.tabOrderHistory, activeTab == TAB_ORDERS)
        styleTab(binding.tabPurchaseHistory, activeTab == TAB_PURCHASES)
        styleTab(binding.tabMovementHistory, activeTab == TAB_MOVEMENTS)

        if (activeTab == TAB_OVERVIEW) {
            binding.llSectionOverview.visibility = View.VISIBLE
            binding.llSectionTabContent.visibility = View.GONE
            return
        }

        binding.llSectionOverview.visibility = View.GONE
        binding.llSectionTabContent.visibility = View.VISIBLE
        binding.llSectionTabContent.removeAllViews()

        val d = currentDetail ?: return
        when (activeTab) {
            TAB_KIT -> renderBomTab(d)
            TAB_VENDORS -> renderVendorsTab(d)
            TAB_ORDERS -> renderOrderHistoryTab(d, isPo = false)
            TAB_PURCHASES -> renderOrderHistoryTab(d, isPo = true)
            TAB_MOVEMENTS -> renderMovementsTab(d)
        }
    }

    private fun bindDetail(d: ProductDetail) {
        productSku = d.sku
        binding.tvProdDetHeaderSku.text = "${d.sku} â€¢"
        binding.tvProdDetailSku.text = "SKU: ${d.sku}"
        binding.tvProdDetailName.text = d.name.ifBlank { d.sku }
        binding.tvProdCategory.text = d.categoryName.ifBlank { "Uncategorized" }
        binding.tvProdBarcode.text = d.barcode.ifBlank { "â€”" }
        binding.tvProdDescription.text = d.description.ifBlank { "No product description" }

        binding.tabKit.text = "Combined / Kit (${d.boms.size})"
        binding.tabOrderHistory.text = "Order history (${d.orderHistory.size})"
        binding.tabPurchaseHistory.text = "Purchase history (${d.purchaseHistory.size})"

        if (d.isKit) {
            binding.tvProdActiveBadge.text = "ðŸ§© KIT â€¢ ${if (d.isActive) "ACTIVE" else "INACTIVE"}"
            binding.tvProdActiveBadge.setTextColor(Color.parseColor("#6D28D9"))
            binding.tvProdActiveBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.surface_subtle))
        } else if (d.isActive) {
            binding.tvProdActiveBadge.text = "ACTIVE ITEM"
            binding.tvProdActiveBadge.setTextColor(Color.parseColor("#059669"))
            binding.tvProdActiveBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.paid_green_bg))
        } else {
            binding.tvProdActiveBadge.text = "INACTIVE"
            binding.tvProdActiveBadge.setTextColor(ContextCompat.getColor(this, R.color.cancel_red))
            binding.tvProdActiveBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.cancel_red_bg))
        }

        ImageLoader.load(uiScope, session.baseUrl, d.imageUrl, binding.ivProdHero, binding.ivProdHeroPlaceholder)

        binding.tvTotalOnHand.text = numFmt.format(d.totalOnHand)
        binding.tvTotalOnHandUnit.text = d.uom
        binding.tvTotalReserved.text = numFmt.format(d.totalReserved)
        binding.tvTotalReservedUnit.text = d.uom
        val displayAvail = if (d.isKit) d.buildableQty else d.totalAvailable
        binding.tvTotalAvailLabel.text = if (d.isKit) "AVAILABLE (KIT)" else "AVAILABLE"
        binding.tvTotalAvailable.text = numFmt.format(displayAvail)
        binding.tvTotalAvailable.setTextColor(
            Color.parseColor(if (displayAvail > 0) "#059669" else "#DC2626")
        )
        binding.tvTotalAvailUnit.text = if (d.isKit) "${d.uom} buildable" else d.uom

        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val primaryTextColor = ContextCompat.getColor(this, R.color.text_primary)
        val secondaryTextColor = ContextCompat.getColor(this, R.color.text_secondary)

        binding.llInventoryList.removeAllViews()
        val invList = d.inventory.ifEmpty {
            listOf(com.inflow.premium.data.ProductInventoryLocation(100, d.defaultLocationName, displayAvail, 0.0, 0.0))
        }
        val maxStock = invList.maxOf { maxOf(it.onHand, it.available) }.coerceAtLeast(1.0)
        for (loc in invList) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_product_thumb)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val tvLoc = TextView(this).apply {
                text = loc.locationName
                setTextColor(primaryTextColor)
                textSize = 12.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvQty = TextView(this).apply {
                text = "Avail: ${numFmt.format(loc.available)} ${d.uom}"
                setTextColor(Color.parseColor(if (loc.available > 0) "#059669" else "#DC2626"))
                textSize = 12.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            topRow.addView(tvLoc)
            topRow.addView(tvQty)
            box.addView(topRow)

            val metricsLine = TextView(this).apply {
                text = "In Hand: ${numFmt.format(loc.onHand)}  â€¢  Reserve: ${numFmt.format(loc.reserved)}  â€¢  Available: ${numFmt.format(loc.available)} ${d.uom}"
                setTextColor(secondaryTextColor)
                textSize = 11f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(3) }
            }
            box.addView(metricsLine)

            val barVal = if (d.isKit) loc.available else loc.onHand
            val pb = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = ((barVal / maxStock) * 100).toInt().coerceIn(5, 100)
                progressTintList = ColorStateList.valueOf(
                    if (loc.available > d.reorderPoint) Color.parseColor("#059669") else Color.parseColor("#EF4444")
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(7)
                ).apply { topMargin = dp(6) }
            }
            box.addView(pb)

            val footRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            }
            val tvReorder = TextView(this).apply {
                text = "Reorder Point: ${numFmt.format(d.reorderPoint)} ${d.uom}"
                setTextColor(secondaryTextColor)
                textSize = 11f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvHealth = TextView(this).apply {
                text = if (loc.available > d.reorderPoint) "Healthy Stock" else "Low Stock"
                setTextColor(if (loc.available > d.reorderPoint) Color.parseColor("#059669") else ContextCompat.getColor(this@ProductDetailActivity, R.color.cancel_red))
                textSize = 11f
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            footRow.addView(tvReorder)
            footRow.addView(tvHealth)
            box.addView(footRow)
            binding.llInventoryList.addView(box)
        }

        // Storage Info
        binding.tvStorageDefaultLoc.text = d.defaultLocationName.ifBlank { "Main Warehouse" }
        binding.tvStorageSubloc.text = d.sublocation.ifBlank { "Unassigned" }
        binding.tvStorageReorderQty.text = if (d.reorderQty > 0) numFmt.format(d.reorderQty) else "â€”"
        binding.tvStorageStdCost.text = String.format(Locale.US, "$%.4f", d.standardCost)

        // UOM & Packaging
        binding.tvStdUomBadge.text = "Standard: ${d.uom}"
        binding.tvSalesUomVal.text = d.salesUom.ifBlank { d.uom }
        binding.tvPurchasingUomVal.text = d.purchasingUom.ifBlank { d.salesUom.ifBlank { d.uom } }
        binding.tvConversionRate.text = if (d.salesUom.isNotBlank() && !d.salesUom.equals(d.uom, true)) {
            "Conversion Rate: 1.000 ${d.salesUom} = ${String.format(Locale.US, "%.3f", d.salesUomRatioStd)} ${d.uom}"
        } else {
            "Conversion Rate: 1.000 ${d.uom}"
        }
        binding.tvDimL.text = numFmt.format(d.length)
        binding.tvDimW.text = numFmt.format(d.width)
        binding.tvDimH.text = numFmt.format(d.height)

        // Bottom Product Price Table Card
        val pt = d.priceTable
        if (pt != null) {
            binding.llPriceTableSectionBar.visibility = View.VISIBLE
            binding.cardPriceTable.visibility = View.VISIBLE
            binding.tvPriceTableSku.text = d.sku.ifBlank { "#${d.id}" }
            binding.tvPriceTableProductTitle.text = d.name.ifBlank { d.sku }
            ImageLoader.load(uiScope, session.baseUrl, d.imageUrl, binding.ivPriceTablePhoto, binding.tvPriceTablePhotoEmpty)

            // Specs column with warm peach circular icon badges matching Desktop Price Card 1-to-1
            binding.llPriceTableSpecs.removeAllViews()
            val specItems: List<Triple<String, String, String>> = if (pt.specRows.isNotEmpty()) {
                pt.specRows.map { r ->
                    val glyph = when (r.icon.lowercase(Locale.US)) {
                        "size" -> "â†”"
                        "carton" -> "ðŸ“¦"
                        "layers" -> "â›"
                        "package" -> "ðŸ“¦"
                        else -> "â€¢"
                    }
                    Triple(glyph, r.main, r.sub)
                }
            } else {
                val rawSpecs = pt.detailLines.ifEmpty { listOfNotNull(pt.dimStr.takeIf { it.isNotBlank() }) }
                val grouped = mutableListOf<Pair<String, String>>()
                var idxSpec = 0
                while (idxSpec < rawSpecs.size) {
                    val cur = rawSpecs[idxSpec]
                    val next = rawSpecs.getOrNull(idxSpec + 1)
                    if (next != null && next.trim().startsWith("(")) {
                        grouped.add(cur to next.trim())
                        idxSpec += 2
                    } else {
                        grouped.add(cur to "")
                        idxSpec += 1
                    }
                }
                val specGlyphs = arrayOf("â†”", "ðŸ“¦", "â›", "ðŸ“¦")
                grouped.mapIndexed { i, (m, s) -> Triple(specGlyphs.getOrElse(i) { "â€¢" }, m, s) }
            }

            specItems.forEach { (glyph, mainText, subText) ->
                val specRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(4), 0, dp(4))
                }
                val iconCircle = TextView(this).apply {
                    text = glyph
                    gravity = Gravity.CENTER
                    textSize = 11f
                    setTextColor(Color.parseColor("#B45309"))
                    setBackgroundResource(R.drawable.bg_price_table_peach_pill)
                    layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                        marginEnd = dp(8)
                    }
                }
                val textCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                textCol.addView(TextView(this).apply {
                    text = mainText
                    setTextColor(Color.parseColor("#1E293B"))
                    textSize = 11.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                })
                if (subText.isNotBlank()) {
                    textCol.addView(TextView(this).apply {
                        text = subText
                        setTextColor(Color.parseColor("#64748B"))
                        textSize = 10.5f
                    })
                }
                specRow.addView(iconCircle)
                specRow.addView(textCol)
                binding.llPriceTableSpecs.addView(specRow)
            }

            val unitWord = pt.cardUnit.ifBlank { "áž”áŸ’ážšáž¢áž”áŸ‹" }
            val stdUomBadge = pt.stdUomDisplay.ifBlank { "PCS" }
            binding.tvPriceTableUnitHeader.text = "ážáž˜áŸ’áž›áŸƒáž€áŸ’áž“áž»áž„1$unitWord"
            val qtyPillSuffix = "$unitWord($stdUomBadge)"

            binding.llPriceTableRows.removeAllViews()
            val tierRows = listOf(
                Triple(pt.tierQty1, pt.uPrice1, pt.totPrice1),
                Triple(pt.tierQty2, pt.uPrice2, pt.totPrice2),
                Triple(pt.tierQty3, pt.uPrice3, pt.totPrice3)
            )
            val copperColor = Color.parseColor("#B45309")
            tierRows.forEachIndexed { idx, (qtyInt, unitP, totP) ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(2), dp(9), dp(2), dp(9))
                }
                val qtyPill = TextView(this).apply {
                    text = "$qtyInt  $qtyPillSuffix"
                    setBackgroundResource(R.drawable.bg_price_table_peach_pill)
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    setTextColor(copperColor)
                    textSize = 12f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                }
                val eqSign = TextView(this).apply {
                    text = "="
                    setTextColor(Color.parseColor("#475569"))
                    textSize = 13f
                    setPadding(dp(8), 0, dp(8), 0)
                }
                val tvT = TextView(this).apply {
                    text = "${moneyFmt.format(totP)} $"
                    setTextColor(copperColor)
                    textSize = 15.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val unitDec = if ((unitP * 1000.0) % 1.0 != 0.0) 4 else 3
                val tvU = TextView(this).apply {
                    text = "(${String.format(Locale.US, "%.${unitDec}f", unitP)} $/$stdUomBadge)"
                    gravity = Gravity.END
                    setTextColor(Color.parseColor("#0F172A"))
                    textSize = 12.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                }
                row.addView(qtyPill)
                row.addView(eqSign)
                row.addView(tvT)
                row.addView(tvU)
                binding.llPriceTableRows.addView(row)
                if (idx < tierRows.lastIndex) {
                    binding.llPriceTableRows.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
                        setBackgroundColor(Color.parseColor("#F1F5F9"))
                    })
                }
            }
            if (pt.notes.isNotBlank()) {
                binding.llPriceTableRows.addView(TextView(this).apply {
                    text = pt.notes
                    setTextColor(Color.parseColor("#64748B"))
                    textSize = 11f
                    setPadding(dp(4), dp(8), dp(4), dp(2))
                })
            }
        } else {
            binding.llPriceTableSectionBar.visibility = View.GONE
            binding.cardPriceTable.visibility = View.GONE
        }
    }

    private fun savePriceTableAsJpg() {
        val card = binding.cardPriceTable
        if (card.visibility != View.VISIBLE || card.width <= 0 || card.height <= 0) {
            Toast.makeText(this, "Price table not ready yet", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            requestLegacyStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }

        val scale = 2
        val pad = 28
        val bmpW = card.width * scale + pad * 2
        val bmpH = card.height * scale + pad * 2
        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        canvas.translate(pad.toFloat(), pad.toFloat())
        canvas.scale(scale.toFloat(), scale.toFloat())
        card.draw(canvas)

        val safeSku = (productSku.ifBlank { "product_$productId" }).replace(Regex("[^A-Za-z0-9._-]"), "_")
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "PriceTable_${safeSku}_$stamp.jpg"

        binding.btnSavePriceJpg.isEnabled = false
        uiScope.launch {
            val savedPath = withContext(Dispatchers.IO) {
                writeJpgToGallery(bitmap, fileName)
            }
            bitmap.recycle()
            binding.btnSavePriceJpg.isEnabled = true
            if (savedPath != null) {
                Toast.makeText(
                    this@ProductDetailActivity,
                    "Saved JPG to Pictures/inFlow Premium",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                Toast.makeText(
                    this@ProductDetailActivity,
                    "Failed to save Price Table JPG",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun writeJpgToGallery(bitmap: Bitmap, fileName: String): String? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/inFlow Premium")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri)?.use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) return null
                } ?: return null
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri.toString()
            } else {
                @Suppress("DEPRECATION")
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    "inFlow Premium"
                )
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, fileName)
                FileOutputStream(file).use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) return null
                }
                MediaScannerConnection.scanFile(this, arrayOf(file.absolutePath), arrayOf("image/jpeg"), null)
                file.absolutePath
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun renderBomTab(d: ProductDetail) {
        if (d.boms.isEmpty()) {
            binding.llSectionTabContent.addView(makeEmptyState("No Combined / Kit components defined for this item."))
            return
        }
        for (b in d.boms) {
            val card = makeCard()
            val col = makeCol(12)
            col.addView(makeBold("${b.sku} â€¢ ${b.name}", "#0F172A", 13f))
            col.addView(makeMuted("Qty: ${numFmt.format(b.quantity)} ${b.uom}  â€¢  Unit Cost: $${String.format(Locale.US, "%.4f", b.unitCost)}", 12f).apply {
                layoutParams = lpWrap(top = 4)
            })
            card.addView(col)
            card.setOnClickListener {
                if (b.componentId > 0) {
                    startActivity(Intent(this, ProductDetailActivity::class.java).putExtra(EXTRA_PRODUCT_ID, b.componentId))
                }
            }
            binding.llSectionTabContent.addView(card)
        }
    }

    private fun renderVendorsTab(d: ProductDetail) {
        if (d.vendors.isEmpty()) {
            binding.llSectionTabContent.addView(makeEmptyState("No linked product vendors found."))
            return
        }
        for (v in d.vendors) {
            val card = makeCard()
            val col = makeCol(12)
            col.addView(makeBold(v.name, "#0F172A", 13.5f))
            val info = buildString {
                if (v.itemCode.isNotBlank()) append("Code: ${v.itemCode}  â€¢  ")
                if (v.phone.isNotBlank()) append("ðŸ“ž ${v.phone}  â€¢  ")
                append("Cost: $${String.format(Locale.US, "%.4f", v.cost)}")
            }
            col.addView(makeMuted(info, 12f).apply { layoutParams = lpWrap(top = 4) })
            card.addView(col)
            binding.llSectionTabContent.addView(card)
        }
    }

    private fun renderOrderHistoryTab(d: ProductDetail, isPo: Boolean) {
        val fullList = if (isPo) d.purchaseHistory else d.orderHistory
        if (fullList.isEmpty()) {
            binding.llSectionTabContent.addView(
                makeEmptyState(if (isPo) "No purchase order history found." else "No sales order history found.")
            )
            return
        }

        val searchBox = EditText(this).apply {
            hint = if (isPo) "Search vendor, phone, or PO #..." else "Search customer, phone, or SO #..."
            isSingleLine = true
            setBackgroundResource(R.drawable.bg_search_box_clean)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setTextColor(ContextCompat.getColor(this@ProductDetailActivity, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(this@ProductDetailActivity, R.color.text_muted))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val tvSummary = TextView(this).apply {
            setTextColor(ContextCompat.getColor(this@ProductDetailActivity, R.color.text_secondary))
            textSize = 11.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val listHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        binding.llSectionTabContent.addView(searchBox)
        binding.llSectionTabContent.addView(tvSummary)
        binding.llSectionTabContent.addView(listHost)

        val primaryColor = ContextCompat.getColor(this, R.color.text_primary)
        val secondaryColor = ContextCompat.getColor(this, R.color.text_secondary)

        fun renderFiltered(queryRaw: String) {
            val q = queryRaw.trim().lowercase(Locale.US)
            val filtered = if (q.isEmpty()) {
                fullList
            } else {
                fullList.filter { o ->
                    o.partyName.lowercase(Locale.US).contains(q) ||
                        o.partyPhone.lowercase(Locale.US).contains(q) ||
                        o.orderNumber.lowercase(Locale.US).contains(q) ||
                        o.status.lowercase(Locale.US).contains(q)
                }
            }
            val sumQty = filtered.sumOf { it.quantity }
            val sumAmt = filtered.sumOf { it.totalAmount }
            tvSummary.text = if (q.isEmpty()) {
                "All ${fullList.size} orders  â€¢  Qty: ${numFmt.format(sumQty)}  â€¢  $${moneyFmt.format(sumAmt)}"
            } else {
                "Showing ${filtered.size} of ${fullList.size} orders  â€¢  Qty: ${numFmt.format(sumQty)}  â€¢  $${moneyFmt.format(sumAmt)}"
            }

            listHost.removeAllViews()
            if (filtered.isEmpty()) {
                listHost.addView(makeEmptyState("No orders match \"$queryRaw\"."))
                return
            }
            for (o in filtered) {
                val card = makeCard()
                val col = makeCol(12)
                val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                top.addView(makeBold("${o.orderNumber}  â€¢  ${o.orderDate}", if (isPo) "#B45309" else "#0A6C62", 13f).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                top.addView(TextView(this).apply {
                    text = o.status
                    setTextColor(secondaryColor)
                    textSize = 11.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                })
                col.addView(top)
                val partyLabel = buildString {
                    append(o.partyName.ifBlank { "â€”" })
                    if (o.partyPhone.isNotBlank()) append("  â€¢  ${o.partyPhone}")
                }
                col.addView(TextView(this).apply {
                    text = partyLabel
                    setTextColor(primaryColor)
                    textSize = 13f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    layoutParams = lpWrap(top = 4)
                })
                col.addView(makeMuted("Qty: ${numFmt.format(o.quantity)} ${o.uom}  â€¢  Total: $${moneyFmt.format(o.totalAmount)}", 12f).apply {
                    layoutParams = lpWrap(top = 4)
                })
                card.addView(col)
                card.setOnClickListener {
                    if (isPo) {
                        startActivity(
                            Intent(this, PurchaseOrderDetailActivity::class.java)
                                .putExtra(PurchaseOrderDetailActivity.EXTRA_PO_ID, o.orderId)
                                .putExtra(PurchaseOrderDetailActivity.EXTRA_PO_NUMBER, o.orderNumber)
                        )
                    } else {
                        startActivity(
                            Intent(this, SalesOrderDetailActivity::class.java)
                                .putExtra(SalesOrderDetailActivity.EXTRA_ORDER_ID, o.orderId)
                        )
                    }
                }
                listHost.addView(card)
            }
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                renderFiltered(s?.toString().orEmpty())
            }
        })

        renderFiltered("")
    }

    private fun renderMovementsTab(d: ProductDetail) {
        if (d.movementHistory.isEmpty()) {
            binding.llSectionTabContent.addView(makeEmptyState("No recent stock movements recorded."))
            return
        }
        for (m in d.movementHistory) {
            val card = makeCard()
            val col = makeCol(12)
            val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            top.addView(makeBold(m.movementType, "#0284C7", 12.5f).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            val sign = if (m.quantity >= 0) "+" else ""
            top.addView(makeBold("$sign${numFmt.format(m.quantity)} ${d.uom}", if (m.quantity >= 0) "#059669" else "#DC2626", 13f))
            col.addView(top)
            val route = listOfNotNull(
                m.fromLocation.takeIf { it.isNotBlank() },
                m.toLocation.takeIf { it.isNotBlank() }
            ).joinToString(" â†’ ")
            col.addView(makeMuted("${m.createdAt}  ${if (route.isNotBlank()) "â€¢ $route" else ""}  ${m.referenceNumber}".trim(), 11.5f).apply {
                layoutParams = lpWrap(top = 4)
            })
            card.addView(col)
            binding.llSectionTabContent.addView(card)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun lpWrap(top: Int = 0) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }
    private fun makeCard() = MaterialCardView(this).apply {
        setCardBackgroundColor(ContextCompat.getColor(this@ProductDetailActivity, R.color.surface_card))
        radius = dp(14).toFloat()
        cardElevation = dp(1).toFloat()
        strokeColor = ContextCompat.getColor(this@ProductDetailActivity, R.color.surface_stroke)
        strokeWidth = dp(1)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) }
    }
    private fun makeCol(padDp: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(padDp), dp(padDp), dp(padDp), dp(padDp))
    }
    private fun makeBold(txt: String, hex: String, sp: Float) = TextView(this).apply {
        text = txt
        setTextColor(Color.parseColor(hex))
        textSize = sp
        setTypeface(null, android.graphics.Typeface.BOLD)
    }
    private fun makeMuted(txt: String, sp: Float) = TextView(this).apply {
        text = txt
        setTextColor(ContextCompat.getColor(this@ProductDetailActivity, R.color.text_secondary))
        textSize = sp
    }
    private fun makeEmptyState(msg: String) = TextView(this).apply {
        text = msg
        gravity = Gravity.CENTER
        setTextColor(ContextCompat.getColor(this@ProductDetailActivity, R.color.text_secondary))
        textSize = 13f
        setPadding(dp(16), dp(24), dp(16), dp(24))
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

    companion object {
        const val EXTRA_PRODUCT_ID = "extra_product_id"
        const val EXTRA_PRODUCT_SKU = "extra_product_sku"
        const val EXTRA_PRODUCT_NAME = "extra_product_name"

        private const val TAB_OVERVIEW = "overview"
        private const val TAB_KIT = "kit"
        private const val TAB_VENDORS = "vendors"
        private const val TAB_ORDERS = "orders"
        private const val TAB_PURCHASES = "purchases"
        private const val TAB_MOVEMENTS = "movements"
    }
}

/**
 * inFlow Inventory MDI Top Window Tabs & Multi-Document Workspace System
 *
 * Rules matching inFlow Inventory Desktop Edition:
 * 1. "tab won't be created if stay in same category only create when step to others":
 *    - Example: Inside Product, navigating between products or product tabs stays in current tab.
 *    - Stepping to others: In Product -> Order History, double-clicking a Sales Order or Purchase Order
 *      steps to another category (product -> sales / purchase), so it CREATES A NEW TAB!
 * 2. "If I add new tab it will go to home page":
 *    - Clicking '+' creates a new tab with Homepage ('/').
 * 3. "if I select category below it will transform tab to that not create new tab":
 *    - When on Homepage (or on a newly created Homepage tab), selecting any category/workflow node below
 *      TRANSFORMS that Homepage tab into that category. It does NOT create a new tab!
 * 4. Switching tabs is 0ms instantaneous: scroll positions, form data, sub-tabs, and filters remain 100% intact.
 */

(function () {
    const STORAGE_KEY = 'inflow_mdi_tabs_v5';
    const ACTIVE_TAB_KEY = 'inflow_mdi_active_tab_v5';

    const isHostShell = (window.self === window.top);

    function getCleanPath(url) {
        if (!url) return '/';
        try {
            if (url.startsWith('http://') || url.startsWith('https://')) {
                return new URL(url).pathname;
            }
        } catch (e) { }
        return url.split('?')[0].split('#')[0];
    }

    function getReportKey(url) {
        if (!url) return null;
        try {
            const clean = getCleanPath(url).toLowerCase();
            const viewMatch = clean.match(/\/reports\/view\/([^\/?#]+)/);
            if (viewMatch) return viewMatch[1];
            if (clean.includes('/reports/valuation')) return 'inventory-valuation';
            if (clean.includes('/reports/sales')) return 'sales-order-profit';
            if (clean.includes('/reports/movement-log')) return 'movement-log';
            const branchMatch = clean.match(/\/branches\/(\d+)\/reports/);
            if (branchMatch) return `branch-${branchMatch[1]}-reports`;
            if (clean.match(/\/reports(\/center|\/hub|\/list)?\/?$/)) return 'reports-hub';
            if (clean.includes('/reports')) return clean.replace(/[^a-z0-9_-]/g, '_');
        } catch (e) { }
        return null;
    }

    function getSalesOrderKey(url) {
        if (!url) return null;
        try {
            const clean = getCleanPath(url).toLowerCase();
            const full = (url || '').toLowerCase();

            // 1. New sales order
            if (clean.includes('/sales/new') || clean.includes('/sales/create') || clean.includes('/orders/new') || clean.includes('/order/new')) {
                return 'so-new';
            }

            // 2. Customers directory
            if (clean.includes('/customers') || clean.includes('/contacts/customers')) {
                return 'so-customers';
            }

            if (clean.includes('/sales') || clean.includes('/orders')) {
                let urlObj = null;
                try {
                    urlObj = new URL(url, window.location.origin);
                } catch(e) {}

                const customerId = urlObj ? urlObj.searchParams.get('customer_id') : null;
                const searchParam = urlObj ? (urlObj.searchParams.get('search') || urlObj.searchParams.get('q')) : null;
                const statusParam = (urlObj ? (urlObj.searchParams.get('status_filter') || urlObj.searchParams.get('status')) : '') || '';
                const st = statusParam.toLowerCase();

                // Specific customer search / history
                if (customerId) {
                    return `so-cust-${customerId}`;
                }
                if (searchParam && searchParam.trim()) {
                    return `so-search-${encodeURIComponent(searchParam.trim().toLowerCase())}`;
                }

                // Dedicated view categories (Open Invoice vs Paid Invoice vs Sale Order)
                if (st === 'paid' || full.includes('status=paid') || full.includes('status_filter=paid')) {
                    return 'so-paid';
                }
                if (st === 'open' || full.includes('status=open') || full.includes('status_filter=open')) {
                    return 'so-open';
                }
                if (st === 'cancelled' || full.includes('status=cancelled') || full.includes('status_filter=cancelled')) {
                    return 'so-cancelled';
                }
                if (st === 'all' || full.includes('status=all') || full.includes('status_filter=all')) {
                    return 'so-all';
                }

                return 'so-all';
            }
        } catch (e) { }
        return null;
    }

    // Module Type Detection & Icon Definitions
    function detectTypeFromUrl(url) {
        if (!url) return 'home';
        const clean = getCleanPath(url).toLowerCase();
        const full = (url || '').toLowerCase();
        if (clean === '/' || clean === '') return 'home';
        if (clean.includes('/dashboard') || clean.includes('/workspace')) return 'dashboard';
        if (clean.includes('/reports')) return 'reports';
        if (clean.includes('/expenses')) return 'expenses';
        if (clean.includes('/sales/new') || clean.includes('/sales/create') || clean.includes('/orders/new') || clean.includes('/order/new')) return 'sales_new';
        if (clean.includes('/sales') || clean.includes('/customers') || clean.includes('/contacts/customers') || (clean.includes('/branches/') && clean.includes('/orders'))) {
            if (full.includes('status=paid') || full.includes('status_filter=paid')) return 'sales_paid';
            if (full.includes('status=open') || full.includes('status_filter=open')) return 'sales_open';
            if (full.includes('status=all') || full.includes('status_filter=all')) return 'sales_all';
            return 'sales_all';
        }
        if (clean.includes('/purchase') || clean.includes('/vendors') || clean.includes('/contacts/vendors')) return 'purchase';
        if (clean.includes('/transfers')) return 'transfer';
        if (clean.includes('/adjustments')) return 'adjustment';
        if (clean.includes('/product') || clean.includes('/inventory') || clean.includes('/locations')) return 'product';
        if (clean.includes('/settings') || clean.includes('/migration') || clean.includes('/data')) return 'settings';
        return 'default';
    }

    function getTabIconSvg(type, title = '') {
        const titleLower = (title || '').toLowerCase();
        const isDashboardOrUntyped = (!type || type === 'default' || type === 'dashboard' || type === 'store');
        
        // Store Dashboard (Main Store Dashboard / Branch Dashboard) -> Green storefront icon
        if (type === 'dashboard' || type === 'store' || (isDashboardOrUntyped && (titleLower.includes('dashboard') || titleLower.includes('main store') || titleLower.includes('branch')))) {
            return `<span class="inflow-tab-icon icon-dashboard" title="Store Dashboard">
                <svg width="15" height="15" viewBox="0 0 24 24" fill="#10B981">
                    <path d="M4 4h16l1.2 5.5H2.8L4 4z"/>
                    <path d="M3.5 10.5a3 3 0 0 0 5.5 1.5 3 3 0 0 0 6 0 3 3 0 0 0 5.5-1.5v9a1.5 1.5 0 0 1-1.5 1.5h-14A1.5 1.5 0 0 1 3.5 19.5v-9z"/>
                    <rect x="9.5" y="14" width="5" height="7" rx="0.5" fill="#FFFFFF"/>
                </svg>
            </span>`;
        }

        // Homepage -> Blue home icon
        if (type === 'home' || titleLower.includes('homepage') || titleLower.includes('home')) {
            return `<span class="inflow-tab-icon icon-home" title="Homepage">
                <svg width="15" height="15" viewBox="0 0 24 24" fill="#2563EB">
                    <path d="M12 2.5L2 11h3v10a1 1 0 0 0 1 1h5v-6h2v6h5a1 1 0 0 0 1-1V11h3L12 2.5z"/>
                </svg>
            </span>`;
        }

        // Purchase -> Green shopping cart icon (matching user screenshot)
        if (type === 'purchase' || type === 'purchase_new' || titleLower.includes('purchase')) {
            return `<span class="inflow-tab-icon icon-purchase" title="Purchase Order">
                <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="#10B981" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
                    <circle cx="9" cy="20" r="1.5" fill="#10B981"/>
                    <circle cx="18" cy="20" r="1.5" fill="#10B981"/>
                    <path d="M1 1h4l2.6 12a1.5 1.5 0 0 0 1.5 1.2h9.7a1.5 1.5 0 0 0 1.5-1.2L22 6H5.5" stroke="#10B981" fill="#10B981" fill-opacity="0.15"/>
                </svg>
            </span>`;
        }

        // Sales -> Blue document icon with lines (matching user screenshot)
        if (type.startsWith('sales') || titleLower.includes('sales') || titleLower.includes('sale') || titleLower.includes('invoice')) {
            return `<span class="inflow-tab-icon icon-sales" title="Sales Order">
                <svg width="15" height="15" viewBox="0 0 24 24" fill="none">
                    <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8l-6-6z" fill="#2563EB"/>
                    <path d="M14 2v6h6" fill="#93C5FD"/>
                    <line x1="8" y1="12" x2="16" y2="12" stroke="#FFFFFF" stroke-width="1.8" stroke-linecap="round"/>
                    <line x1="8" y1="16" x2="13" y2="16" stroke="#FFFFFF" stroke-width="1.8" stroke-linecap="round"/>
                </svg>
            </span>`;
        }

        // Stock Transfer -> Teal exchange arrows
        if (type === 'transfer' || titleLower.includes('transfer')) {
            return `<span class="inflow-tab-icon icon-transfer" title="Stock Transfer">
                <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="#0D9488" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
                    <polyline points="17 1 21 5 17 9"></polyline>
                    <path d="M3 5h18"></path>
                    <polyline points="7 23 3 19 7 15"></polyline>
                    <path d="M21 19H3"></path>
                </svg>
            </span>`;
        }

        // Stock Adjustment -> Orange sliders
        if (type === 'adjustment' || titleLower.includes('adjustment')) {
            return `<span class="inflow-tab-icon icon-adjustment" title="Stock Adjustment">
                <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="#EA580C" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
                    <line x1="4" y1="21" x2="4" y2="14"></line>
                    <line x1="4" y1="10" x2="4" y2="3"></line>
                    <line x1="12" y1="21" x2="12" y2="12"></line>
                    <line x1="12" y1="8" x2="12" y2="3"></line>
                    <line x1="20" y1="21" x2="20" y2="16"></line>
                    <line x1="20" y1="12" x2="20" y2="3"></line>
                    <circle cx="4" cy="12" r="2" fill="#EA580C"></circle>
                    <circle cx="12" cy="10" r="2" fill="#EA580C"></circle>
                    <circle cx="20" cy="14" r="2" fill="#EA580C"></circle>
                </svg>
            </span>`;
        }

        switch (type) {
            case 'expenses':
                return `<span class="inflow-tab-icon icon-expenses" title="Monthly Expenses & Cash Flow">
                    <svg width="15" height="15" viewBox="0 0 24 24" fill="none">
                        <rect x="2" y="5" width="20" height="14" rx="3" fill="#CCFBF1" stroke="#0D9488" stroke-width="1.8"/>
                        <path d="M16 12h4" stroke="#0D9488" stroke-width="2" stroke-linecap="round"/>
                        <circle cx="17.5" cy="12" r="1" fill="#0D9488"/>
                    </svg>
                </span>`;
            case 'product':
                return `<span class="inflow-tab-icon icon-product" title="Product / Inventory">
                    <svg width="15" height="15" viewBox="0 0 24 24" fill="none">
                        <path d="M12 2L2 7l10 5 10-5-10-5z" fill="#FDBA74" stroke="#EA580C" stroke-width="1.5"/>
                        <path d="M2 17l10 5V12L2 7v10z" fill="#FB923C" stroke="#EA580C" stroke-width="1.5"/>
                        <path d="M22 17l-10 5V12l10-5v10z" fill="#F97316" stroke="#EA580C" stroke-width="1.5"/>
                    </svg>
                </span>`;
            case 'reports':
                return `<span class="inflow-tab-icon icon-reports" title="Reports">
                    <svg width="15" height="15" viewBox="0 0 24 24" fill="none">
                        <path d="M4 3h12l4 4v14H4V3z" fill="#EEF2FF" stroke="#4338CA" stroke-width="1.5"/>
                        <path d="M8 17v-4M12 17v-8M16 17v-2" stroke="#4338CA" stroke-width="2" stroke-linecap="round"/>
                    </svg>
                </span>`;
            case 'settings':
                return `<span class="inflow-tab-icon icon-settings" title="Settings">
                    <svg width="15" height="15" viewBox="0 0 24 24" fill="#64748B">
                        <path d="M12 15a3 3 0 100-6 3 3 0 000 6z"/>
                        <path fill-rule="evenodd" d="M10.3 2.3c.4-.2.9-.3 1.4-.3s1 .1 1.4.3l.6 1.4c.5.2 1 .4 1.4.8l1.4-.5c.8-.3 1.7 0 2.2.7l1 1.7c.4.7.3 1.6-.2 2.2l-1.1 1c.1.5.2 1 .2 1.5s-.1 1-.2 1.5l1.1 1c.5.6.6 1.5.2 2.2l-1 1.7c-.5.7-1.4 1-2.2.7l-1.4-.5c-.4.4-.9.6-1.4.8l-.6 1.4c-.4.8-1.2 1.3-2.1 1.3s-1.7-.5-2.1-1.3l-.6-1.4c-.5-.2-1-.4-1.4-.8l-1.4.5c-.8.3-1.7 0-2.2-.7l-1-1.7c-.4-.7-.3-1.6.2-2.2l1.1-1c-.1-.5-.2-1-.2-1.5s.1-1 .2-1.5l-1.1-1c-.5-.6-.6-1.5-.2-2.2l1-1.7c.5-.7 1.4-1 2.2-.7l1.4.5c.4-.4.9-.6 1.4-.8l.6-1.4z" clip-rule="evenodd"/>
                    </svg>
                </span>`;
            case 'home':
            default:
                return `<span class="inflow-tab-icon icon-home" title="Homepage">
                    <svg width="15" height="15" viewBox="0 0 24 24" fill="#2563EB">
                        <path d="M12 2.5L2 11h3v10a1 1 0 0 0 1 1h5v-6h2v6h5a1 1 0 0 0 1-1V11h3L12 2.5z"/>
                    </svg>
                </span>`;
        }
    }

    function appendEmbedParam(url) {
        if (!url) return '/?embed=1';
        if (url.includes('embed=1')) return url;
        const sep = url.includes('?') ? '&' : '?';
        return url + sep + 'embed=1';
    }

    function getUkFlagSvg(w = 19, h = 13) {
        return `<svg width="${w}" height="${h}" viewBox="0 0 60 40" style="border-radius: 2px; overflow: hidden; box-shadow: 0 0 1px rgba(0,0,0,0.4); vertical-align: middle; flex-shrink: 0;" aria-label="UK Flag">
            <rect width="60" height="40" fill="#012169"/>
            <path stroke="#FFFFFF" stroke-width="7" d="M0 0 L60 40 M60 0 L0 40"/>
            <path stroke="#C8102E" stroke-width="4" d="M0 0 L60 40 M60 0 L0 40"/>
            <path fill="#FFFFFF" d="M25 0h10v40H25z M0 15h60v10H0z"/>
            <path fill="#C8102E" d="M27 0h6v40H27z M0 17h60v6H0z"/>
        </svg>`;
    }

    function getKhmerFlagSvg(w = 19, h = 13) {
        return `<svg width="${w}" height="${h}" viewBox="0 0 60 40" style="border-radius: 2px; overflow: hidden; box-shadow: 0 0 1px rgba(0,0,0,0.4); vertical-align: middle; flex-shrink: 0;" aria-label="Khmer Flag">
            <rect width="60" height="10" fill="#032EA6"/>
            <rect y="10" width="60" height="20" fill="#ED1B24"/>
            <rect y="30" width="60" height="10" fill="#032EA6"/>
            <g fill="#FFFFFF">
                <rect x="17" y="26.5" width="26" height="2" rx="0.3"/>
                <rect x="19" y="24.5" width="22" height="2"/>
                <rect x="21" y="22.5" width="18" height="2"/>
                <path d="M28.5 13.5 L31.5 13.5 L32 18 L32.5 22.5 L27.5 22.5 L28 18 Z"/>
                <polygon points="30,11 28,13.5 32,13.5"/>
                <path d="M23.5 16 L26.5 16 L27 19.5 L27.5 22.5 L22.5 22.5 L23 19.5 Z"/>
                <polygon points="25,13.5 23,16 27,16"/>
                <path d="M33.5 16 L36.5 16 L37 19.5 L37.5 22.5 L32.5 22.5 L33 19.5 Z"/>
                <polygon points="35,13.5 33,16 37,16"/>
                <polygon points="20,19.5 19,22.5 21.5,22.5"/>
                <polygon points="40,19.5 38.5,22.5 41,22.5"/>
            </g>
        </svg>`;
    }

    // Expose flag SVGs globally for sidebar widgets
    window.getUkFlagSvg = getUkFlagSvg;
    window.getKhmerFlagSvg = getKhmerFlagSvg;

    function getCircularFlagSvg(lang = 'en', size = 26) {
        if (lang === 'km') {
            return `<svg width="${size}" height="${size}" viewBox="0 0 60 40" preserveAspectRatio="xMidYMid slice" style="width: 100%; height: 100%; border-radius: 50%; display: block;" aria-label="Khmer Flag">
                <rect width="60" height="10" fill="#032EA6"/>
                <rect y="10" width="60" height="20" fill="#ED1B24"/>
                <rect y="30" width="60" height="10" fill="#032EA6"/>
                <g fill="#FFFFFF">
                    <rect x="17" y="26.5" width="26" height="2" rx="0.3"/>
                    <rect x="19" y="24.5" width="22" height="2"/>
                    <rect x="21" y="22.5" width="18" height="2"/>
                    <path d="M28.5 13.5 L31.5 13.5 L32 18 L32.5 22.5 L27.5 22.5 L28 18 Z"/>
                    <polygon points="30,11 28,13.5 32,13.5"/>
                    <path d="M23.5 16 L26.5 16 L27 19.5 L27.5 22.5 L22.5 22.5 L23 19.5 Z"/>
                    <polygon points="25,13.5 23,16 27,16"/>
                    <path d="M33.5 16 L36.5 16 L37 19.5 L37.5 22.5 L32.5 22.5 L33 19.5 Z"/>
                    <polygon points="35,13.5 33,16 37,16"/>
                    <polygon points="20,19.5 19,22.5 21.5,22.5"/>
                    <polygon points="40,19.5 38.5,22.5 41,22.5"/>
                </g>
            </svg>`;
        } else {
            return `<svg width="${size}" height="${size}" viewBox="0 0 60 40" preserveAspectRatio="xMidYMid slice" style="width: 100%; height: 100%; border-radius: 50%; display: block;" aria-label="UK Flag">
                <rect width="60" height="40" fill="#012169"/>
                <path stroke="#FFFFFF" stroke-width="7" d="M0 0 L60 40 M60 0 L0 40"/>
                <path stroke="#C8102E" stroke-width="4" d="M0 0 L60 40 M60 0 L0 40"/>
                <path fill="#FFFFFF" d="M25 0h10v40H25z M0 15h60v10H0z"/>
                <path fill="#C8102E" d="M27 0h6v40H27z M0 17h60v6H0z"/>
            </svg>`;
        }
    }
    window.getCircularFlagSvg = getCircularFlagSvg;

    /* ==========================================================================
       HOST SHELL MANAGER (Runs in the top browser window)
       ========================================================================== */
    if (isHostShell) {
        document.body.classList.add('inflow-mdi-host');
        document.documentElement.classList.add('is-shell-host');
        document.body.classList.remove('sales-order-body-fullscreen');

        // Clean up direct content in host shell so no duplicate elements or split view exist
        const directContent = document.getElementById('inflowDirectContent');
        if (directContent) {
            directContent.style.display = 'none';
            directContent.innerHTML = '';
        }

        const MdiShell = {
            tabs: [],
            activeTabId: null,

            init: function () {
                const storeCtx = window.INFLOW_STORE_CONTEXT || {};
                const currentStoreId = (storeCtx.is_branch_mode && storeCtx.current_branch)
                    ? String(storeCtx.current_branch.id)
                    : '0';
                const savedStoreId = localStorage.getItem('inflow_active_store_id');
                if (savedStoreId !== null && savedStoreId !== currentStoreId) {
                    // Store context switched! Clear stale tabs from storage to avoid loading wrong store iframe
                    localStorage.removeItem(STORAGE_KEY);
                    localStorage.removeItem(ACTIVE_TAB_KEY);
                }
                localStorage.setItem('inflow_active_store_id', currentStoreId);

                this.loadTabsFromStorage();

                const currentPath = window.location.pathname + window.location.search;
                const cleanCurrent = currentPath.replace(/[?&]embed=1/, '');

                if (this.tabs.length === 0) {
                    const isBranchMode = !!storeCtx.is_branch_mode;
                    const currentBranch = storeCtx.current_branch;

                    if (isBranchMode && currentBranch) {
                        const bCode = currentBranch.code || 'STM';
                        const homeUrl = `/branches/${currentBranch.id}/workspace`;
                        this.tabs = [
                            { id: 'tab-branch-home-' + Date.now(), type: 'dashboard', title: `${bCode} Workspace`, label: `${bCode} Workspace`, url: homeUrl }
                        ];
                        this.activeTabId = this.tabs[0].id;
                    } else if (cleanCurrent !== '/' && cleanCurrent !== '' && !cleanCurrent.startsWith('/login')) {
                        const type = detectTypeFromUrl(cleanCurrent);
                        const title = this.guessTitle(cleanCurrent, type);
                        this.tabs = [
                            { id: 'tab-init-' + Date.now(), type: type, title: title, label: title, url: cleanCurrent }
                        ];
                        this.activeTabId = this.tabs[0].id;
                    } else {
                        // Default tab: Homepage / Main Store Dashboard
                        this.tabs = [
                            { id: 'tab-home-' + Date.now(), type: 'dashboard', title: 'Main Store Dashboard', label: 'Main Store Dashboard', url: '/dashboard' }
                        ];
                        this.activeTabId = this.tabs[0].id;
                    }
                } else {
                    if (cleanCurrent !== '/' && cleanCurrent !== '' && !cleanCurrent.startsWith('/login')) {
                        let existing = this.tabs.find(t => {
                            const tu = (t.url || '').replace(/[?&]embed=1/, '');
                            return tu === cleanCurrent;
                        });
                        if (existing) {
                            this.activeTabId = existing.id;
                        } else {
                            const type = detectTypeFromUrl(cleanCurrent);
                            const title = this.guessTitle(cleanCurrent, type);
                            const newTab = { id: 'tab-init-' + Date.now(), type: type, title: title, label: title, url: cleanCurrent };
                            this.tabs.push(newTab);
                            this.activeTabId = newTab.id;
                        }
                    } else if (!this.activeTabId || !this.tabs.find(t => t.id === this.activeTabId)) {
                        this.activeTabId = this.tabs[0].id;
                    }
                }

                this.renderTabBar();
                this.mountAllViewports();
                this.switchTab(this.activeTabId);
                this.bindGlobalEvents();
                this.updateLangUi(this.getLanguage());
            },

            guessTitle: function (url, type) {
                if (url.includes('/workspace')) {
                    const storeCtx = window.INFLOW_STORE_CONTEXT || {};
                    const bCode = (storeCtx.current_branch && storeCtx.current_branch.code) ? storeCtx.current_branch.code : '';
                    return bCode ? `${bCode} Workspace` : 'Branch Workspace';
                }
                if (type === 'sales' || type === 'sales_all' || type === 'sales_open' || type === 'sales_paid' || type === 'sales_new') {
                    if (url.includes('/sales/new') || url.includes('/sales/create') || url.includes('/orders/new') || type === 'sales_new') return 'New Sales Order';
                    if (url.includes('/customers') || url.includes('/contacts/customers')) return 'Customer List';

                    const full = (url || '').toLowerCase();
                    let urlObj = null;
                    try { urlObj = new URL(url, window.location.origin); } catch(e) {}
                    const customerId = urlObj ? urlObj.searchParams.get('customer_id') : null;
                    const searchParam = urlObj ? (urlObj.searchParams.get('search') || urlObj.searchParams.get('q')) : null;
                    const statusParam = (urlObj ? (urlObj.searchParams.get('status_filter') || urlObj.searchParams.get('status')) : '') || '';
                    const st = statusParam.toLowerCase();

                    if (customerId) return `Customer Sales #${customerId}`;
                    if (searchParam && searchParam.trim()) return `Sales: ${searchParam.trim()}`;

                    if (st === 'paid' || full.includes('status=paid') || full.includes('status_filter=paid')) return 'Paid Invoice';
                    if (st === 'open' || full.includes('status=open') || full.includes('status_filter=open')) return 'Open Invoice';
                    if (st === 'cancelled' || full.includes('status=cancelled') || full.includes('status_filter=cancelled')) return 'Cancelled Invoice';
                    if (st === 'all' || full.includes('status=all') || full.includes('status_filter=all') || full.includes('/sales')) return 'Sale Order';
                    return 'Sale Order';
                }
                if (type === 'purchase') {
                    if (url.includes('/create') || url.includes('/new')) return 'Purchase Order';
                    if (url.includes('/vendors')) return 'Vendor List';
                    return 'Purchase Order';
                }
                if (type === 'transfer' || url.includes('/transfers')) {
                    if (url.includes('/transfers/new')) return 'New Stock Transfer';
                    return 'Stock Transfers';
                }
                if (type === 'adjustment' || url.includes('/adjustments')) {
                    if (url.includes('/adjustments/new')) return 'New Stock Adjustment';
                    return 'Stock Adjustments';
                }
                if (type === 'product') {
                    if (url.includes('/merge-duplicates')) return 'Merge Duplicates';
                    if (url.includes('/price-list')) return 'Price List';
                    if (url.includes('/catalog-view')) return 'Product Catalog';
                    if (url.includes('/new')) return 'New Product';
                    return 'Product';
                }
                if (type === 'reports') {
                    if (url.includes('/view/')) {
                        try {
                            const repKey = url.split('/view/')[1].split('?')[0].split('/')[0];
                            if (repKey) {
                                return repKey.split('-').map(w => w.charAt(0).toUpperCase() + w.slice(1)).join(' ');
                            }
                        } catch (e) { }
                    }
                    if (url.includes('/list') || url.includes('/reports')) return 'Reports List';
                    return 'Reports';
                }
                if (type === 'expenses') return 'Monthly Expenses';
                if (url.includes('/data/import')) return 'Import Data';
                if (url.includes('/data/export')) return 'Export Data';
                if (type === 'settings') {
                    if (url.includes('tab=tabPricing') || url.includes('/pricing')) return 'Pricing & Currency';
                    if (url.includes('tab=tabInvoice')) return 'Invoice Customization';
                    if (url.includes('tab=tabUsers')) return 'Users & Permissions';
                    if (url.includes('tab=tabBackup')) return 'Backup & Restore';
                    if (url.includes('tab=tabDecimals')) return 'Decimal Precision';
                    return 'Settings';
                }
                return 'Homepage';
            },

            loadTabsFromStorage: function () {
                try {
                    const raw = localStorage.getItem(STORAGE_KEY);
                    if (raw) {
                        const parsed = JSON.parse(raw);
                        if (Array.isArray(parsed) && parsed.length > 0) {
                            this.tabs = parsed.map(t => {
                                const clean = (t.url || '').replace(/[?&]embed=1/, '');
                                if (!clean || clean === '/' || clean.includes('/login') || clean.includes('/logout') || (t.title && (t.title.toLowerCase().includes('sign in') || t.title.toLowerCase().includes('sign out') || t.title.toLowerCase().includes('session expired')))) {
                                    return null;
                                }
                                return t;
                            }).filter(t => t && t.url && !t.url.includes('/login') && !t.url.includes('/logout'));
                        }
                    }
                    if (!this.tabs || this.tabs.length === 0) {
                        this.tabs = [{
                            id: 'tab_home_default',
                            url: '/dashboard',
                            title: 'Main Store Dashboard',
                            label: 'Main Store Dashboard',
                            origTitleEn: 'Main Store Dashboard',
                            type: 'dashboard',
                            closable: false
                        }];
                        this.activeTabId = 'tab_home_default';
                    } else {
                        const savedActive = localStorage.getItem(ACTIVE_TAB_KEY);
                        this.activeTabId = this.tabs.some(t => t.id === savedActive) ? savedActive : this.tabs[0].id;
                    }
                } catch (e) {
                    console.warn('Could not read saved tabs:', e);
                }
            },

            saveTabsToStorage: function () {
                try {
                    const safeTabs = (this.tabs || []).filter(t => t && t.url && !t.url.includes('/login') && !t.url.includes('/logout'));
                    localStorage.setItem(STORAGE_KEY, JSON.stringify(safeTabs));
                    if (this.activeTabId) {
                        localStorage.setItem(ACTIVE_TAB_KEY, this.activeTabId);
                    }
                } catch (e) {
                    console.warn('Could not save tabs:', e);
                }
            },

            renderTabBar: function () {
                const container = document.getElementById('inflowTopTabBar');
                if (!container) return;

                let html = `
                    <div class="inflow-bar-left">
                        <div class="inflow-nav-buttons">
                            <button type="button" class="inflow-nav-btn" id="inflowNavBackBtn" title="Back" onclick="window.inflowMdi.back(event)">
                                <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                                    <polyline points="15 18 9 12 15 6"></polyline>
                                </svg>
                            </button>
                            <button type="button" class="inflow-nav-btn" id="inflowNavForwardBtn" title="Forward" onclick="window.inflowMdi.forward(event)">
                                <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                                    <polyline points="9 18 15 12 9 6"></polyline>
                                </svg>
                            </button>
                        </div>
                    </div>
                    <div class="inflow-tabs-scroll-area" id="inflowTabsTrack">
                `;

                const currentLangForTabs = this.getLanguage ? this.getLanguage() : (localStorage.getItem('inflow_app_lang') || 'en');
                this.tabs.forEach(tab => {
                    const isActive = (tab.id === this.activeTabId);
                    const activeClass = isActive ? 'active' : '';
                    const rawTitle = tab.origTitleEn || tab.label || tab.title || '';
                    if (!tab.origTitleEn) tab.origTitleEn = rawTitle;
                    const isStore = (tab.type === 'dashboard' || tab.type === 'store' || ((!tab.type || tab.type === 'default') && rawTitle && (rawTitle.includes('Dashboard') || rawTitle.includes('Main Store') || rawTitle.includes('Workspace'))));
                    const effectiveType = isStore ? 'dashboard' : (tab.type || 'default');
                    const typeClass = `tab-${effectiveType}`;
                    const displayTitle = (currentLangForTabs === 'km') ? this.translateTabTitle(rawTitle, 'km') : rawTitle;

                    html += `
                        <div class="inflow-tab-item ${typeClass} ${activeClass}" 
                             id="tab-item-${tab.id}"
                             onclick="window.inflowMdi.switchTab('${tab.id}')" 
                             title="${displayTitle}">
                            ${getTabIconSvg(effectiveType, rawTitle)}
                            <span class="inflow-tab-label" id="tab-label-${tab.id}">${displayTitle}</span>
                            <button type="button" class="inflow-tab-close" 
                                    onclick="window.inflowMdi.closeTab('${tab.id}', event)" title="Close tab">✕</button>
                        </div>
                    `;
                });

                html += `
                        <div class="inflow-tab-add-wrapper">
                            <button type="button" class="inflow-tab-add-btn" id="inflowTabAddBtn" onclick="window.addNewHomepageTab(event)" title="New Tab (Homepage)">+</button>
                        </div>
                    </div>
                    <div class="inflow-bar-right">
                        <button type="button" class="inflow-clear-tabs-btn" id="inflowClearTabsBtn" onclick="window.inflowMdi.clearAllTabs(event)" title="Clear all tabs and keep Dashboard">
                            <span class="inflow-clear-tabs-icon">✕</span>
                            <span>Clear All</span>
                        </button>
                    </div>
                `;

                // Sync Sidebar Store, Language, and User Widgets (Moved from Top Right)
                try {
                    const storeCtx = window.INFLOW_STORE_CONTEXT || {};
                    const isBranchMode = !!storeCtx.is_branch_mode;
                    const currentBranch = storeCtx.current_branch || null;
                    const storeCode = (isBranchMode && currentBranch) ? (currentBranch.code || 'STM') : 'HQ';
                    const storeIcon = isBranchMode ? '🏪' : '🏢';
                    const storeClass = isBranchMode ? 'store-pill-branch' : 'store-pill-main';
                    const storeTooltip = isBranchMode && currentBranch 
                        ? `${currentBranch.name} (${storeCode}) - Click to Switch Store` 
                        : 'Main Store (HQ Enterprise) - Click to Switch Store';

                    const sStoreCircleBtn = document.getElementById('sidebarStoreCircleBtn');
                    const sStorePill = document.getElementById('sidebarStorePill');
                    const sStoreCode = document.getElementById('sidebarStoreCode');
                    const sStoreIcon = document.getElementById('sidebarStoreIcon');
                    if (sStoreCircleBtn) {
                        sStoreCircleBtn.className = `inflow-sidebar-circle-btn ${isBranchMode ? 'circle-btn-branch' : 'circle-btn-store'}`;
                        sStoreCircleBtn.title = storeTooltip;
                    }
                    if (sStorePill) {
                        sStorePill.className = `inflow-store-pill ${storeClass}`;
                        sStorePill.title = storeTooltip;
                    }
                    if (sStoreCode) sStoreCode.textContent = storeCode;
                    if (sStoreIcon) sStoreIcon.textContent = storeIcon;

                    const curLang = this.getLanguage ? this.getLanguage() : (localStorage.getItem('inflow_app_lang') || 'en');
                    this.updateLangUi(curLang);
                } catch (e) {
                    console.warn('Error syncing sidebar widgets:', e);
                }

                container.innerHTML = html;
            },

            mountAllViewports: function () {
                const workspace = document.getElementById('inflowTabWorkspace');
                if (!workspace) return;

                this.tabs.forEach(tab => {
                    let viewport = document.getElementById(`viewport-${tab.id}`);
                    if (!viewport) {
                        viewport = this.createViewportElement(tab);
                        workspace.appendChild(viewport);
                    }
                });
            },

            /**
             * Shared helper: updates a tab's type, English title, translated label, icon, and accent bar cleanly.
             */
            _applyTabMetaDom: function (tab, detectedType, englishTitle) {
                if (!tab) return;
                const finalType = (detectedType && detectedType !== 'default') ? detectedType : (tab.type || 'default');
                tab.type = finalType;

                if (englishTitle && String(englishTitle).trim()) {
                    const cleanEn = String(englishTitle).trim();
                    tab.origTitleEn = cleanEn;
                    const curLang = this.getLanguage ? this.getLanguage() : (localStorage.getItem('inflow_app_lang') || 'en');
                    const displayTitle = (curLang === 'km') ? this.translateTabTitle(cleanEn, 'km') : cleanEn;
                    tab.title = displayTitle;
                    tab.label = displayTitle;
                }

                const isActive = (this.activeTabId === tab.id);
                const tabElem = document.getElementById(`tab-item-${tab.id}`);
                if (tabElem) {
                    const shownTitle = tab.label || tab.title || '';
                    const rawEn = tab.origTitleEn || shownTitle;
                    tabElem.className = `inflow-tab-item tab-${finalType} ${isActive ? 'active' : ''}`.trim();
                    tabElem.title = shownTitle;
                    const lbl = document.getElementById(`tab-label-${tab.id}`);
                    if (lbl) lbl.textContent = shownTitle;
                    const iconSpan = tabElem.querySelector('.inflow-tab-icon');
                    if (iconSpan) {
                        iconSpan.outerHTML = getTabIconSvg(finalType, rawEn);
                    }
                }

                if (isActive) {
                    const accentLine = document.getElementById('inflowTabAccentLine');
                    if (accentLine) {
                        accentLine.className = `inflow-tab-accent-line theme-${finalType}`;
                    }
                }
            },

            /**
             * Syncs a tab's URL, title, and category icon from a loaded/restored iframe document.
             */
            syncTabFromIframe: function (tabId, fullPath, docTitle) {
                const tab = this.tabs.find(t => t.id === tabId);
                if (!tab) return;

                const cleanPath = (fullPath || '').replace(/[?&]embed=1/, '');
                if (cleanPath) {
                    tab.url = cleanPath;
                }
                const newPath = getCleanPath(cleanPath || tab.url);

                if (tab.id === this.activeTabId && window.history && window.history.replaceState) {
                    window.history.replaceState(null, '', cleanPath || '/');
                    if (typeof window.renderCustomBottomBar === 'function') {
                        try { window.renderCustomBottomBar(); } catch (e) {}
                    }
                }

                let pageTitle = (docTitle || '').split('|')[0].trim();
                if (pageTitle.includes(' - inFlow')) {
                    pageTitle = pageTitle.split(' - inFlow')[0].trim();
                } else if (pageTitle.includes(' - ')) {
                    pageTitle = pageTitle.split(' - ')[0].trim();
                }

                const detected = detectTypeFromUrl(cleanPath || newPath);
                const curEnTitle = (tab.origTitleEn || tab.title || '').trim();
                const hasDedicatedSalesIdentity = (
                    ['Open Invoice', 'Paid Invoice', 'Cancelled Invoice', 'Sale Order', 'Sales Order', 'Sales Orders', 'New Sales Order', 'Customer List'].includes(curEnTitle) ||
                    curEnTitle.startsWith('Customer Sales') ||
                    curEnTitle.startsWith('Sales:') ||
                    curEnTitle.startsWith('Sales Order')
                );
                const isStillNewOrder = (curEnTitle === 'New Sales Order' && (newPath.includes('/sales/new') || newPath.includes('/orders/new')));
                const isSalesOrderTab = (detected === 'sales' || (detected && detected.startsWith('sales')) || tab.type === 'sales' || (tab.type && tab.type.startsWith('sales')));
                const soKey = isSalesOrderTab ? getSalesOrderKey(tab.url) : null;
                const isDedicatedSalesTab = isSalesOrderTab && hasDedicatedSalesIdentity && Boolean(soKey && (['so-open', 'so-paid', 'so-all', 'so-cancelled', 'so-new'].includes(soKey) || soKey.startsWith('so-search-') || soKey.startsWith('so-cust-')));

                let nextEnglishTitle = null;
                if (!isStillNewOrder && !isDedicatedSalesTab) {
                    if (pageTitle && pageTitle.toLowerCase() !== 'inflow premium' && pageTitle.toLowerCase() !== 'sales order' && pageTitle.length > 0) {
                        nextEnglishTitle = pageTitle;
                    } else if (detected && detected !== 'default') {
                        nextEnglishTitle = this.guessTitle(cleanPath || newPath, detected);
                    }
                }

                const resolvedType = (detected && detected !== 'default') ? detected : tab.type;
                this._applyTabMetaDom(tab, resolvedType, nextEnglishTitle);
                this.saveTabsToStorage();
            },

            createViewportElement: function (tab) {
                const viewport = document.createElement('div');
                viewport.className = 'inflow-tab-viewport';
                viewport.id = `viewport-${tab.id}`;
                if (tab.id === this.activeTabId) {
                    viewport.classList.add('active');
                    viewport.style.display = 'block';
                } else {
                    viewport.style.display = 'none';
                }

                const iframe = document.createElement('iframe');
                iframe.className = 'inflow-tab-iframe';
                iframe.name = `frame-${tab.id}`;
                const targetSrc = appendEmbedParam(tab.url);
                if (tab.id === this.activeTabId) {
                    iframe.src = targetSrc;
                } else {
                    // Defer background tab iframes on reload until user switches to them
                    iframe.dataset.lazySrc = targetSrc;
                }
                iframe.setAttribute('frameborder', '0');

                iframe.onload = () => {
                    if (iframe.dataset.lazySrc) return;
                    try {
                        const frameDoc = iframe.contentDocument || iframe.contentWindow.document;
                        if (frameDoc) {
                            frameDoc.addEventListener('click', () => {
                                if (typeof window.closeSidebarFlyout === 'function') {
                                    window.closeSidebarFlyout();
                                }
                            });

                            const newPath = iframe.contentWindow.location.pathname;

                            // If iframe landed on /login or /logout, break out to top-level login
                            if (newPath && (newPath.startsWith('/login') || newPath.startsWith('/logout'))) {
                                console.warn('Tab iframe redirected to auth endpoint — breaking out to login page...');
                                try {
                                    localStorage.removeItem(STORAGE_KEY);
                                    localStorage.removeItem(ACTIVE_TAB_KEY);
                                    localStorage.removeItem('inflow_mdi_tabs');
                                    localStorage.removeItem('inflow_mdi_active_tab');
                                    localStorage.removeItem('inflow_active_store_id');
                                    sessionStorage.clear();
                                } catch(e) {}
                                window.top.location.href = '/login';
                                return;
                            }

                            const fullPath = newPath + iframe.contentWindow.location.search;
                            MdiShell.syncTabFromIframe(tab.id, fullPath, frameDoc.title || '');

                            // Also listen for SPA history back/forward & bfcache restore on this iframe window
                            try {
                                const win = iframe.contentWindow;
                                if (win && !win.__inflowTabHistoryBound) {
                                    win.__inflowTabHistoryBound = true;
                                    const onFrameHistory = () => {
                                        try {
                                            const curDoc = iframe.contentDocument || win.document;
                                            const curFull = (win.location.pathname || '') + (win.location.search || '');
                                            MdiShell.syncTabFromIframe(tab.id, curFull, curDoc ? curDoc.title : '');
                                        } catch (e) {}
                                    };
                                    win.addEventListener('popstate', onFrameHistory);
                                    win.addEventListener('pageshow', onFrameHistory);
                                }
                            } catch (e) {}

                            // Ensure newly loaded iframe receives current language immediately
                            const curAppLang = MdiShell.getLanguage ? MdiShell.getLanguage() : (localStorage.getItem('inflow_app_lang') || 'en');
                            try {
                                iframe.contentWindow.localStorage.setItem('inflow_app_lang', curAppLang);
                                if (typeof iframe.contentWindow.inflowApplyI18n === 'function') {
                                    iframe.contentWindow.inflowApplyI18n(curAppLang);
                                }
                                iframe.contentWindow.postMessage({ type: 'INFLOW_LANG_CHANGE', lang: curAppLang }, '*');
                            } catch (e) {}

                            // Ensure newly loaded iframe receives desktop view mode immediately
                            const curViewMode = 'desktop';
                            try {
                                iframe.contentWindow.localStorage.setItem('inflow_view_mode', 'desktop');
                                if (typeof iframe.contentWindow.applyViewMode === 'function') {
                                    iframe.contentWindow.applyViewMode('desktop', false);
                                } else {
                                    const frameDoc = iframe.contentDocument || iframe.contentWindow.document;
                                    if (frameDoc && frameDoc.documentElement) {
                                        frameDoc.documentElement.setAttribute('data-view-mode', 'desktop');
                                        frameDoc.documentElement.classList.add('is-desktop-view');
                                        frameDoc.documentElement.classList.remove('is-mobile-view');
                                    }
                                }
                                iframe.contentWindow.postMessage({ type: 'INFLOW_VIEW_MODE_CHANGE', mode: 'desktop' }, '*');
                            } catch (e) {}
                        }
                    } catch (err) { }
                };

                viewport.appendChild(iframe);
                return viewport;
            },

            /**
             * Core Smart Tab Routing:
             * 1. If active tab is Homepage ('home') -> Transform current tab (NO new tab).
             * 2. If staying in same category -> Transform / navigate current tab (NO new tab).
             * 3. Only create new tab when stepping to another category (e.g. Product -> Order History -> Sales Order).
             */
            navigateOrOpenTab: function (url, title, type, forceNew = false, forceReload = false, preferredTabId = null) {
                if (!url) url = '/';
                const cleanUrl = url.replace(/[?&]embed=1/, '');

                // Never open login or logout inside an MDI tab iframe - navigate window.top immediately!
                if (cleanUrl.includes('/logout') || cleanUrl.includes('/login')) {
                    try {
                        localStorage.removeItem(STORAGE_KEY);
                        localStorage.removeItem(ACTIVE_TAB_KEY);
                        localStorage.removeItem('inflow_mdi_tabs');
                        localStorage.removeItem('inflow_mdi_active_tab');
                        localStorage.removeItem('inflow_active_store_id');
                        sessionStorage.clear();
                    } catch (e) {}
                    const target = cleanUrl.includes('/logout') ? '/logout' : '/login';
                    if (window.top) {
                        window.top.location.href = target;
                    } else {
                        window.location.href = target;
                    }
                    return;
                }

                const targetCategory = type || detectTypeFromUrl(cleanUrl);
                const displayTitle = title || this.guessTitle(cleanUrl, targetCategory);

                if (forceNew) {
                    this.createTab(cleanUrl, displayTitle, targetCategory);
                    return;
                }

                let callingTab = null;
                if (preferredTabId) {
                    callingTab = this.tabs.find(t => t.id === preferredTabId);
                }
                const activeTab = callingTab || this.tabs.find(t => t.id === this.activeTabId);
                const targetTabId = activeTab ? activeTab.id : this.activeTabId;
                const currentCategory = activeTab ? (activeTab.type || 'home') : 'home';

                const getBaseCategory = (cat) => {
                    if (!cat) return 'home';
                    if (cat === 'home' || cat === 'dashboard') return 'home';
                    if (cat === 'sales' || cat.startsWith('sales_') || cat.startsWith('sales')) return 'sales';
                    if (cat === 'purchase' || cat.startsWith('purchase_') || cat.startsWith('purchase')) return 'purchase';
                    if (cat === 'product' || cat.startsWith('product_') || cat.startsWith('product')) return 'product';
                    if (cat === 'reports' || cat.startsWith('report')) return 'reports';
                    if (cat === 'expenses' || cat.startsWith('expense')) return 'expenses';
                    if (cat === 'settings' || cat.startsWith('setting')) return 'settings';
                    return cat;
                };

                const currentBase = getBaseCategory(currentCategory);
                const targetBase = getBaseCategory(targetCategory);

                // Rule A: On Homepage tab -> transform tab to selected category below
                if (currentCategory === 'home' || currentBase === 'home') {
                    this.transformTab(targetTabId, cleanUrl, displayTitle, targetCategory, forceReload);
                    return;
                }

                // Rule for Sales Orders: Distinct sales orders open in their own separate tabs
                const targetSoKey = (targetBase === 'sales') ? getSalesOrderKey(cleanUrl) : null;
                const currentSoKey = (currentBase === 'sales' && activeTab) ? getSalesOrderKey(activeTab.url) : null;

                if (targetSoKey) {
                    // 1. If currently viewing the exact same sales order/list, refresh/navigate in current tab
                    if (currentSoKey && currentSoKey === targetSoKey) {
                        this.transformTab(targetTabId, cleanUrl, displayTitle, targetCategory, forceReload);
                        return;
                    }

                    // 2. If target is already open in another tab, switch to it
                    const existingSoTab = this.tabs.find(t => {
                        const sk = getSalesOrderKey(t.url);
                        if (sk && sk === targetSoKey) return true;
                        return t.url.replace(/[?&]embed=1/, '') === cleanUrl;
                    });

                    if (existingSoTab) {
                        this.switchTab(existingSoTab.id);
                        return;
                    }

                    // 3. Create a new tab for this distinct sales order
                    this.createTab(cleanUrl, displayTitle, 'sales');
                    return;
                }

                // Rule for Reports: Distinct reports open in their own separate tabs
                const targetReportKey = (targetBase === 'reports' || cleanUrl.includes('/reports')) ? getReportKey(cleanUrl) : null;
                const currentReportKey = (currentBase === 'reports' && activeTab) ? getReportKey(activeTab.url) : null;

                if (targetReportKey) {
                    // 1. If currently viewing the exact same report, refresh/navigate in current tab
                    if (currentReportKey && currentReportKey === targetReportKey) {
                        this.transformTab(targetTabId, cleanUrl, displayTitle, targetCategory, forceReload);
                        return;
                    }

                    // 2. If target is a different report (or current tab is not this report),
                    // switch to existing tab if already open
                    const existingReportTab = this.tabs.find(t => {
                        const rk = getReportKey(t.url);
                        if (rk && rk === targetReportKey) return true;
                        return t.url.replace(/[?&]embed=1/, '') === cleanUrl;
                    });

                    if (existingReportTab) {
                        this.switchTab(existingReportTab.id);
                        return;
                    }

                    // 3. Create a new tab for this distinct report document
                    this.createTab(cleanUrl, displayTitle, 'reports');
                    return;
                }

                // Rule B: Staying in same category -> navigate/transform within current tab (no new tab created!)
                if (currentCategory === targetCategory || currentBase === targetBase) {
                    this.transformTab(targetTabId, cleanUrl, displayTitle, targetCategory, forceReload);
                    return;
                }

                // Rule C: Stepping to others (different category)
                // First check if an existing tab already has this specific URL open
                const existing = this.tabs.find(t => t.url.replace(/[?&]embed=1/, '') === cleanUrl);
                if (existing) {
                    this.switchTab(existing.id);
                    return;
                }

                // Create new tab for the foreign category document
                this.createTab(cleanUrl, displayTitle, targetCategory);
            },

            openTab: function (url, title, type, forceNew = false) {
                this.navigateOrOpenTab(url, title, type, forceNew);
            },

            /**
             * Transforms an existing tab in-place (URL, Category, Icon, Accent Color).
             * Used when staying in same category or when selecting from Homepage.
             */
            transformTab: function (tabId, url, title, newType, forceReload = false) {
                const tab = this.tabs.find(t => t.id === tabId);
                if (!tab) return;

                const cleanUrl = url.replace(/[?&]embed=1/, '');
                if (!forceReload && tab.url === cleanUrl) return;

                if (!forceReload) {
                    const vpCheck = document.getElementById(`viewport-${tabId}`);
                    if (vpCheck) {
                        const ifr = vpCheck.querySelector('iframe');
                        if (ifr && ifr.contentWindow && typeof ifr.contentWindow.handleTabCloseAttempt === 'function') {
                            const canProceed = ifr.contentWindow.handleTabCloseAttempt(cleanUrl);
                            if (!canProceed) return;
                        }
                    }
                }

                const detectedType = newType || detectTypeFromUrl(cleanUrl);
                let displayTitle = title || this.guessTitle(cleanUrl, detectedType);
                const genericKeepBlocked = ['Open Invoice', 'Paid Invoice', 'Sale Order', 'Sales Order', 'New Sales Order', 'Main Store Dashboard', 'Homepage', 'Branch Workspace'];
                if (!title && tab.type === detectedType && tab.title && !genericKeepBlocked.includes(tab.title) && !tab.title.endsWith(' Workspace')) {
                    displayTitle = tab.origTitleEn || tab.title;
                }

                tab.url = cleanUrl;
                this._applyTabMetaDom(tab, detectedType, displayTitle);

                const isActive = (this.activeTabId === tabId);

                // Update iframe src
                const vp = document.getElementById(`viewport-${tab.id}`);
                if (vp) {
                    const ifr = vp.querySelector('iframe');
                    if (ifr) {
                        delete ifr.dataset.lazySrc;
                        const targetSrc = appendEmbedParam(cleanUrl);
                        if (ifr.contentWindow) {
                            try {
                                ifr.contentWindow.location.href = targetSrc;
                            } catch (e) {
                                ifr.src = targetSrc;
                            }
                        } else {
                            ifr.src = targetSrc;
                        }
                    }
                }

                // Update address bar if active
                if (isActive && window.history && window.history.replaceState) {
                    window.history.replaceState(null, '', cleanUrl || '/');
                }

                this.saveTabsToStorage();
            },

            /**
             * Fast metadata update for in-place SPA navigation (updates tab title, stored URL, and top browser address bar WITHOUT reloading the iframe).
             */
            updateActiveTabMeta: function (cleanUrl, displayTitle, targetTabId = null) {
                const tab = targetTabId
                    ? (this.tabs.find(t => t.id === targetTabId) || this.tabs.find(t => t.id === this.activeTabId))
                    : this.tabs.find(t => t.id === this.activeTabId);
                if (!tab) return;
                const normalized = (cleanUrl || '').replace(/[?&]embed=1/, '');
                if (normalized) {
                    tab.url = normalized;
                }

                const soIdMatch = normalized.match(/\/sales\/(\d+)/);
                const poIdMatch = normalized.match(/\/purchases\/(\d+)/);
                let finalTitle = displayTitle;
                if (displayTitle && (displayTitle.includes('SO-') || displayTitle.includes('SO #') || displayTitle.startsWith('Sales Order:') || displayTitle.includes('PO-') || displayTitle.startsWith('Purchase Order:') || displayTitle.startsWith('PO:'))) {
                    finalTitle = displayTitle;
                } else if (normalized.includes('/sales/new') || normalized.includes('/sales/create') || normalized.includes('/orders/new')) {
                    finalTitle = 'New Sales Order';
                } else if (normalized.includes('/purchases/new') || normalized.includes('/purchases/create')) {
                    finalTitle = 'New Purchase Order';
                } else if (soIdMatch && (!displayTitle || ['Open Invoice', 'Paid Invoice', 'Sale Order', 'Sales Order'].includes(displayTitle))) {
                    finalTitle = `Sale Order #${soIdMatch[1]}`;
                } else if (poIdMatch && (!displayTitle || ['Purchase Order', 'Purchase Orders'].includes(displayTitle))) {
                    finalTitle = `Purchase Order #${poIdMatch[1]}`;
                } else if (displayTitle && !['Open Invoice', 'Paid Invoice', 'Sale Order', 'Sales Order'].includes(displayTitle)) {
                    finalTitle = displayTitle;
                } else if (normalized.includes('status=PAID') || normalized.includes('status_filter=PAID')) {
                    finalTitle = 'Paid Invoice';
                } else if (normalized.includes('status=OPEN') || normalized.includes('status_filter=OPEN')) {
                    finalTitle = 'Open Invoice';
                } else if (normalized.includes('status=ALL') || normalized.includes('status_filter=ALL')) {
                    finalTitle = 'Sales Orders';
                }

                const detectedType = detectTypeFromUrl(normalized || tab.url);
                if (!finalTitle || ['Main Store Dashboard', 'Homepage', 'Branch Workspace'].includes(tab.origTitleEn) && ['Sales Order', 'Sale Order'].includes(finalTitle)) {
                    const guessed = this.guessTitle(normalized || tab.url, detectedType);
                    if (guessed && guessed !== 'Homepage') finalTitle = guessed;
                }
                this._applyTabMetaDom(tab, detectedType, finalTitle);

                if (tab.id === this.activeTabId && window.history && window.history.replaceState) {
                    window.history.replaceState(null, '', normalized || '/');
                }
                this.saveTabsToStorage();
            },

            createTab: function (cleanUrl, displayTitle, detectedType, bypassGuard = false) {
                const newId = `tab-${detectedType}-${Date.now()}`;
                const newTab = {
                    id: newId,
                    type: detectedType,
                    title: displayTitle,
                    label: displayTitle,
                    origTitleEn: displayTitle,
                    url: cleanUrl
                };

                this.tabs.push(newTab);

                // Append viewport
                const workspace = document.getElementById('inflowTabWorkspace');
                if (workspace) {
                    const vp = this.createViewportElement(newTab);
                    workspace.appendChild(vp);
                }

                this.renderTabBar();
                this.switchTab(newId, true);
                this.saveTabsToStorage();

                setTimeout(() => {
                    const tabElem = document.getElementById(`tab-item-${newId}`);
                    if (tabElem) tabElem.scrollIntoView({ behavior: 'smooth', block: 'nearest', inline: 'end' });
                }, 50);
            },

            switchTab: function (tabId, bypassGuard = false) {
                if (!bypassGuard && this._suppressTabClickUntil && Date.now() < this._suppressTabClickUntil) {
                    return;
                }
                const targetTab = this.tabs.find(t => t.id === tabId);
                if (!targetTab) return;

                this.activeTabId = tabId;

                // Update Tab Elements in strip
                document.querySelectorAll('.inflow-tab-item').forEach(el => {
                    el.classList.remove('active');
                });
                const activeElem = document.getElementById(`tab-item-${tabId}`);
                if (activeElem) activeElem.classList.add('active');

                // Update Viewports in Workspace
                document.querySelectorAll('.inflow-tab-viewport').forEach(vp => {
                    vp.classList.remove('active');
                    vp.style.display = 'none';
                });
                const activeVp = document.getElementById(`viewport-${tabId}`);
                if (activeVp) {
                    activeVp.classList.add('active');
                    activeVp.style.display = 'block';

                    const ifr = activeVp.querySelector('iframe');
                    if (ifr) {
                        if (ifr.dataset.lazySrc) {
                            const lazySrc = ifr.dataset.lazySrc;
                            delete ifr.dataset.lazySrc;
                            ifr.src = lazySrc;
                        }
                        if (ifr.contentWindow) {
                            try { ifr.contentWindow.focus(); } catch (e) { }
                        }
                    }
                }

                // Update Tab Theme Accent Line
                const accentLine = document.getElementById('inflowTabAccentLine');
                if (accentLine) {
                    accentLine.className = `inflow-tab-accent-line theme-${targetTab.type || 'home'}`;
                }

                // Update browser URL
                if (window.history && window.history.replaceState) {
                    const cleanPath = targetTab.url.replace(/[?&]embed=1/, '');
                    window.history.replaceState(null, '', cleanPath || '/');
                }

                if (typeof window.renderCustomBottomBar === 'function') {
                    try { window.renderCustomBottomBar(); } catch(e) {}
                }

                this.saveTabsToStorage();
            },

            closeTab: function (tabId, event) {
                if (event) {
                    event.stopPropagation();
                    event.preventDefault();
                }

                const idx = this.tabs.findIndex(t => t.id === tabId);
                if (idx < 0) return;

                const vpCheck = document.getElementById(`viewport-${tabId}`);
                if (vpCheck) {
                    const ifr = vpCheck.querySelector('iframe');
                    if (ifr && ifr.contentWindow && typeof ifr.contentWindow.handleTabCloseAttempt === 'function') {
                        const canClose = ifr.contentWindow.handleTabCloseAttempt('__CLOSE__', tabId);
                        if (!canClose) {
                            if (this.activeTabId !== tabId) {
                                this.switchTab(tabId, true);
                            }
                            return;
                        }
                    }
                }

                // If only 1 tab remains, reset to Homepage or Branch Workspace
                if (this.tabs.length <= 1) {
                    const storeCtx = window.INFLOW_STORE_CONTEXT || {};
                    const isBranchMode = !!storeCtx.is_branch_mode;
                    const currentBranch = storeCtx.current_branch;
                    if (isBranchMode && currentBranch) {
                        const bCode = currentBranch.code || 'STM';
                        this.transformTab(this.tabs[0].id, `/branches/${currentBranch.id}/workspace`, `${bCode} Workspace`, 'dashboard');
                    } else {
                        this.transformTab(this.tabs[0].id, '/dashboard', 'Main Store Dashboard', 'dashboard');
                    }
                    return;
                }

                const wasActive = (this.activeTabId === tabId);
                const nextTab = this.tabs[idx > 0 ? idx - 1 : 1];

                this.tabs.splice(idx, 1);

                const vp = document.getElementById(`viewport-${tabId}`);
                if (vp) vp.remove();

                const tabElem = document.getElementById(`tab-item-${tabId}`);
                if (tabElem) tabElem.remove();

                if (wasActive && nextTab) {
                    this.switchTab(nextTab.id);
                }

                this.saveTabsToStorage();
            },

            closeActiveTab: function () {
                if (this.activeTabId) {
                    this.closeTab(this.activeTabId);
                }
            },

            clearAllTabs: function (event) {
                if (event) {
                    event.preventDefault();
                    event.stopPropagation();
                }

                const storeCtx = window.INFLOW_STORE_CONTEXT || {};
                const isBranchMode = !!storeCtx.is_branch_mode;
                const currentBranch = storeCtx.current_branch;
                const homeUrl = (isBranchMode && currentBranch)
                    ? `/branches/${currentBranch.id}/workspace`
                    : '/dashboard';
                const homeTitle = (isBranchMode && currentBranch)
                    ? `${currentBranch.code || 'STM'} Workspace`
                    : 'Main Store Dashboard';

                // Guard any tabs that have unsaved edits before clearing
                for (let i = 0; i < this.tabs.length; i++) {
                    const t = this.tabs[i];
                    const tClean = getCleanPath(t.url || '');
                    if (tClean === homeUrl) continue;
                    const vpCheck = document.getElementById(`viewport-${t.id}`);
                    if (vpCheck) {
                        const ifr = vpCheck.querySelector('iframe');
                        if (ifr && ifr.contentWindow && typeof ifr.contentWindow.handleTabCloseAttempt === 'function') {
                            const canClose = ifr.contentWindow.handleTabCloseAttempt('__CLOSE__', t.id);
                            if (!canClose) {
                                if (this.activeTabId !== t.id) {
                                    this.switchTab(t.id, true);
                                }
                                return;
                            }
                        }
                    }
                }

                let keepTab = this.tabs.find(t => {
                    const p = getCleanPath(t.url || '');
                    return p === homeUrl || (t.type === 'dashboard' && (p === '/dashboard' || p.includes('/workspace')));
                }) || this.tabs[0] || null;

                if (!keepTab) {
                    keepTab = {
                        id: 'tab-home-' + Date.now(),
                        type: 'dashboard',
                        title: homeTitle,
                        label: homeTitle,
                        origTitleEn: homeTitle,
                        url: homeUrl
                    };
                }

                // Remove every other viewport & tab
                this.tabs.forEach(t => {
                    if (t.id !== keepTab.id) {
                        const vp = document.getElementById(`viewport-${t.id}`);
                        if (vp) vp.remove();
                    }
                });

                this.tabs = [keepTab];
                this.activeTabId = keepTab.id;

                const workspace = document.getElementById('inflowTabWorkspace');
                if (workspace && !document.getElementById(`viewport-${keepTab.id}`)) {
                    workspace.appendChild(this.createViewportElement(keepTab));
                }

                this.renderTabBar();
                this.switchTab(keepTab.id, true);

                if (getCleanPath(keepTab.url || '') !== homeUrl) {
                    this.transformTab(keepTab.id, homeUrl, homeTitle, 'dashboard', false);
                } else {
                    this._applyTabMetaDom(keepTab, 'dashboard', homeTitle);
                    this.saveTabsToStorage();
                }
            },

            /**
             * "If I add new tab it will go to home page"
             */
            addNewHomepageTab: function (event) {
                if (event) {
                    event.preventDefault();
                    event.stopPropagation();
                }
                const storeCtx = window.INFLOW_STORE_CONTEXT || {};
                const isBranchMode = !!storeCtx.is_branch_mode;
                const currentBranch = storeCtx.current_branch;
                if (isBranchMode && currentBranch) {
                    const bCode = currentBranch.code || 'STM';
                    this.createTab(`/branches/${currentBranch.id}/workspace`, `${bCode} Workspace`, 'dashboard');
                } else {
                    this.createTab('/dashboard', 'Main Store Dashboard', 'dashboard');
                }
            },

            back: function (event) {
                if (event) {
                    event.preventDefault();
                    event.stopPropagation();
                }
                const activeVp = document.getElementById(`viewport-${this.activeTabId}`);
                if (activeVp) {
                    const ifr = activeVp.querySelector('iframe');
                    if (ifr && ifr.contentWindow) {
                        try {
                            ifr.contentWindow.history.back();
                            return;
                        } catch (err) { }
                    }
                }
                window.history.back();
            },

            forward: function (event) {
                if (event) {
                    event.preventDefault();
                    event.stopPropagation();
                }
                const activeVp = document.getElementById(`viewport-${this.activeTabId}`);
                if (activeVp) {
                    const ifr = activeVp.querySelector('iframe');
                    if (ifr && ifr.contentWindow) {
                        try {
                            ifr.contentWindow.history.forward();
                            return;
                        } catch (err) { }
                    }
                }
                window.history.forward();
            },

            getActiveIframe: function () {
                const activeVp = document.getElementById(`viewport-${this.activeTabId}`);
                return activeVp ? activeVp.querySelector('iframe') : null;
            },

            bindGlobalEvents: function () {
                this.bindTabDragEvents();

                // Intercept Main Menu Links
                document.querySelectorAll('#inflowMainMenuOverlay a.inflow-sub-item, #inflowMainMenuOverlay a.inflow-sub-sub-item').forEach(link => {
                    link.addEventListener('click', (e) => {
                        e.preventDefault();
                        const url = link.getAttribute('href');
                        const label = link.textContent.trim().replace(/^[\p{Emoji}\s]+/u, '');
                        const cat = link.closest('.inflow-submenu-content')?.id || '';
                        let type = 'default';
                        if (cat.includes('sales')) type = 'sales';
                        else if (cat.includes('purchas')) type = 'purchase';
                        else if (cat.includes('invent')) type = 'product';
                        else if (cat.includes('report')) type = 'reports';
                        else if (cat.includes('sett')) type = 'settings';
                        else if (cat.includes('gen')) type = 'home';

                        window.toggleInflowMainMenu();
                        MdiShell.navigateOrOpenTab(url, label, type);
                    });
                });

                // Keyboard shortcuts (Ctrl+W to close tab, Ctrl+T for new tab)
                window.addEventListener('keydown', (e) => {
                    if (e.ctrlKey && e.key.toLowerCase() === 'w') {
                        e.preventDefault();
                        MdiShell.closeActiveTab();
                    } else if (e.ctrlKey && e.key.toLowerCase() === 't') {
                        e.preventDefault();
                        MdiShell.addNewHomepageTab();
                    }
                });

                // Close dropdowns on outside click
                document.addEventListener('click', (e) => {
                    const wrapper = document.getElementById('inflowStoreContextWrapper');
                    if (wrapper && !wrapper.contains(e.target)) {
                        MdiShell.closeStoreDropdown();
                    }
                    const langWrapper = document.getElementById('inflowLangContextWrapper');
                    if (langWrapper && !langWrapper.contains(e.target)) {
                        MdiShell.closeLangDropdown();
                    }
                    const userWrapper = document.getElementById('inflowUserContextWrapper');
                    if (userWrapper && !userWrapper.contains(e.target)) {
                        MdiShell.closeUserDropdown();
                    }
                });
            },

            bindTabDragEvents: function () {
                if (this._tabDragBound) return;
                this._tabDragBound = true;

                let dragState = null;

                const clearDrag = (wasDragged) => {
                    if (!dragState) return;
                    const { el } = dragState;
                    if (el) {
                        el.classList.remove('is-dragging');
                        el.style.transform = '';
                    }
                    document.body.classList.remove('inflow-tabs-dragging');
                    if (wasDragged) {
                        this._suppressTabClickUntil = Date.now() + 180;
                        this.syncTabsOrderFromDom();
                    }
                    dragState = null;
                };

                document.addEventListener('pointerdown', (e) => {
                    if (e.button !== undefined && e.button !== 0) return;
                    const bar = document.getElementById('inflowTopTabBar');
                    if (!bar || !bar.contains(e.target)) return;
                    if (e.target.closest('.inflow-tab-close')) return;
                    const tabEl = e.target.closest('.inflow-tab-item');
                    const track = document.getElementById('inflowTabsTrack');
                    if (!tabEl || !track) return;

                    dragState = {
                        el: tabEl,
                        track: track,
                        tabId: tabEl.id.replace('tab-item-', ''),
                        startX: e.clientX,
                        startY: e.clientY,
                        active: false,
                        pointerId: e.pointerId
                    };
                });

                window.addEventListener('pointermove', (e) => {
                    if (!dragState) return;
                    if (dragState.pointerId !== undefined && e.pointerId !== dragState.pointerId) return;

                    const dx = e.clientX - dragState.startX;
                    const dy = e.clientY - dragState.startY;
                    if (!dragState.active) {
                        if (Math.abs(dx) < 6 && Math.abs(dy) < 6) return;
                        dragState.active = true;
                        dragState.el.classList.add('is-dragging');
                        document.body.classList.add('inflow-tabs-dragging');
                    }

                    const { el, track } = dragState;
                    const curDx = e.clientX - dragState.startX;
                    el.style.transform = `translate3d(${curDx}px, 0, 0)`;

                    // Auto-scroll horizontal tab strip if dragging near edges
                    const trackRect = track.getBoundingClientRect();
                    if (e.clientX < trackRect.left + 32) {
                        track.scrollLeft = Math.max(0, track.scrollLeft - 10);
                    } else if (e.clientX > trackRect.right - 32) {
                        track.scrollLeft += 10;
                    }

                    const elRect = el.getBoundingClientRect();
                    const elCenter = elRect.left + (elRect.width / 2);
                    const siblings = Array.from(track.querySelectorAll('.inflow-tab-item'));
                    const curIdx = siblings.indexOf(el);
                    if (curIdx < 0) return;

                    for (let i = 0; i < siblings.length; i++) {
                        if (i === curIdx) continue;
                        const sib = siblings[i];
                        const sibRect = sib.getBoundingClientRect();
                        const sibCenter = sibRect.left + (sibRect.width / 2);

                        if (i < curIdx && elCenter < sibCenter) {
                            const prevOffset = el.offsetLeft;
                            track.insertBefore(el, sib);
                            const nextOffset = el.offsetLeft;
                            dragState.startX += (nextOffset - prevOffset);
                            el.style.transform = `translate3d(${e.clientX - dragState.startX}px, 0, 0)`;
                            break;
                        }
                        if (i > curIdx && elCenter > sibCenter) {
                            const prevOffset = el.offsetLeft;
                            track.insertBefore(el, sib.nextSibling);
                            const nextOffset = el.offsetLeft;
                            dragState.startX += (nextOffset - prevOffset);
                            el.style.transform = `translate3d(${e.clientX - dragState.startX}px, 0, 0)`;
                            break;
                        }
                    }
                });

                window.addEventListener('pointerup', (e) => {
                    if (!dragState) return;
                    if (dragState.pointerId !== undefined && e.pointerId !== dragState.pointerId) return;
                    clearDrag(dragState.active);
                });

                window.addEventListener('pointercancel', () => {
                    if (!dragState) return;
                    clearDrag(dragState.active);
                });
            },

            syncTabsOrderFromDom: function () {
                const track = document.getElementById('inflowTabsTrack');
                if (!track) return;
                const domIds = Array.from(track.querySelectorAll('.inflow-tab-item'))
                    .map(el => el.id.replace('tab-item-', ''));
                if (domIds.length === 0) return;

                const byId = new Map(this.tabs.map(t => [t.id, t]));
                const reordered = [];
                domIds.forEach(id => {
                    if (byId.has(id)) {
                        reordered.push(byId.get(id));
                        byId.delete(id);
                    }
                });
                byId.forEach(t => reordered.push(t));
                this.tabs = reordered;
                this.saveTabsToStorage();
            },

            currentLang: null,

            getLanguage: function () {
                if (this.currentLang === 'km' || this.currentLang === 'en') {
                    return this.currentLang;
                }
                try {
                    const saved = localStorage.getItem('inflow_app_lang');
                    this.currentLang = (saved === 'km') ? 'km' : 'en';
                } catch(e) {
                    this.currentLang = 'en';
                }
                return this.currentLang;
            },

            toggleLangDropdown: function (e) {
                if (e) {
                    e.preventDefault();
                    e.stopPropagation();
                }
                this.closeStoreDropdown();
                this.closeUserDropdown();
                const dd = document.getElementById('inflowLangDropdown');
                if (dd) {
                    dd.classList.toggle('show');
                }
            },

            closeLangDropdown: function () {
                const dd = document.getElementById('inflowLangDropdown');
                if (dd) {
                    dd.classList.remove('show');
                }
            },

            toggleLanguageDirect: function (e) {
                if (e) {
                    e.preventDefault();
                    e.stopPropagation();
                }
                const cur = this.getLanguage();
                const next = (cur === 'km') ? 'en' : 'km';
                this.switchLanguage(next, e);
            },

            switchLanguage: function (lang, event) {
                if (event) {
                    event.preventDefault();
                    event.stopPropagation();
                }
                this.closeLangDropdown();
                const targetLang = (lang === 'km') ? 'km' : 'en';
                this.currentLang = targetLang;
                try {
                    localStorage.setItem('inflow_app_lang', targetLang);
                    document.cookie = `inflow_lang=${targetLang}; path=/; max-age=31536000; SameSite=Lax`;
                } catch(err) {
                    console.warn('Error saving language:', err);
                }

                this.updateLangUi(targetLang);
                this.broadcastLanguage(targetLang);

                // Notify backend session asynchronously
                try {
                    fetch(`/api/set-language/${targetLang}`).catch(() => {});
                } catch(e) {}

                // Show brief mini toast
                const toastMsg = targetLang === 'en' ? 'Language: English' : 'ភាសា៖ ភាសាខ្មែរ (Khmer)';
                this.showMiniToast(toastMsg);
            },

            updateLangUi: function (lang) {
                this.currentLang = lang;
                const badge = document.getElementById('sidebarLangBadgeText') || document.getElementById('inflowLangBadgeText');
                const btn = document.getElementById('sidebarLangBtn') || document.getElementById('inflowLangBtn');
                const sCircleBtn = document.getElementById('sidebarLangCircleBtn');
                const flagIcon = document.getElementById('sidebarLangFlagIcon') || document.getElementById('inflowLangFlagIcon');
                const optEn = document.getElementById('sidebarFlyoutLangEn') || document.getElementById('langItemEn');
                const optKm = document.getElementById('sidebarFlyoutLangKm') || document.getElementById('langItemKm');
                const checkEn = document.getElementById('sidebarFlyoutCheckEn') || document.getElementById('langCheckEn');
                const checkKm = document.getElementById('sidebarFlyoutCheckKm') || document.getElementById('langCheckKm');
                const flyoutFlagEn = document.getElementById('sidebarFlyoutFlagEn');
                const flyoutFlagKm = document.getElementById('sidebarFlyoutFlagKm');

                if (flagIcon) {
                    if (typeof getCircularFlagSvg === 'function') {
                        flagIcon.innerHTML = getCircularFlagSvg(lang, 26);
                    } else if (window.getCircularFlagSvg) {
                        flagIcon.innerHTML = window.getCircularFlagSvg(lang, 26);
                    } else {
                        flagIcon.innerHTML = (lang === 'km') ? getKhmerFlagSvg(18, 12) : getUkFlagSvg(18, 12);
                    }
                }
                if (sCircleBtn) {
                    sCircleBtn.className = `inflow-sidebar-circle-btn circle-btn-lang ${lang === 'km' ? 'lang-km' : 'lang-en'}`;
                    sCircleBtn.setAttribute('title', lang === 'km' 
                        ? 'ភាសាខ្មែរ (ចុច ១ ដងដើម្បីប្តូរទៅ English / Click once for English)' 
                        : 'English (Click once to switch to ភាសាខ្មែរ / ចុច ១ ដងដើម្បីប្តូរភាសា)');
                }
                if (badge) {
                    badge.textContent = (lang === 'km') ? 'KH' : 'EN';
                }
                if (btn) {
                    btn.className = `inflow-lang-pill-btn ${lang === 'km' ? 'lang-km' : 'lang-en'}`;
                    btn.setAttribute('title', lang === 'km' 
                        ? 'ភាសាខ្មែរ (ចុចដើម្បីប្តូរទៅ English / Click for English)' 
                        : 'English (Click to Switch to ភាសាខ្មែរ)');
                }
                if (flyoutFlagEn && !flyoutFlagEn.innerHTML) flyoutFlagEn.innerHTML = getUkFlagSvg(20, 14);
                if (flyoutFlagKm && !flyoutFlagKm.innerHTML) flyoutFlagKm.innerHTML = getKhmerFlagSvg(20, 14);
                if (optEn) optEn.classList.toggle('active', lang === 'en');
                if (optKm) optKm.classList.toggle('active', lang === 'km');
                if (checkEn) checkEn.style.display = (lang === 'en') ? 'inline' : 'none';
                if (checkKm) checkKm.style.display = (lang === 'km') ? 'inline' : 'none';

                document.documentElement.setAttribute('data-lang', lang);
                document.documentElement.setAttribute('lang', lang);

                // Translate or restore all open tab titles in MDI shell
                this.tabs.forEach(tab => {
                    const lbl = document.getElementById(`tab-label-${tab.id}`);
                    if (!lbl) return;
                    if (!tab.origTitleEn) {
                        tab.origTitleEn = tab.title || tab.label;
                    }
                    if (lang === 'km') {
                        const tr = this.translateTabTitle(tab.origTitleEn, 'km');
                        tab.label = tr;
                        tab.title = tr;
                        lbl.textContent = tr;
                    } else {
                        tab.label = tab.origTitleEn;
                        tab.title = tab.origTitleEn;
                        lbl.textContent = tab.origTitleEn;
                    }
                });

                // Apply translations on host window
                if (typeof window.inflowApplyI18n === 'function') {
                    window.inflowApplyI18n(lang);
                }
            },

            translateTabTitle: function (title, lang) {
                if (!title) return '';
                if (lang !== 'km') return title;
                const TAB_I18N = {
                    'Main Store Dashboard': 'ផ្ទាំងគ្រប់គ្រងហាងធំ',
                    'Homepage': 'ទំព័រដើម',
                    'Home': 'ទំព័រដើម',
                    'Sales Orders': 'បញ្ជីការលក់',
                    'Sales Order': 'ការបញ្ជាទិញលក់',
                    'Sale Order': 'ការបញ្ជាទិញលក់',
                    'Sales order': 'ការបញ្ជាទិញលក់',
                    'Paid Invoice': 'វិក្កយបត្រទូទាត់រួច',
                    'Paid Invoices': 'វិក្កយបត្រទូទាត់រួច',
                    'Open Invoice': 'វិក្កយបត្រមិនទាន់ទូទាត់',
                    'Open Invoices': 'វិក្កយបត្រមិនទាន់ទូទាត់',
                    'Invoices': 'វិក្កយបត្រ',
                    'Invoice': 'វិក្កយបត្រ',
                    'New Sales Order': 'បង្កើតការបញ្ជាទិញថ្មី',
                    'Create Sales Order': 'បង្កើតការបញ្ជាទិញ',
                    'Products Master Catalog': 'កាតាឡុកទំនិញមេ',
                    'Products Catalog': 'កាតាឡុកទំនិញ',
                    'Products': 'ទំនិញ',
                    'Product': 'ទំនិញ',
                    'New Product': 'បង្កើតទំនិញថ្មី',
                    'Customers CRM': 'បញ្ជីអតិថិជន',
                    'Customers': 'អតិថិជន',
                    'Customer': 'អតិថិជន',
                    'New Customer': 'បង្កើតអតិថិជនថ្មី',
                    'Delivery Person Directory': 'បញ្ជីអ្នកដឹកជញ្ជូន',
                    'Delivery Persons': 'អ្នកដឹកជញ្ជូន',
                    'Delivery Person List': 'បញ្ជីអ្នកដឹកជញ្ជូន',
                    'Purchase Orders': 'ការបញ្ជាទិញចូល',
                    'Purchase Order': 'ការទិញទំនិញចូល',
                    'New Purchase Order': 'បង្កើតការទិញចូលថ្មី',
                    'Purchasing': 'ការទិញទំនិញ',
                    'Vendors': 'អ្នកផ្គត់ផ្គង់',
                    'Vendor': 'អ្នកផ្គត់ផ្គង់',
                    'Current Stock': 'ទំនិញក្នុងស្តុក',
                    'Inventory': 'ឃ្លាំងទំនិញ',
                    'Adjust Stock': 'កែសម្រួលស្តុក',
                    'Stock Adjustments': 'កែសម្រួលស្តុក',
                    'New Stock Adjustment': 'កែសម្រួលស្តុកថ្មី',
                    'Transfer Stock': 'ផ្ទេរស្តុក',
                    'Stock Transfers': 'ផ្ទេរស្តុក',
                    'New Stock Transfer': 'ផ្ទេរស្តុកថ្មី',
                    'Monthly Expenses': 'ចំណាយប្រចាំខែ',
                    'Company Settings': 'ការកំណត់ក្រុមហ៊ុន',
                    'Settings': 'ការកំណត់',
                    'Reports': 'របាយការណ៍',
                    'Branch Launcher': 'បើកប្រព័ន្ធសាខា',
                    'Branches': 'គ្រប់គ្រងសាខា'
                };
                if (TAB_I18N[title]) return TAB_I18N[title];
                if (title.startsWith('Sales Order:')) {
                    return 'ការបញ្ជាទិញ៖ ' + title.replace('Sales Order:', '').trim();
                }
                if (title.startsWith('Purchase Order:')) {
                    return 'ការទិញចូល៖ ' + title.replace('Purchase Order:', '').trim();
                }
                if (title.startsWith('PO:')) {
                    return 'ប័ណ្ណទិញចូល៖ ' + title.replace('PO:', '').trim();
                }
                if (title.startsWith('Product:')) {
                    return 'ទំនិញ៖ ' + title.replace('Product:', '').trim();
                }
                if (title.startsWith('Customer:')) {
                    return 'អតិថិជន៖ ' + title.replace('Customer:', '').trim();
                }
                if (title.endsWith('Workspace')) {
                    return 'កន្លែងការងារ ' + title.replace('Workspace', '').trim();
                }
                return title;
            },

            broadcastLanguage: function (lang) {
                // Synchronously update and post message to all iframe viewports
                document.querySelectorAll('.inflow-tab-viewport iframe').forEach(iframe => {
                    try {
                        if (iframe.contentWindow) {
                            try {
                                iframe.contentWindow.localStorage.setItem('inflow_app_lang', lang);
                                if (typeof iframe.contentWindow.inflowApplyI18n === 'function') {
                                    iframe.contentWindow.inflowApplyI18n(lang);
                                }
                            } catch(e) {}
                            iframe.contentWindow.postMessage({ type: 'INFLOW_LANG_CHANGE', lang: lang }, '*');
                        }
                    } catch(e) {}
                });
            },

            showMiniToast: function (msg) {
                let toast = document.getElementById('inflowMiniLangToast');
                if (!toast) {
                    toast = document.createElement('div');
                    toast.id = 'inflowMiniLangToast';
                    toast.style.cssText = 'position: fixed; top: 44px; right: 20px; z-index: 999999; background: #0F172A; color: #FFFFFF; font-size: 12px; font-weight: 600; padding: 7px 14px; border-radius: 6px; box-shadow: 0 4px 12px rgba(0,0,0,0.25); display: flex; align-items: center; gap: 8px; transition: opacity 0.25s ease, transform 0.25s ease; opacity: 0; pointer-events: none;';
                    document.body.appendChild(toast);
                }
                toast.innerHTML = `<span>🌐</span> <span>${msg}</span>`;
                toast.style.opacity = '1';
                toast.style.transform = 'translateY(0)';
                clearTimeout(this._langToastTimer);
                this._langToastTimer = setTimeout(() => {
                    toast.style.opacity = '0';
                    toast.style.transform = 'translateY(-6px)';
                }, 2000);
            },

            toggleStoreDropdown: function (e) {
                if (e) {
                    e.preventDefault();
                    e.stopPropagation();
                }
                this.closeUserDropdown();
                this.closeLangDropdown();
                const dd = document.getElementById('inflowStoreDropdown');
                if (dd) {
                    dd.classList.toggle('show');
                }
            },

            closeStoreDropdown: function () {
                const dd = document.getElementById('inflowStoreDropdown');
                if (dd) {
                    dd.classList.remove('show');
                }
            },

            toggleUserDropdown: function (e) {
                if (e) {
                    e.preventDefault();
                    e.stopPropagation();
                }
                this.closeStoreDropdown();
                this.closeLangDropdown();
                const dd = document.getElementById('inflowUserDropdown');
                if (dd) {
                    dd.classList.toggle('show');
                }
            },

            closeUserDropdown: function () {
                const dd = document.getElementById('inflowUserDropdown');
                if (dd) {
                    dd.classList.remove('show');
                }
            },

            switchStoreContext: function (branchId, event) {
                if (event) {
                    event.preventDefault();
                    event.stopPropagation();
                }
                this.closeStoreDropdown();

                const targetId = String(branchId !== undefined ? branchId : 0);

                try {
                    localStorage.removeItem(STORAGE_KEY);
                    localStorage.removeItem(ACTIVE_TAB_KEY);
                    localStorage.setItem('inflow_active_store_id', targetId);
                    sessionStorage.removeItem('inflow_so_search_query');
                    sessionStorage.removeItem('inflow_so_drawer_customer_search');
                    sessionStorage.removeItem('inflow_so_search_branch');
                    sessionStorage.removeItem('inflow_so_last_branch');
                } catch (e) { }

                try {
                    if (window.top && window.top !== window && window.top.sessionStorage) {
                        window.top.sessionStorage.removeItem('inflow_so_search_query');
                        window.top.sessionStorage.removeItem('inflow_so_drawer_customer_search');
                        window.top.sessionStorage.removeItem('inflow_so_search_branch');
                        window.top.sessionStorage.removeItem('inflow_so_last_branch');
                    }
                } catch (e) { }

                const targetUrl = targetId === '0' ? '/branches/switch/0' : `/branches/switch/${targetId}`;
                if (window.top) {
                    window.top.location.href = targetUrl;
                } else {
                    window.location.href = targetUrl;
                }
            },

            openTabOrNavigateTop: function (url, title, event) {
                if (event) {
                    event.preventDefault();
                    event.stopPropagation();
                }
                this.closeStoreDropdown();
                this.navigateOrOpenTab(url, title);
            }
        };

        // Export public API
        window.inflowMdi = MdiShell;
        window.initInflowTabs = function () { MdiShell.init(); };
        window.switchInflowTab = function (id) { MdiShell.switchTab(id); };
        window.closeInflowTab = function (id, e) { MdiShell.closeTab(id, e); };
        window.addNewHomepageTab = function (e) { MdiShell.addNewHomepageTab(e); };
        window.switchInflowStoreContext = function (id, e) { MdiShell.switchStoreContext(id, e); };

        document.addEventListener('DOMContentLoaded', function () {
            MdiShell.init();
        });
    }

    /* ==========================================================================
       EMBEDDED IFRAME CLIENT (Runs inside each tab)
       ========================================================================== */
    else {
        document.documentElement.classList.add('is-embedded');
        document.body.classList.add('inflow-embedded');

        // Proxy commands to parent MDI Shell
        window.inflowMdi = {
            openTab: function (url, title, type, forceNew) {
                if (url && url.includes('/logout')) {
                    if (window.top) window.top.location.href = url;
                    else window.location.href = url;
                    return;
                }
                if (window.top && window.top.inflowMdi) {
                    window.top.inflowMdi.openTab(url, title, type, forceNew);
                } else {
                    window.location.href = url;
                }
            },
            navigateOrOpenTab: function (url, title, type, forceNew, forceReload, callingTabId) {
                if (url && url.includes('/logout')) {
                    if (window.top) window.top.location.href = url;
                    else window.location.href = url;
                    return;
                }
                let detectedCaller = callingTabId || null;
                try {
                    if (!detectedCaller && window.frameElement) {
                        const vp = window.frameElement.closest('.inflow-tab-viewport');
                        if (vp && vp.id && vp.id.startsWith('viewport-')) {
                            detectedCaller = vp.id.replace('viewport-', '');
                        }
                    }
                } catch (e) {}
                if (window.top && window.top.inflowMdi) {
                    window.top.inflowMdi.navigateOrOpenTab(url, title, type, forceNew, forceReload, detectedCaller);
                } else {
                    window.location.href = url;
                }
            },
            transformTab: function (tabId, url, title, type, forceReload) {
                if (window.top && window.top.inflowMdi) {
                    window.top.inflowMdi.transformTab(tabId, url, title, type, forceReload);
                }
            },
            updateActiveTabMeta: function (url, title) {
                let callerTabId = null;
                try {
                    if (window.frameElement) {
                        const vp = window.frameElement.closest('.inflow-tab-viewport');
                        if (vp && vp.id && vp.id.startsWith('viewport-')) {
                            callerTabId = vp.id.replace('viewport-', '');
                        }
                    }
                } catch (e) {}
                if (window.top && window.top.inflowMdi && typeof window.top.inflowMdi.updateActiveTabMeta === 'function') {
                    window.top.inflowMdi.updateActiveTabMeta(url, title, callerTabId);
                }
            },
            switchStoreContext: function (branchId, e) {
                try {
                    sessionStorage.removeItem('inflow_so_search_query');
                    sessionStorage.removeItem('inflow_so_drawer_customer_search');
                    sessionStorage.removeItem('inflow_so_search_branch');
                    sessionStorage.removeItem('inflow_so_last_branch');
                    if (window.top && window.top !== window && window.top.sessionStorage) {
                        window.top.sessionStorage.removeItem('inflow_so_search_query');
                        window.top.sessionStorage.removeItem('inflow_so_drawer_customer_search');
                        window.top.sessionStorage.removeItem('inflow_so_search_branch');
                        window.top.sessionStorage.removeItem('inflow_so_last_branch');
                    }
                } catch (err) {}
                if (window.top && window.top.inflowMdi && typeof window.top.inflowMdi.switchStoreContext === 'function') {
                    window.top.inflowMdi.switchStoreContext(branchId, e);
                } else {
                    window.top.location.href = (branchId == 0 ? '/branches/switch/0' : '/branches/switch/' + branchId);
                }
            },
            closeActiveTab: function () {
                if (window.top && window.top.inflowMdi) {
                    window.top.inflowMdi.closeActiveTab();
                } else {
                    window.location.href = '/';
                }
            },
            switchTab: function (id) {
                if (window.top && window.top.inflowMdi) {
                    window.top.inflowMdi.switchTab(id);
                }
            }
        };

        window.openInTab = window.inflowMdi.openTab;
        window.closeInflowTab = window.inflowMdi.closeActiveTab;
        window.switchInflowStoreContext = window.inflowMdi.switchStoreContext;
        window.initInflowTabs = function () { };

        // Global Navigation Link Interceptor for Embedded Tabs
        // Enforces:
        // 1. Homepage tab transforms into selected category below (NO new tab)
        // 2. Same-category navigation navigates/transforms current tab in-place (NO new tab)
        // 3. Cross-category navigation (e.g. Product -> Order History -> Sales Order) creates a new tab
        document.addEventListener('DOMContentLoaded', function () {
            // Immediately sync tab metadata on DOMContentLoaded so slow assets/fonts never leave stale tab text
            try {
                let callerTabId = null;
                if (window.frameElement) {
                    const vp = window.frameElement.closest('.inflow-tab-viewport');
                    if (vp && vp.id && vp.id.startsWith('viewport-')) {
                        callerTabId = vp.id.replace('viewport-', '');
                    }
                }
                if (callerTabId && window.top && window.top.inflowMdi && typeof window.top.inflowMdi.syncTabFromIframe === 'function') {
                    window.top.inflowMdi.syncTabFromIframe(callerTabId, window.location.pathname + window.location.search, document.title || '');
                }
            } catch (e) {}

            document.addEventListener('click', function (e) {
                const link = e.target.closest('a');
                if (!link) return;

                const href = link.getAttribute('href');
                if (!href || href.startsWith('javascript:') || href.startsWith('#')) return;
                if (link.getAttribute('target') === '_blank' || link.hasAttribute('download')) return;
                if (link.getAttribute('data-no-tab') === 'true' || link.classList.contains('sheet-tab-item') || link.closest('.sheet-tabs-container') || link.closest('.so-mobile-nav-bar')) return;
                if (href.includes('/export') || href.includes('/download') || href.includes('.xlsx') || href.includes('.pdf') || href.includes('.csv') || href.includes('.zip')) return;

                // If link already had custom handler that called preventDefault, don't re-handle
                if (e.defaultPrevented) return;

                // Handle store switcher links explicitly at top-window level
                if (href.includes('/branches/switch/')) {
                    e.preventDefault();
                    const match = href.match(/\/branches\/switch\/(\d+)/);
                    const branchId = match ? parseInt(match[1], 10) : 0;
                    if (window.top && window.top.inflowMdi && typeof window.top.inflowMdi.switchStoreContext === 'function') {
                        window.top.inflowMdi.switchStoreContext(branchId, e);
                    } else {
                        window.top.location.href = href;
                    }
                    return;
                }

                if (link.getAttribute('target') === '_top') {
                    return; // Let browser navigate top window naturally
                }

                const text = link.textContent.trim().replace(/^[+\s]+/u, '');
                const targetCategory = detectTypeFromUrl(href);

                const currentPath = window.location.pathname.toLowerCase();
                const isFromReport = currentPath.includes('/reports');
                const isFromProduct = currentPath.includes('/product');
                const isSalesOrder = (href.includes('/sales/') || targetCategory.startsWith('sales')) && !href.includes('/sales/export') && !href.includes('/sales/list');
                const isPurchaseOrder = (href.includes('/purchase/') || targetCategory === 'purchase') && !href.includes('/purchase/export') && !href.includes('/purchase/list');

                const forceNewTab = (isFromReport || isFromProduct) && (isSalesOrder || isPurchaseOrder);

                if (window.top && window.top.inflowMdi) {
                    e.preventDefault();
                    if (forceNewTab) {
                        const tabTitle = isSalesOrder ? (text.startsWith('SO') ? `Sales Order ${text}` : (text || 'Sales Order')) : (text.startsWith('PO') ? `PO ${text}` : (text || 'Purchase Order'));
                        window.top.inflowMdi.openTab(href, tabTitle, isSalesOrder ? 'sales' : 'purchase', true);
                    } else {
                        window.top.inflowMdi.navigateOrOpenTab(href, text, targetCategory);
                    }
                }
            });
        });
    }

    // Main Menu Drawer Toggle (Orb button)
    window.toggleInflowMainMenu = function (event) {
        if (event) event.stopPropagation();
        const menuOverlay = document.getElementById('inflowMainMenuOverlay');
        if (menuOverlay) {
            menuOverlay.classList.toggle('open');
        }
    };

    window.showMenuSection = function (sectionId) {
        document.querySelectorAll('.inflow-menu-cat').forEach(cat => {
            if (cat.getAttribute('data-target') === sectionId) {
                cat.classList.add('active');
            } else {
                cat.classList.remove('active');
            }
        });
        document.querySelectorAll('.inflow-submenu-content').forEach(pane => {
            if (pane.id === sectionId) {
                pane.classList.add('active');
            } else {
                pane.classList.remove('active');
            }
        });
    };

    // Legacy menu cleanup if present
    document.addEventListener('click', function (e) {
        const menuOverlay = document.getElementById('inflowMainMenuOverlay');
        if (menuOverlay && menuOverlay.classList.contains('open')) {
            const menuContent = menuOverlay.querySelector('.inflow-main-menu');
            if (menuContent && !menuContent.contains(e.target)) {
                menuOverlay.classList.remove('open');
            }
        }
    });

})();

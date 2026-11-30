import os
import sys
import types
import unittest
from datetime import date
from unittest.mock import patch

# Stub psycopg2 and openpyxl when running in lightweight local environments
if 'psycopg2' not in sys.modules:
    pg = types.ModuleType('psycopg2')
    pg_extras = types.ModuleType('psycopg2.extras')
    pg_pool = types.ModuleType('psycopg2.pool')

    class _DummyCursor:
        pass

    class _DummyPool:
        def __init__(self, *args, **kwargs):
            pass

    pg_extras.RealDictCursor = _DummyCursor
    pg_extras.execute_values = lambda *args, **kwargs: None
    pg_pool.ThreadedConnectionPool = _DummyPool
    pg.extras = pg_extras
    pg.pool = pg_pool
    pg.connect = lambda *args, **kwargs: None
    sys.modules['psycopg2'] = pg
    sys.modules['psycopg2.extras'] = pg_extras
    sys.modules['psycopg2.pool'] = pg_pool

if 'openpyxl' not in sys.modules:
    oxl = types.ModuleType('openpyxl')
    oxl_styles = types.ModuleType('openpyxl.styles')
    oxl_utils = types.ModuleType('openpyxl.utils')
    oxl.Workbook = object
    oxl.load_workbook = lambda *args, **kwargs: None
    oxl_styles.Font = object
    oxl_styles.PatternFill = object
    oxl_styles.Alignment = object
    oxl_styles.Border = object
    oxl_styles.Side = object
    oxl_utils.get_column_letter = lambda idx: 'A'
    sys.modules['openpyxl'] = oxl
    sys.modules['openpyxl.styles'] = oxl_styles
    sys.modules['openpyxl.utils'] = oxl_utils

if 'dateutil' not in sys.modules:
    du = types.ModuleType('dateutil')
    du_parser = types.ModuleType('dateutil.parser')
    du_parser.parse = lambda s, *a, **k: date(2026, 11, 29)
    du.parser = du_parser
    sys.modules['dateutil'] = du
    sys.modules['dateutil.parser'] = du_parser


class _AutoStubMeta(type):
    def __getattr__(cls, name):
        if name.startswith('__') and name.endswith('__'):
            raise AttributeError(name)
        return _AutoStubClass


class _AutoStubClass(metaclass=_AutoStubMeta):
    def __init__(self, *args, **kwargs):
        pass
    def __getattr__(self, name):
        if name.startswith('__') and name.endswith('__'):
            raise AttributeError(name)
        return _AutoStubClass


class _AutoStubModule(types.ModuleType):
    def __getattr__(self, name):
        if name.startswith('__') and name.endswith('__'):
            raise AttributeError(name)
        sub = sys.modules.get(f"{self.__name__}.{name}")
        if sub is not None:
            return sub
        return _AutoStubClass


for _mod_name in (
    'reportlab', 'reportlab.lib', 'reportlab.lib.pagesizes', 'reportlab.lib.styles',
    'reportlab.lib.units', 'reportlab.lib.colors', 'reportlab.lib.enums',
    'reportlab.platypus', 'reportlab.pdfbase', 'reportlab.pdfbase.ttfonts',
    'reportlab.pdfbase.pdfmetrics', 'reportlab.pdfgen', 'reportlab.pdfgen.canvas',
    'PIL', 'PIL.Image', 'PIL.ImageDraw', 'PIL.ImageFont'
):
    if _mod_name not in sys.modules:
        try:
            __import__(_mod_name)
        except ImportError:
            sys.modules[_mod_name] = _AutoStubModule(_mod_name)

ROOT_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), '..'))
if ROOT_DIR not in sys.path:
    sys.path.insert(0, ROOT_DIR)

with patch('database.init_db', return_value=None):
    from app import create_app


class ProvinceLabelStationTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        with patch('database.init_db', return_value=None):
            cls.app = create_app()
            cls.app.config['TESTING'] = True
            cls.app.config['SECRET_KEY'] = 'test-secret-key'

    def setUp(self):
        self.client = self.app.test_client()

    def _login_as(self, role='label_printer', branch_id=None, user_id=99, username='labelstaff'):
        with self.client.session_transaction() as sess:
            sess['user_id'] = user_id
            sess['username'] = username
            sess['display_name'] = 'Province Label Staff'
            sess['role'] = role
            sess['branch_id'] = branch_id
            sess['permissions'] = {'label_printer': True} if role == 'label_printer' else {}

    def test_label_printer_blocked_from_erp_pages_and_non_label_print(self):
        self._login_as(role='label_printer', branch_id=None)

        for blocked_path in ('/dashboard', '/settings', '/products', '/sales/new', '/sales/101/print?type=invoice'):
            resp = self.client.get(blocked_path, follow_redirects=False)
            self.assertEqual(resp.status_code, 302, f"Expected 302 redirect for {blocked_path}")
            self.assertIn('/delivery-labels', resp.headers.get('Location', ''))

        api_resp = self.client.get('/api/users')
        self.assertEqual(api_resp.status_code, 403)
        self.assertFalse(api_resp.get_json()['success'])

    def test_label_printer_can_open_station_page(self):
        self._login_as(role='label_printer', branch_id=None)

        branches_mock = [
            {'id': 1, 'code': 'STM', 'name': 'STM Toul Kork', 'color': '#EF4444', 'is_active': True, 'settings_json': None},
            {'id': 2, 'code': 'SK', 'name': 'SK Branch', 'color': '#10B981', 'is_active': True, 'settings_json': None},
        ]
        services_mock = [
            {'id': 1, 'name': 'Virak Buntham', 'code': 'VET', 'phone': '023 999 999'},
            {'id': 2, 'name': 'Capitol', 'code': 'CAPITOL', 'phone': '023 217 627'},
        ]

        def fake_query_all(sql, params=()):
            if 'FROM branches' in sql:
                return branches_mock
            if 'FROM delivery_services' in sql:
                return services_mock
            return []

        def fake_query_one(sql, params=()):
            if 'FROM companies' in sql:
                return {'name': 'Premium Packaging', 'phone': '010 264 731'}
            if 'FROM invoice_settings' in sql:
                return {'phone': '010 264 731 / 012 999 888'}
            return None

        with patch('routes.sales_orders.query_all', side_effect=fake_query_all), \
             patch('routes.sales_orders.query_one', side_effect=fake_query_one), \
             patch('app.query_all', side_effect=fake_query_all), \
             patch('app.query_one', side_effect=fake_query_one):
            resp = self.client.get('/delivery-labels')
            self.assertEqual(resp.status_code, 200)
            html = resp.get_data(as_text=True)
            self.assertIn('Province Delivery Label Station', html)
            self.assertIn('Virak Buntham', html)
            self.assertIn('DEFAULT_PRODUCT_COST = 30.00', html)
            self.assertNotIn('Back to ERP', html)

    def test_label_printer_search_orders_api(self):
        self._login_as(role='label_printer', branch_id=None)
        captured_sql = []
        captured_params = []

        def fake_query_one(sql, params=()):
            if 'SELECT COUNT(*)' in sql:
                captured_sql.append(sql)
                captured_params.append(params)
                return {'cnt': 1}
            return None

        def fake_query_all(sql, params=()):
            if 'FROM sales_orders so' in sql:
                captured_sql.append(sql)
                captured_params.append(params)
                return [{
                    'id': 501,
                    'order_number': 'STM-SO-000123',
                    'order_date': date(2026, 11, 29),
                    'status': 'OPEN',
                    'payment_status': 'UNPAID',
                    'branch_id': 1,
                    'branch_name': 'STM Toul Kork',
                    'branch_code': 'STM',
                    'branch_color': '#EF4444',
                    'customer_name': 'Pann Somaly',
                    'customer_phone': '078 226 660',
                    'customer_address': 'សៀមរាប',
                    'destination_province': 'Siem Reap',
                    'carrier': 'Virak Buntham',
                    'package_count': 3,
                    'delivery_notes': 'ឡានឈ្នួល',
                    'cod_amount': 256.0,
                    'total_amount': 256.0,
                    'paid_amount': 0.0,
                    'balance_due': 256.0,
                    'remarks': 'Fragile',
                    'created_by': 'veasna',
                    'item_count': 2,
                    'total_qty': 402
                }]
            return []

        with patch('routes.sales_orders.query_all', side_effect=fake_query_all):
            resp = self.client.get('/api/delivery-labels/orders?q=078.226-660&branch=branches')
            self.assertEqual(resp.status_code, 200)
            payload = resp.get_json()
            self.assertTrue(payload['success'])
            self.assertEqual(payload['total'], 1)
            self.assertEqual(payload['orders'][0]['order_number'], 'STM-SO-000123')
            self.assertEqual(payload['orders'][0]['package_count'], 3)
            self.assertIn('so.branch_id IS NOT NULL', captured_sql[0])
            self.assertIn('TRANSLATE(', captured_sql[0])
            self.assertIn('%078226660%', captured_params[0])

            # Multi-token search ignoring spaces, dots, and symbols
            captured_sql.clear()
            captured_params.clear()
            resp2 = self.client.get('/api/delivery-labels/orders?q=so.stm%20123')
            self.assertEqual(resp2.status_code, 200)
            self.assertIn('%sostm123%', captured_params[0])
            self.assertIn('%sostm%', captured_params[0])
            self.assertIn('%123%', captured_params[0])

    def test_label_printer_branch_lock_and_order_detail(self):
        # Locked to branch 2 -> denied on branch 1 order
        self._login_as(role='label_printer', branch_id=2)

        def fake_query_one(sql, params=()):
            if 'FROM sales_orders so' in sql:
                return {'id': 77, 'branch_id': 1, 'order_number': 'STM-SO-000077'}
            return None

        with patch('routes.sales_orders.query_one', side_effect=fake_query_one):
            resp = self.client.get('/api/delivery-labels/orders/77')
            self.assertEqual(resp.status_code, 403)

        # Unassigned (all branches) -> allowed on branch 1 order
        self._login_as(role='label_printer', branch_id=None)

        def fake_query_all(sql, params=()):
            if 'FROM delivery_services' in sql:
                return [{'id': 1, 'name': 'Virak Buntham', 'code': 'VET'}]
            if 'FROM sales_order_lines' in sql:
                return [{
                    'id': 1,
                    'line_num': 1,
                    'product_id': 10,
                    'product_name': '3500ml Box',
                    'product_sku': 'N3500G-CN',
                    'product_image_url': '',
                    'description': '',
                    'display_qty': 2,
                    'uom': 'cases',
                    'base_qty': 400,
                    'unit_price': 90.0,
                    'subtotal': 180.0
                }]
            return []

        with patch('routes.sales_orders.query_one', side_effect=fake_query_one), \
             patch('routes.sales_orders.query_all', side_effect=fake_query_all):
            resp = self.client.get('/api/delivery-labels/orders/77')
            self.assertEqual(resp.status_code, 200)
            data = resp.get_json()
            self.assertTrue(data['success'])
            self.assertEqual(len(data['lines']), 1)
            self.assertEqual(data['lines'][0]['product_sku'], 'N3500G-CN')

    def test_auto_detect_carrier_from_bill_keywords(self):
        from routes.sales_orders import _detect_carrier_from_order
        services = [
            {'id': 1, 'name': 'Virak Buntham', 'code': 'VET'},
            {'id': 2, 'name': 'Capitol', 'code': 'CAPITOL'},
            {'id': 3, 'name': 'J&T Express', 'code': 'JT'},
            {'id': 4, 'name': 'Taxi (ឡានឈ្នួល)', 'code': 'TAXI'},
            {'id': 5, 'name': 'KEX Express', 'code': 'KEX'},
            {'id': 6, 'name': 'Cambodia Post', 'code': 'POST'},
            {'id': 8, 'name': 'ZTO Express', 'code': ''},
            {'id': 9, 'name': 'Synata', 'code': ''},
        ]
        self.assertEqual(
            _detect_carrier_from_order({}, [{'product_sku': 'SYNATA', 'product_name': 'SYNATA/ស៊ីណាតា Express'}], services),
            'Synata'
        )
        self.assertEqual(
            _detect_carrier_from_order({}, [{'product_sku': 'VET', 'product_name': 'VET/វីវៈប៊ុនថាំ Virak Buntham'}], services),
            'Virak Buntham'
        )
        self.assertEqual(
            _detect_carrier_from_order({}, [{'product_sku': 'SKU-0134', 'product_name': 'J&T\u200b\u200b Express'}], services),
            'J&T Express'
        )
        self.assertEqual(
            _detect_carrier_from_order({}, [{'product_sku': 'Capitol', 'product_name': 'Capitol/កាពីតូល'}], services),
            'Capitol'
        )
        self.assertEqual(
            _detect_carrier_from_order({}, [{'product_sku': 'SKU-0127', 'product_name': 'ZTO'}], services),
            'ZTO Express'
        )
        self.assertEqual(
            _detect_carrier_from_order({'customer_address': 'បឹងឈូកបាត់ដំបងតាមឡានធំ'}, [], services),
            'Taxi (ឡានឈ្នួល)'
        )

    def test_label_printer_allowed_on_label_print_and_update_shipping(self):
        self._login_as(role='label_printer', branch_id=None)

        with patch('routes.sales_orders.query_one', return_value={'id': 501, 'branch_id': 1, 'order_number': 'STM-SO-000123'}), \
             patch('routes.sales_orders.execute', return_value=None) as mock_exec:
            resp = self.client.post('/sales/501/update-shipping', json={
                'carrier': 'Virak Buntham',
                'destination_province': 'Siem Reap',
                'customer_address': 'សៀមរាប',
                'package_count': 4,
                'delivery_notes': 'Call before delivery',
                'cod_amount': 120.5
            })
            self.assertEqual(resp.status_code, 200)
            self.assertTrue(resp.get_json()['success'])
            self.assertEqual(mock_exec.call_count, 1)


if __name__ == '__main__':
    unittest.main()

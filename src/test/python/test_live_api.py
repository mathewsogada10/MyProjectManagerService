"""Exercise a fresh disposable server; refuses installations already set up."""
import datetime
from contextlib import closing
import http.cookiejar
import io
import json
import os
import secrets
import sqlite3
import tempfile
import unittest
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path


class LiveApiTest(unittest.TestCase):
    def test_end_to_end(self):
        origin = os.environ.get('FINANCE_TEST_URL', 'http://127.0.0.1:18081')
        self.assertIn(urllib.parse.urlparse(origin).hostname, ('127.0.0.1', 'localhost'))
        client = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
        csrf = {}

        def request(path, method='GET', body=None, content_type='application/json', expected=200):
            data = json.dumps(body).encode() if isinstance(body, dict) else body
            headers = dict(csrf)
            if data is not None:
                headers['Content-Type'] = content_type
            req = urllib.request.Request(origin + '/api' + path, data=data, method=method, headers=headers)
            try:
                with client.open(req, timeout=60) as response:
                    status, payload = response.status, response.read()
            except urllib.error.HTTPError as error:
                status, payload = error.code, error.read()
            self.assertEqual(status, expected, (method, path, status, payload[:500]))
            return payload

        def session():
            data = json.loads(request('/auth/session'))
            csrf.clear()
            csrf[data['csrfHeaderName']] = data['csrfToken']
            return data

        self.assertTrue(session()['setupRequired'], 'Use a fresh disposable instance, not a saved workspace')
        request('/data', expected=401)
        password = secrets.token_urlsafe(24)
        request('/setup', 'POST', {'username': 'smoke-test-owner', 'password': password,
                                 'name': 'Disposable acceptance workspace', 'currency': 'USD', 'timezone': 'UTC'}, expected=201)
        request('/auth/login', 'POST', urllib.parse.urlencode({'username': 'smoke-test-owner', 'password': password}).encode(),
                'application/x-www-form-urlencoded', expected=204)
        self.assertTrue(session()['authenticated'])
        data = json.loads(request('/data'))
        today = datetime.datetime.now(datetime.timezone.utc).date().isoformat()
        project = json.loads(request('/projects', 'POST', {
            'projectType': 'EQUIPMENT_SERVICES', 'title': 'Tractor acceptance test', 'description': 'Disposable data',
            'startDate': today, 'reference': 'TRACTOR-TEST'}, expected=201))
        revenue_category = next(c for c in data['categories'] if c['entryType'] == 'REVENUE')
        expense_category = next(c for c in data['categories'] if c['entryType'] == 'EXPENSE')
        entry = {'projectId': project['recordId'], 'type': 'REVENUE', 'transactionDate': today,
                 'title': 'Tilling received', 'categoryId': revenue_category['recordId'], 'amount': '10000.00',
                 'currency': 'USD', 'quantity': '5', 'unit': 'ACRE', 'unitRate': '2000.00'}
        revenue = json.loads(request('/transactions', 'POST', entry, expected=201))
        request('/transactions', 'POST', {'projectId': project['recordId'], 'type': 'EXPENSE', 'transactionDate': today,
                'title': 'Insurance, service, driver and fuel', 'categoryId': expense_category['recordId'],
                'amount': '6500.00', 'currency': 'USD'}, expected=201)
        query = '?from=' + today + '&to=' + today + '&status=ONGOING&projectIds=' + project['recordId']
        report = json.loads(request('/report' + query))
        self.assertEqual((report['count'], report['revenue'], report['expenses'], report['netProfit']),
                         (2, '10000.00', '6500.00', '3500.00'))
        with zipfile.ZipFile(io.BytesIO(request('/exports/xlsx' + query))) as workbook:
            self.assertIn('xl/workbook.xml', workbook.namelist())
        self.assertTrue(request('/exports/pdf' + query + '&series=netProfit').startswith(b'%PDF'))
        request('/exports/pdf?series=', expected=400)

        def multipart(file, **fields):
            boundary = 'finance-' + secrets.token_hex(12)
            parts = []
            for name, value in fields.items():
                parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode())
            parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="transfer.bin"\r\nContent-Type: application/octet-stream\r\n\r\n'.encode())
            parts.extend((file, f'\r\n--{boundary}--\r\n'.encode()))
            return b''.join(parts), 'multipart/form-data; boundary=' + boundary

        for format in ('csv', 'sqlite'):
            transfer = request('/transfers/export?format=' + format)
            if format == 'csv':
                with zipfile.ZipFile(io.BytesIO(transfer)) as bundle:
                    self.assertEqual(set(bundle.namelist()), {'manifest.json', 'projects.csv', 'categories.csv', 'transactions.csv'})
            else:
                with tempfile.TemporaryDirectory() as temporary:
                    path = Path(temporary) / 'transfer.sqlite'
                    path.write_bytes(transfer)
                    with closing(sqlite3.connect(path)) as database:
                        payload = json.loads(database.execute("SELECT payload FROM transactions WHERE recordId=?", (revenue['recordId'],)).fetchone()[0])
                        self.assertEqual((payload['quantity'], payload['unitRate']), ('5', '2000.00'))
            body, content_type = multipart(transfer)
            preview = json.loads(request('/transfers/preview', 'POST', body, content_type))
            self.assertEqual(preview['counts']['conflict'], 0)
            body, content_type = multipart(transfer, choices='{}', adoptWorkspace='false')
            result = json.loads(request('/transfers/import', 'POST', body, content_type))
            self.assertEqual(result['created'] + result['updated'] + result['deleted'], 0)

        revenue['title'] = 'Changed title'
        request('/transactions/' + revenue['recordId'], 'PUT', revenue)
        request('/transactions/' + revenue['recordId'], 'PUT', revenue, expected=409)
        request('/auth/logout', 'POST', expected=204)
        request('/data', expected=401)


if __name__ == '__main__':
    unittest.main()

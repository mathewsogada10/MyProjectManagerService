"""Browser acceptance against a fresh disposable combined-image installation."""
import datetime
import json
import os
import re
import secrets
import subprocess
import unittest
import urllib.request
from pathlib import Path
from playwright.sync_api import sync_playwright, expect


class WebUiTest(unittest.TestCase):
    def test_project_ledger_reports_settings_and_transfers(self):
        origin = os.environ.get('FINANCE_BROWSER_URL', 'http://127.0.0.1:18082')
        self.assertRegex(origin, r'^http://(?:127\.0\.0\.1|localhost):\d+$')
        with urllib.request.urlopen(origin + '/api/auth/session') as response:
            self.assertTrue(json.load(response)['setupRequired'], 'Use a fresh disposable installation')
        output = Path(__file__).resolve().parents[3] / 'target' / 'browser'
        output.mkdir(parents=True, exist_ok=True)
        password = secrets.token_urlsafe(24)
        today_date = datetime.datetime.now(datetime.timezone.utc).date()
        today = today_date.isoformat()
        previous_month = (today_date.replace(day=1) - datetime.timedelta(days=1)).replace(day=1)
        chart_start = (previous_month - datetime.timedelta(days=1)).replace(day=1).isoformat()
        with sync_playwright() as playwright:
            browser = playwright.chromium.launch(channel=os.environ.get('FINANCE_BROWSER_CHANNEL', 'msedge'), headless=True)
            page = browser.new_page(viewport={'width': 1440, 'height': 1000}, accept_downloads=True)
            page.set_default_timeout(20000)
            errors = []
            page.on('pageerror', lambda error: errors.append(str(error)))
            page.on('dialog', lambda dialog: dialog.accept())
            try:
                page.goto(origin, wait_until='networkidle')
                page.get_by_label('Username', exact=True).fill('browser-test-owner')
                page.get_by_label('Password', exact=True).fill(password)
                page.get_by_label('Confirm password', exact=True).fill(password)
                page.get_by_label('Workspace name', exact=True).fill('Browser acceptance workspace')
                page.get_by_label('Currency (ISO)', exact=True).fill('USD')
                page.get_by_label('IANA timezone', exact=True).fill('UTC')
                page.get_by_role('button', name='Create workspace', exact=True).click()
                expect(page.get_by_role('region', name='Save recovery codes')).to_be_visible()
                setup_codes = page.locator('.recovery-code-list code').all_text_contents()
                self.assertEqual(len(setup_codes), 8)
                with page.expect_download() as downloading:
                    page.get_by_role('button', name='Download recovery codes', exact=True).click()
                downloaded = Path(downloading.value.path()).read_text(encoding='utf-8')
                self.assertTrue(all(code in downloaded for code in setup_codes), 'Download must contain every issued code')
                self.assertIn('Username: browser-test-owner', downloaded)
                expect(page.get_by_role('button', name='Continue', exact=True)).to_be_disabled()
                page.get_by_role('checkbox', name='I have saved my recovery codes somewhere safe.', exact=True).check()
                page.get_by_role('button', name='Continue', exact=True).click()
                expect(page.get_by_role('button', name='Sign in', exact=True)).to_be_visible()
                self.sign_in(page, password)

                page.get_by_role('button', name='Projects', exact=True).click()
                page.get_by_role('button', name='New project', exact=True).click()
                dialog = page.get_by_role('dialog')
                dialog.get_by_label('Project title', exact=True).fill('Tractor browser test')
                dialog.get_by_label('Project type', exact=True).select_option('EQUIPMENT_SERVICES')
                dialog.get_by_label('Start date', exact=True).fill(today)
                dialog.get_by_role('button', name='Create project', exact=True).click()
                expect(dialog).not_to_be_visible()
                expect(page.get_by_text('Tractor browser test', exact=True).first).to_be_visible()

                page.get_by_role('button', name='Financial ledger', exact=True).click()
                page.get_by_role('button', name='Revenue', exact=True).click()
                dialog = page.get_by_role('dialog')
                dialog.get_by_label('Project', exact=True).select_option(label='Tractor browser test')
                dialog.get_by_label('Transaction date', exact=True).fill(today)
                dialog.get_by_label('Entry title', exact=True).fill('Tilling five acres')
                dialog.get_by_label('Category', exact=True).select_option(label='Equipment services')
                dialog.get_by_role('checkbox', name=re.compile('Calculate service revenue')).check()
                dialog.get_by_label('Quantity', exact=True).fill('5')
                dialog.get_by_label('Unit', exact=True).select_option('ACRE')
                dialog.get_by_label('Rate (USD)', exact=True).fill('2000')
                dialog.get_by_role('checkbox', name=re.compile('money has actually been received')).check()
                dialog.get_by_role('button', name='Record revenue', exact=True).click()
                expect(dialog).not_to_be_visible()
                expect(page.get_by_text('Tilling five acres', exact=True)).to_be_visible()

                page.get_by_role('button', name='Expense', exact=True).click()
                dialog = page.get_by_role('dialog')
                dialog.get_by_label('Project', exact=True).select_option(label='Tractor browser test')
                dialog.get_by_label('Transaction date', exact=True).fill(today)
                dialog.get_by_label('Entry title', exact=True).fill('Fuel and operating costs')
                dialog.get_by_label('Category', exact=True).select_option(label='Fuel')
                dialog.get_by_label('Amount (USD)', exact=True).fill('6500')
                dialog.get_by_role('checkbox', name=re.compile('money has actually been paid')).check()
                dialog.get_by_role('button', name='Record expense', exact=True).click()
                expect(dialog).not_to_be_visible()

                page.get_by_role('button', name='Overview', exact=True).click()
                expect(page.get_by_text('3,500.00', exact=False).first).to_be_visible()
                page.get_by_label('From', exact=True).fill(chart_start)
                page.get_by_label('Through', exact=True).fill(today)
                chart = page.get_by_role('group', name=re.compile('^Monthly cash flow'))
                expect(chart.locator('polyline')).to_have_count(3)
                expect(chart.locator('.monthly-point')).to_have_count(9)
                for name in ('Revenue', 'Expenses', 'Net profit'):
                    line = chart.locator(f'[aria-label="{name} monthly line"] polyline')
                    points = [list(map(float, point.split(','))) for point in line.get_attribute('points').split()]
                    self.assertEqual(len(points), 3)
                    self.assertEqual(points[0][1], points[1][1], 'Empty months must stay at zero')
                    self.assertLess(points[2][1], points[1][1], 'Current-month cash must rise above zero')
                    self.assertNotEqual(line.evaluate('(line) => getComputedStyle(line).stroke'), 'none')
                    self.assertEqual(line.evaluate('(line) => getComputedStyle(line).fill'), 'none')
                page.get_by_label('Lifecycle', exact=True).select_option('ENDED')
                expect(page.get_by_text('3,500.00', exact=False)).to_have_count(0)
                page.get_by_label('Lifecycle', exact=True).select_option('ONGOING')
                expect(page.get_by_text('3,500.00', exact=False).first).to_be_visible()
                page.get_by_role('checkbox', name='Revenue', exact=True).uncheck()
                page.get_by_role('checkbox', name='Expenses', exact=True).uncheck()
                expect(chart.locator('polyline')).to_have_count(1)
                with page.expect_download() as downloading:
                    page.get_by_role('button', name='PDF report', exact=True).click()
                pdf = output / 'ui-profit-only.pdf'
                downloading.value.save_as(pdf)
                self.assertTrue(pdf.read_bytes().startswith(b'%PDF'))
                page.get_by_role('checkbox', name='Net profit', exact=True).uncheck()
                expect(page.get_by_role('button', name='PDF report', exact=True)).to_be_disabled()
                for name in ('Revenue', 'Expenses', 'Net profit'):
                    page.get_by_role('checkbox', name=name, exact=True).check()
                with page.expect_download() as downloading:
                    page.get_by_role('button', name='Excel', exact=True).click()
                downloading.value.save_as(output / 'ui-records.xlsx')
                page.screenshot(path=str(output / 'dashboard-desktop.png'), full_page=True)

                page.get_by_role('button', name='Settings', exact=True).click()
                page.get_by_role('radio', name=re.compile('^Dark')).check()
                page.reload(wait_until='networkidle')
                page.get_by_role('button', name='Settings', exact=True).click()
                expect(page.get_by_role('radio', name=re.compile('^Dark'))).to_be_checked()
                page.get_by_role('radio', name=re.compile('^System')).check()
                expect(page.get_by_text('8 unused recovery codes remaining.', exact=True)).to_be_visible()
                page.get_by_label('Current password', exact=True).fill(password)
                page.get_by_role('button', name='Generate new recovery codes', exact=True).click()
                expect(page.get_by_role('region', name='Save recovery codes')).to_be_visible()
                recovery_codes = page.locator('.recovery-code-list code').all_text_contents()
                self.assertEqual(len(recovery_codes), 8)
                self.assertTrue(set(setup_codes).isdisjoint(recovery_codes), 'Rotation must replace the entire set')
                page.get_by_role('checkbox', name='I have saved my recovery codes somewhere safe.', exact=True).check()
                page.get_by_role('button', name='Continue', exact=True).click()

                page.get_by_role('button', name='Data transfers', exact=True).click()
                with page.expect_download() as downloading:
                    page.get_by_role('button', name='Download CSV ZIP', exact=True).click()
                transfer = output / 'ui-transfer.zip'
                downloading.value.save_as(transfer)
                with page.expect_download() as downloading:
                    page.get_by_role('button', name='Download SQLite', exact=True).click()
                downloading.value.save_as(output / 'ui-transfer.sqlite')
                page.get_by_label('Transfer file', exact=True).set_input_files(transfer)
                page.get_by_role('button', name='Preview file', exact=True).click()
                expect(page.get_by_role('checkbox', name=re.compile('reviewed the changes'))).to_be_visible()
                page.get_by_role('checkbox', name=re.compile('reviewed the changes')).check()
                page.get_by_role('button', name='Import selected state', exact=True).click()
                expect(page.get_by_text(re.compile('Import complete', re.I))).to_be_visible()

                page.get_by_role('button', name='Overview', exact=True).click()
                expect(page.get_by_text('3,500.00', exact=False).first).to_be_visible()
                page.set_viewport_size({'width': 390, 'height': 844})
                self.assertLessEqual(page.evaluate('document.documentElement.scrollWidth'), 390)
                page.screenshot(path=str(output / 'dashboard-mobile.png'), full_page=True)
                self.assertEqual(errors, [], 'Browser JavaScript errors')

                page.set_viewport_size({'width': 1440, 'height': 1000})
                other_session = browser.new_page()
                other_session.goto(origin, wait_until='networkidle')
                self.sign_in(other_session, password)
                page.get_by_role('button', name='Sign out', exact=True).click()
                page.get_by_role('button', name='Forgot password?', exact=True).click()
                page.get_by_label('Username', exact=True).fill('browser-test-owner')
                page.get_by_label('Recovery code', exact=True).fill(setup_codes[0])
                new_password = secrets.token_urlsafe(24)
                page.get_by_label('New password', exact=True).fill(new_password)
                page.get_by_label('Confirm new password', exact=True).fill(new_password)
                page.get_by_role('button', name='Reset password', exact=True).click()
                expect(page.get_by_role('alert')).to_contain_text('Recovery failed')
                page.get_by_label('Recovery code', exact=True).fill(recovery_codes[0])
                page.get_by_role('button', name='Reset password', exact=True).click()
                expect(page.get_by_role('status')).to_contain_text('Password reset.')
                other_session.get_by_role('button', name='Refresh all records', exact=True).click()
                expect(other_session.get_by_role('heading', name='Welcome back.', exact=True)).to_be_visible()
                other_session.close()
                page.get_by_role('button', name='Continue to sign in', exact=True).click()
                self.sign_in(page, new_password)
                expect(page.get_by_text('3,500.00', exact=False).first).to_be_visible()
                page.get_by_role('button', name='Settings', exact=True).click()
                expect(page.get_by_text('7 unused recovery codes remaining.', exact=True)).to_be_visible()
                page.screenshot(path=str(output / 'recovery-settings.png'), full_page=True)
                password = new_password
                self.assertEqual(errors, [], 'Browser JavaScript errors after recovery')

                if os.environ.get('FINANCE_TEST_BACKUP') == '1':
                    self.verify_container_backup(page, password, output)
            except Exception:
                page.screenshot(path=str(output / 'failure.png'), full_page=True, mask=[page.locator('.recovery-code-list')])
                body = re.sub(r'[A-F0-9]{8}(?:-[A-F0-9]{8}){3}', '[RECOVERY CODE REDACTED]', page.locator('body').inner_text())
                print('Browser state at failure:\n' + body.encode('ascii', errors='backslashreplace').decode('ascii'))
                print('Labels: ' + json.dumps(page.locator('label').all_text_contents(), ensure_ascii=True))
                raise
            finally:
                browser.close()

    def sign_in(self, page, password):
        page.get_by_label('Username', exact=True).fill('browser-test-owner')
        page.get_by_label('Password', exact=True).fill(password)
        page.get_by_role('button', name='Sign in', exact=True).click()
        expect(page.get_by_role('button', name='Overview', exact=True)).to_be_visible()

    def verify_container_backup(self, page, password, output):
        def docker(*arguments):
            subprocess.run(['docker', *arguments], check=True, capture_output=True, text=True)

        docker('stop', 'project-finance-browser-985d5793')
        docker('run', '--rm', '--mount', 'type=volume,source=project-finance-browser-985d5793,target=/data,readonly',
               '--mount', f'type=bind,source={output},target=/backup', 'alpine:3.21', 'tar', '-czf', '/backup/acceptance-data.tgz', '-C', '/data', '.')
        existing = subprocess.run(['docker', 'volume', 'inspect', 'project-finance-restore-985d5793'], capture_output=True)
        self.assertNotEqual(existing.returncode, 0, 'Refuse to overwrite an existing restore volume')
        docker('volume', 'create', 'project-finance-restore-985d5793')
        docker('run', '--rm', '--mount', 'type=volume,source=project-finance-restore-985d5793,target=/data',
               '--mount', f'type=bind,source={output},target=/backup,readonly', 'alpine:3.21', 'sh', '-c',
               'test -z "$(ls -A /data)" && tar -xzf /backup/acceptance-data.tgz -C /data')
        docker('run', '-d', '--name', 'project-finance-restore-985d5793', '-p', '127.0.0.1:18083:8080',
               '--mount', 'type=volume,source=project-finance-restore-985d5793,target=/data', 'project-finance:1.0')
        subprocess.run(['curl.exe', '--silent', '--retry', '30', '--retry-delay', '2', '--retry-all-errors', '--fail',
                        '--output', 'NUL', 'http://127.0.0.1:18083/api/auth/session'], check=True)
        page.set_viewport_size({'width': 1440, 'height': 1000})
        page.goto('http://127.0.0.1:18083', wait_until='networkidle')
        self.sign_in(page, password)
        expect(page.get_by_text('3,500.00', exact=False).first).to_be_visible()
        page.get_by_role('button', name='Financial ledger', exact=True).click()
        expect(page.get_by_text('Tilling five acres', exact=True)).to_be_visible()
        expect(page.get_by_text('Fuel and operating costs', exact=True)).to_be_visible()
        page.screenshot(path=str(output / 'restored-data.png'), full_page=True)
        (output / 'acceptance-data.tgz').unlink()


if __name__ == '__main__':
    unittest.main()

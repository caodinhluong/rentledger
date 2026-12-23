import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
import { chromium } from 'playwright';

const API_URL = (process.env.E2E_API_URL || 'http://localhost:8081').replace(/\/$/, '');
const WEB_URL = (process.env.E2E_WEB_URL || 'http://localhost:5174').replace(/\/$/, '');

function resolveChromium(): string | undefined {
  return [
    process.env.CHROMIUM_EXECUTABLE_PATH,
    '/usr/bin/chromium',
    '/usr/bin/chromium-browser',
    '/usr/bin/google-chrome',
  ]
    .filter((p): p is string => Boolean(p))
    .find((p) => existsSync(p));
}

async function waitForHttp(url: string, timeoutMs = 30_000): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const res = await fetch(url);
      if (res.ok) return;
    } catch {
      // retry
    }
    await new Promise((r) => setTimeout(r, 400));
  }
  throw new Error(`Timed out waiting for ${url}`);
}

async function run() {
  await waitForHttp(`${API_URL}/health`);
  await waitForHttp(WEB_URL);

  const browser = await chromium.launch({
    headless: true,
    executablePath: resolveChromium(),
    args: ['--no-sandbox', '--disable-setuid-sandbox'],
  });

  try {
    const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
    const page = await ctx.newPage();

    console.log('[E2E 1/3] Tenant RBAC Unit Isolation (P302 only) -> Switch to Landlord Demo...');
    await page.goto(WEB_URL, { waitUntil: 'networkidle' });
    await page.getByRole('button', { name: /Tenant Demo \(P302\)/i }).click();
    await page.getByTestId('tenant-isolation-badge').waitFor({ timeout: 15_000 });
    await page.getByTestId('vietqr-img').waitFor({ timeout: 15_000 });

    const tenantInvoiceCount = await page.getByTestId('invoice-row').count();
    assert.equal(tenantInvoiceCount, 1, 'Tenant P302 must only see their 1 assigned invoice');
    assert.equal(
      await page.getByRole('button', { name: /Reconciliation Queue/i }).count(),
      0,
      'Tenant must not see Accountant Reconciliation Queue tab',
    );

    // Sign out -> Sign in as Landlord Demo
    await page.getByRole('button', { name: 'Sign out' }).click();
    await page.getByRole('button', { name: /Landlord Demo/i }).click();
    await page.getByTestId('trial-balance-pill').waitFor({ timeout: 15_000 });
    const landlordInvoiceCount = await page.getByTestId('invoice-row').count();
    assert.ok(landlordInvoiceCount >= 6, `Landlord should see all seeded invoices, saw ${landlordInvoiceCount}`);
    console.log('  -> PASS: Tenant P302 isolation & Landlord RBAC verified.');

    console.log('[E2E 2/3] Issue EVN Bill -> Canvas VietQR -> 50% Partial -> Overpay (+300k Acc 2100) -> Replay Dedup...');
    await page.getByRole('button', { name: /Issue Monthly Bill/i }).click();
    await page.getByRole('button', { name: /Calculate EVN Tiers, Generate VietQR/i }).click();
    await page.getByTestId('vietqr-img').waitFor({ timeout: 15_000 });

    // Pay 50% Partial (updates QR)
    await page.getByRole('button', { name: /Pay 50% Partial/i }).click();
    await page.waitForFunction(
      () => document.querySelector('[data-testid="last-recon-banner"]')?.textContent?.includes('RECONCILED_PARTIAL'),
      { timeout: 10_000 },
    );

    // Overpay +300k (credits Account 2100)
    await page.getByRole('button', { name: /Overpay \+300k/i }).click();
    await page.waitForFunction(
      () => document.querySelector('[data-testid="last-recon-banner"]')?.textContent?.includes('RECONCILED_OVERPAID'),
      { timeout: 10_000 },
    );

    // Replay Last Tx -> MUST report deduplicated=true!
    await page.getByRole('button', { name: /Replay Last Tx/i }).click();
    await page.waitForFunction(
      () => document.querySelector('[data-testid="last-recon-banner"]')?.textContent?.includes('deduplicated=true'),
      { timeout: 10_000 },
    );
    console.log('  -> PASS: EVN Bill, Dynamic VietQR, Partial, Overpayment (Acc 2100), and Idempotent Replay verified.');

    console.log('[E2E 3/3] Unmatched Queue Manual Match -> Void Invoice Reversal -> Balanced Trial Balance & CSV Export...');
    await page.getByRole('button', { name: /Send Unmatched Transfer/i }).click();
    await page.waitForFunction(
      () => document.querySelector('[data-testid="last-recon-banner"]')?.textContent?.includes('outcome=UNMATCHED'),
      { timeout: 10_000 },
    );

    // Switch to Reconciliation Queue & manually match the first unmatched event!
    await page.getByRole('button', { name: /Reconciliation Queue/i }).click();
    await page.getByTestId('unmatched-event-row').first().waitFor({ timeout: 10_000 });
    await page.getByRole('button', { name: /Match & Post Journal/i }).first().click();
    await page.getByTestId('manual-match-notice').waitFor({ timeout: 10_000 });

    // Switch back to Invoices, filter UNPAID, select first UNPAID invoice, and Void via Reversal JE!
    await page.getByRole('button', { name: /Invoices & VietQR/i }).click();
    await page.getByRole('button', { name: 'UNPAID', exact: true }).click();
    await page.getByTestId('invoice-row').first().click();
    await page.getByRole('button', { name: /Void Invoice \(Reversal JE\)/i }).click();
    await page.getByText(/Voided RL/i).waitFor({ timeout: 10_000 });

    // Switch to Double-Entry Ledger & Audit -> Verify BALANCED (DR = CR) & valid CSV export!
    await page.getByRole('button', { name: /Double-Entry Ledger & Audit/i }).click();
    const tbPill = await page.getByTestId('trial-balance-pill').textContent();
    assert.ok(tbPill && tbPill.includes('BALANCED (DR = CR)'), `Trial balance must stay balanced, got: ${tbPill}`);
    await page.getByText('INVOICE_VOIDED').first().waitFor({ timeout: 10_000 });

    const csvOk = await page.evaluate(async (apiUrl) => {
      const tok = localStorage.getItem('rentledger_access_token');
      const bRes = await fetch(`${apiUrl}/v1/buildings`, { headers: { Authorization: `Bearer ${tok}` } });
      const bJson = (await bRes.json()) as { buildings: Array<{ id: string }> };
      const bId = bJson.buildings[0]!.id;
      const csvRes = await fetch(`${apiUrl}/v1/buildings/${bId}/ledger.csv`, {
        headers: { Authorization: `Bearer ${tok}` },
      });
      const text = await csvRes.text();
      return csvRes.ok && text.includes('BALANCED=true') && text.includes('INVOICE_VOIDED');
    }, API_URL);
    assert.equal(csvOk, true, 'CSV General Ledger export must return BALANCED=true');

    await ctx.close();
    console.log('  -> PASS: Manual Match, Void Reversal JE, 7-Account Balanced Trial Balance & CSV verified!');
    console.log('\n[RENTLEDGER E2E ALL 3 REAL BROWSER JOURNEYS PASSED!]');
  } finally {
    await browser.close();
  }
}

run().catch((err) => {
  console.error('[RENTLEDGER E2E FAILED]', err);
  process.exit(1);
});

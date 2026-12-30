import assert from 'node:assert/strict';
import { createHmac } from 'node:crypto';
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

    console.log('[E2E 1/8] Tenant RBAC Unit Isolation (P302 only) -> Switch to Landlord Demo...');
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

    console.log('[E2E 2/8] Issue EVN Bill -> Canvas VietQR -> 50% Partial -> Overpay (+300k Acc 2100) -> Replay Dedup...');
    await page.getByRole('button', { name: /Issue Monthly Bill/i }).click();
    const p101 = page.getByLabel('Apartment Lease').locator('option').filter({ hasText: 'P101' });
    await page.getByLabel('Apartment Lease').selectOption(await p101.getAttribute('value'));
    await page.getByLabel(/Billing Period/i).fill('2027-01');
    for (const [meter, used] of [[/New Electricity Meter/i, 245], [/New Water Meter/i, 9]] as const) {
      const field = page.getByLabel(meter);
      const before = Number((await field.getAttribute('min')) ?? 'NaN');
      assert.equal(await field.inputValue(), '', 'Nobody has read the meter yet');
      await field.fill(String(before + used));
    }
    await page.getByRole('button', { name: /Calculate Electricity Tiers, Generate VietQR/i }).click();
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

    console.log('[E2E 3/8] Unmatched Queue Manual Match -> Void Invoice Reversal -> Balanced Trial Balance & CSV Export...');
    await page.getByRole('button', { name: /Send Unmatched Transfer/i }).click();
    await page.waitForFunction(
      () => document.querySelector('[data-testid="last-recon-banner"]')?.textContent?.includes('outcome=UNMATCHED'),
      { timeout: 10_000 },
    );

    // Switch to Reconciliation Queue & manually match the first unmatched event!
    await page.getByRole('button', { name: /Reconciliation Queue/i }).click();
    await page.getByTestId('unmatched-event-row').first().waitFor({ timeout: 10_000 });
    // Nothing is chosen in advance. The first choice is wrong and gets undone
    const match = page.getByRole('button', { name: /Match & Post Journal/i }).first();
    assert.equal(await match.isDisabled(), true, 'No invoice may be chosen in advance');
    // The seeded transfer says "PHONG 202" and has no code
    const seeded = page.getByTestId('unmatched-event-row').filter({ hasText: 'PHONG 202' });
    await seeded.getByTestId('suggestions').getByRole('button', { name: /P202.*room/ }).click();
    assert.match((await seeded.locator('select option:checked').textContent()) ?? '', /P202/);
    const pickAndMatch = async () => {
      await page.getByTestId('unmatched-event-row').first().locator('select').selectOption({ index: 1 });
      await match.click();
      await page.getByTestId('manual-match-notice').waitFor({ timeout: 10_000 });
      return /-> (RL\w+)/.exec((await page.getByTestId('manual-match-notice').textContent()) ?? '')?.[1] ?? '';
    };
    const waitingBefore = await page.getByTestId('unmatched-event-row').count();
    const wrongInvoice = await pickAndMatch();
    await page.getByRole('button', { name: /Invoices & VietQR/i }).click();
    await page.getByTestId('invoice-row').filter({ hasText: wrongInvoice }).click();
    await page.getByRole('button', { name: /Not for this invoice/i }).first().click();
    await page.getByLabel(/Why it is not for this invoice/i).fill('another room');
    await page.getByRole('button', { name: /Put it back in the queue/i }).click();
    await page.getByText(/waits in the Reconciliation Queue again/i).waitFor({ timeout: 10_000 });
    await page.getByRole('button', { name: /Reconciliation Queue/i }).first().click();
    // The notice is there before the list has been loaded again
    await page.getByTestId('unmatched-event-row').nth(waitingBefore - 1).waitFor({ timeout: 10_000 });
    assert.equal(await page.getByTestId('unmatched-event-row').count(), waitingBefore, 'The transfer must wait again');
    await pickAndMatch();

    // Switch back to Invoices, filter UNPAID, select first UNPAID invoice, and Void via Reversal JE!
    await page.getByRole('button', { name: /Invoices & VietQR/i }).click();
    await page.getByRole('button', { name: 'UNPAID', exact: true }).click();
    await page.getByTestId('invoice-row').first().click();
    await page.getByRole('button', { name: /Void Invoice \(Reversal JE\)/i }).click();
    await page.getByText(/Voided RL/i).waitFor({ timeout: 10_000 });

    // The seeded invoice of P202 is five days late: 5% once, and not a second time today
    await page.getByRole('button', { name: 'ALL', exact: true }).click();
    await page.getByTestId('invoice-row').filter({ hasText: 'P202' }).last().click();
    await page.getByTestId('selected-due-date').filter({ hasText: '5 days late' }).waitFor({ timeout: 10_000 });
    await page.getByRole('button', { name: /Charge Late Fee/i }).click();
    await page.getByText(/Late fee on this invoice is now/i).waitFor({ timeout: 10_000 });
    assert.equal(await page.getByRole('button', { name: /Charge Late Fee/i }).count(), 0, 'The fee of today is charged once');

    // The other waiting transfer was not for the rent, and the overpaid 300k goes back to P101
    await page.getByRole('button', { name: /Reconciliation Queue/i }).click();
    await page.getByRole('button', { name: /Not for an invoice/i }).first().click();
    await page.getByLabel(/Why it is taken out/i).fill('sent back');
    await page.getByRole('button', { name: /Take it out of the ledger/i }).click();
    await page.getByTestId('manual-match-notice').filter({ hasText: 'sent back' }).waitFor({ timeout: 10_000 });
    await page.getByRole('button', { name: /Leases & Deposits/i }).click();
    await page.getByTestId('lease-card').filter({ hasText: 'P101' }).getByRole('button', { name: /Pay the credit back/i }).click();
    await page.getByRole('button', { name: /Book the repayment/i }).click();
    await page.getByTestId('lease-notice').filter({ hasText: 'Credit left: 0' }).waitFor({ timeout: 10_000 });

    // Switch to Double-Entry Ledger & Audit -> Verify BALANCED (DR = CR) & valid CSV export!
    await page.getByRole('button', { name: /Double-Entry Ledger & Audit/i }).click();
    const tbPill = await page.getByTestId('trial-balance-pill').textContent();
    assert.ok(tbPill && tbPill.includes('BALANCED (DR = CR)'), `Trial balance must stay balanced, got: ${tbPill}`);
    await page.getByText('INVOICE_VOIDED').first().waitFor({ timeout: 10_000 });

    assert.ok(tbPill.includes('matches invoices'), `The ledger must agree with the invoices, got: ${tbPill}`);

    const [csvFile] = await Promise.all([
      page.waitForEvent('download', { timeout: 10_000 }),
      page.getByRole('button', { name: /Export CSV/i }).click(),
    ]);
    assert.equal(csvFile.suggestedFilename(), 'rentledger-gl.csv');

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

    console.log('  -> PASS: Manual Match, Void Reversal JE, 8-Account Balanced Trial Balance & CSV verified!');

    console.log('[E2E 4/8] New Lease -> Invitation Code -> New Tenant sees only that lease...');
    const unit = `E${Date.now().toString().slice(-6)}`;
    await page.getByRole('button', { name: /Leases & Deposits/i }).click();
    const leaseForm = page.locator('form').filter({ hasText: 'Onboard New Apartment Lease' });
    await leaseForm.getByLabel('Unit Code').fill(unit);
    await leaseForm.getByLabel('Tenant Name').fill('E2E Tenant');
    await leaseForm.getByLabel('People in the unit').fill('1');
    await leaseForm.getByLabel('Electricity quota').selectOption('PER_PERSON');
    await leaseForm.getByLabel('Monthly Rent').fill('4500000');
    await leaseForm.getByLabel('Security Deposit').fill('4500000');
    await leaseForm.getByLabel('Electricity meter now').fill('1234');
    await leaseForm.getByLabel('Water meter now').fill('56');
    await leaseForm.getByRole('button', { name: /Create Lease/i }).click();
    await page
      .getByTestId('lease-card')
      .filter({ hasText: unit })
      .getByRole('button', { name: /Invite the tenant/i })
      .click();
    await page.getByTestId('lease-card').filter({ hasText: unit }).filter({ hasText: '1234 kWh · 56 m³' }).waitFor({ timeout: 10_000 });
    const code = await page.getByTestId('invitation-code').textContent({ timeout: 10_000 });

    // The deposit was typed wrong. The ledger follows the lease
    const card = page.getByTestId('lease-card').filter({ hasText: unit });
    await card.getByRole('button', { name: /Change the lease/i }).click();
    const change = page.getByTestId('lease-change-form');
    await change.getByLabel('Monthly Rent').fill('4600000');
    await change.getByLabel('Security Deposit').fill('4000000');
    await change.getByLabel(/Why the deposit/i).fill('typing error');
    await change.getByRole('button', { name: 'Save the lease' }).click();
    await page.getByTestId('lease-notice').filter({ hasText: `Changed ${unit}` }).waitFor({ timeout: 10_000 });
    await card.filter({ hasText: '4.600.000' }).filter({ hasText: '4.000.000' }).waitFor({ timeout: 10_000 });
    const pill = await page.getByTestId('trial-balance-pill').textContent();
    assert.ok(pill?.includes('matches invoices'), `The ledger must follow the deposit, got: ${pill}`);

    await page.getByRole('button', { name: 'Sign out' }).click();
    await page.getByRole('button', { name: /Register with a code/i }).click();
    await page.getByLabel(/Invitation code/i).fill(code ?? '');
    const fields = page.locator('form input');
    await fields.nth(0).fill('E2E Tenant');
    await fields.nth(1).fill(`${unit.toLowerCase()}@example.test`);
    await fields.nth(2).fill('a password for this test');
    await page.getByRole('button', { name: /Create Account/i }).click();
    await page.getByTestId('tenant-isolation-badge').filter({ hasText: unit }).waitFor({ timeout: 15_000 });
    assert.equal(await page.getByTestId('invoice-row').count(), 0, 'A new tenant must not see invoices of anybody else');

    // The landlord settles the lease. The tenant can still sign in, and enter the code of a next lease
    await page.getByRole('button', { name: 'Sign out' }).click();
    await page.getByRole('button', { name: /Landlord Demo/i }).click();
    await page.getByTestId('trial-balance-pill').waitFor({ timeout: 15_000 });
    await page.getByRole('button', { name: /Leases & Deposits/i }).click();
    await page
      .getByTestId('lease-card')
      .filter({ hasText: unit })
      .getByRole('button', { name: /Move-Out Deposit Settlement/i })
      .click();
    await page.getByLabel(/Damage \/ Cleaning/i).fill('0');
    await page.getByRole('button', { name: /Confirm Settlement/i }).click();
    await page.getByTestId('lease-notice').waitFor({ timeout: 10_000 });
    await page.getByRole('button', { name: 'Sign out' }).click();
    await page.getByRole('button', { name: 'Sign In', exact: true }).first().click();
    await fields.nth(0).fill(`${unit.toLowerCase()}@example.test`);
    await fields.nth(1).fill('a password for this test');
    await page.locator('form button[type=submit]').click();
    await page.getByRole('heading', { name: /no active lease/i }).waitFor({ timeout: 15_000 });

    console.log('  -> PASS: Invitation, the scope of a new tenant and the way to a next lease verified.');

    console.log('[E2E 5/8] New bank account -> on every open invoice...');
    await page.getByRole('button', { name: 'Sign out' }).click();
    await page.getByRole('button', { name: /Landlord Demo/i }).click();
    const oldQr = await page.getByTestId('vietqr-img').getAttribute('src', { timeout: 15_000 });
    await page.getByRole('button', { name: 'Building', exact: true }).click();
    const account = page.getByLabel('Account that tenants pay to');
    const before = await account.inputValue();
    const save = async (value: string) => {
      await account.fill(value);
      await page.getByRole('button', { name: 'Save the building' }).click();
      await page.getByTestId('building-notice').filter({ hasText: value }).waitFor({ timeout: 10_000 });
    };
    await save('5550001112223');
    const payloads = await page.evaluate(async (apiUrl) => {
      const headers = { Authorization: `Bearer ${localStorage.getItem('rentledger_access_token')}` };
      const { buildings } = (await (await fetch(`${apiUrl}/v1/buildings`, { headers })).json()) as { buildings: Array<{ id: string }> };
      const res = await fetch(`${apiUrl}/v1/buildings/${buildings[0]!.id}/overview`, { headers });
      const { invoices } = (await res.json()) as { invoices: Array<{ amountDueVnd: number; vietqrPayload: string }> };
      return invoices.filter((i) => i.amountDueVnd > 0).map((i) => i.vietqrPayload);
    }, API_URL);
    assert.ok(payloads.length > 0 && payloads.every((p) => p.includes('5550001112223')), 'Every open invoice must ask for the new account');
    await page.getByRole('button', { name: /Invoices & VietQR/i }).click();
    await page.waitForFunction((old) => {
      const src = document.querySelector('[data-testid="vietqr-img"]')?.getAttribute('src');
      return Boolean(src) && src !== old;
    }, oldQr);
    await page.getByRole('button', { name: 'Building', exact: true }).click();
    await save(before);
    console.log('  -> PASS: The new account is in every open QR code.');

    console.log('[E2E 6/8] The landlord closes an account -> its open window is signed out...');
    const theirs = await (await browser.newContext()).newPage();
    await theirs.goto(WEB_URL, { waitUntil: 'networkidle' });
    await theirs.locator('form input').nth(0).fill(`${unit.toLowerCase()}@example.test`);
    await theirs.locator('form input').nth(1).fill('a password for this test');
    await theirs.locator('form button[type=submit]').click();
    await theirs.getByRole('button', { name: 'Account', exact: true }).click();
    await theirs.getByLabel('Current password').fill('a password for this test');
    await theirs.getByLabel(/New password/).fill('the next password');
    await theirs.getByRole('button', { name: 'Change the password' }).click();
    await theirs.getByTestId('account-notice').filter({ hasText: 'changed' }).waitFor({ timeout: 10_000 });

    await page.getByRole('button', { name: 'Account', exact: true }).click();
    const person = page.getByTestId('account-row').filter({ hasText: `${unit.toLowerCase()}@example.test` });
    await person.getByRole('button', { name: 'Close', exact: true }).click();
    await person.getByRole('button', { name: 'Yes, close it' }).click();
    await page.getByTestId('account-notice').filter({ hasText: 'cannot sign in any more' }).waitFor({ timeout: 10_000 });
    await theirs.getByRole('button', { name: 'Change the password' }).waitFor();
    await theirs.getByLabel('Current password').fill('the next password');
    await theirs.getByLabel(/New password/).fill('one more password');
    await theirs.getByRole('button', { name: 'Change the password' }).click();
    await theirs.getByTestId('sign-in-notice').filter({ hasText: 'session has ended' }).waitFor({ timeout: 10_000 });
    console.log('  -> PASS: A new password works, and a closed account is out at once.');

    console.log('[E2E 7/8] Forgotten password -> the landlord makes a code -> a new password...');
    await person.getByRole('button', { name: 'Let them in again' }).click();
    await person.getByRole('button', { name: 'Forgot the password' }).click();
    const resetCode = await page.getByTestId('reset-code').locator('strong').textContent({ timeout: 10_000 });
    await theirs.getByRole('button', { name: 'Forgot the password?' }).click();
    await theirs.getByLabel('Reset code').fill(resetCode ?? '');
    await theirs.getByLabel(/New password/).fill('a remembered password');
    await theirs.getByRole('button', { name: 'Set the new password' }).click();
    await theirs.getByRole('button', { name: 'Sign out' }).click({ timeout: 15_000 });
    await theirs.locator('form input').nth(0).fill(`${unit.toLowerCase()}@example.test`);
    await theirs.locator('form input').nth(1).fill('a remembered password');
    await theirs.locator('form button[type=submit]').click();
    await theirs.getByRole('button', { name: 'Sign out' }).waitFor({ timeout: 15_000 });
    console.log('  -> PASS: The code of the landlord leads to a new password.');

    console.log('[E2E 8/8] The landlord connects SePay -> a transfer in its format pays an invoice, and the same code again the next one...');
    await page.getByRole('button', { name: 'Building', exact: true }).click();
    const accountNumber = await page.getByLabel('Account that tenants pay to').inputValue();
    await page.getByRole('button', { name: 'Connect SePay' }).click();
    const key = await page.getByTestId('sepay-key').locator('dd').textContent({ timeout: 10_000 });
    const hook = await page.getByTestId('sepay').locator('dd').first().textContent();
    const api = (path: string, body?: object) =>
      page.evaluate(
        async ([url, json]) => {
          const headers = { Authorization: `Bearer ${localStorage.getItem('rentledger_access_token')}`, 'Content-Type': 'application/json' };
          const res = await fetch(url!, json ? { method: 'POST', headers, body: json } : { headers });
          if (!res.ok) throw new Error(`${url}: ${res.status}`);
          return res.json();
        },
        [`${API_URL}${path}`, body && JSON.stringify(body)] as const,
      );
    const overview = async () => {
      const { buildings } = (await api('/v1/buildings')) as { buildings: Array<{ id: string }> };
      return (await api(`/v1/buildings/${buildings[0]!.id}/overview`)) as {
        invoices: Array<{ amountDueVnd: number; referenceCode: string; leaseId: string }>;
        leases: Array<{ id: string; active: boolean; lastElecMeter: number; lastWaterMeter: number }>;
      };
    };
    const isOpen = async (code: string) => (await overview()).invoices.some((i) => i.referenceCode === code && i.amountDueVnd > 0);
    const sendTransfer = async (id: number, code: string, transferAmount: number) => {
      const message = JSON.stringify({
        id, gateway: 'Vietcombank', transactionDate: '2027-01-05 11:08:33', accountNumber, subAccount: '', code: null,
        content: `${code} chuyen tien`, transferType: 'in', description: '', transferAmount, accumulated: 0, referenceCode: 'FT1',
      });
      const timestamp = String(Math.floor(Date.now() / 1000));
      const delivered = await fetch(hook!, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'X-SePay-Timestamp': timestamp,
          'X-SePay-Signature': `sha256=${createHmac('sha256', key!).update(`${timestamp}.${message}`).digest('hex')}`,
        },
        body: message,
      });
      assert.equal(await delivered.text(), '{"success":true}');
    };
    const { invoices, leases } = await overview();
    const target = invoices.find((i) => i.amountDueVnd > 0 && leases.some((l) => l.active && l.id === i.leaseId))!;
    await sendTransfer(Date.now(), target.referenceCode, target.amountDueVnd);
    await page.getByRole('button', { name: 'Check again' }).click();
    await page.getByText('Last message from SePay').waitFor({ timeout: 10_000 });
    assert.equal(await isOpen(target.referenceCode), false, 'The invoice must be paid');

    // The tenant uses the QR code of the paid invoice again: the money goes to the next month, and the landlord takes it back
    const lease = leases.find((l) => l.id === target.leaseId)!;
    const { invoice: next } = (await api('/v1/invoices', {
      leaseId: lease.id, billingPeriod: '2027-06', newElecMeter: lease.lastElecMeter + 10, newWaterMeter: lease.lastWaterMeter + 1, autoApplyCredit: false,
    })) as { invoice: { referenceCode: string; amountDueVnd: number } };
    await sendTransfer(Date.now() + 1, target.referenceCode, next.amountDueVnd);
    assert.equal(await isOpen(next.referenceCode), false, 'The next invoice must be paid');
    await page.reload();
    await page.getByRole('button', { name: /Invoices & VietQR/i }).click();
    await page.getByTestId('invoice-row').filter({ hasText: next.referenceCode }).click();
    await page.getByTestId('invoice-transfers').filter({ hasText: `left over from ${target.referenceCode}` }).waitFor({ timeout: 10_000 });
    await page.getByRole('button', { name: /Take Credit Back/i }).click();
    await page.getByText(/The credit is with the tenant again/i).waitFor({ timeout: 10_000 });
    assert.equal(await isOpen(next.referenceCode), true, 'The next invoice must be open again');
    console.log('  -> PASS: SePay is connected, its transfer paid the invoice, and the rest of another one paid the next.');

    await ctx.close();
    console.log('\n[RENTLEDGER E2E ALL 8 REAL BROWSER JOURNEYS PASSED!]');
  } finally {
    await browser.close();
  }
}

run().catch((err) => {
  console.error('[RENTLEDGER E2E FAILED]', err);
  process.exit(1);
});

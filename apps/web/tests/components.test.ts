import { afterEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import AuthGate from '../src/components/AuthGate.vue';
import ReconciliationQueue from '../src/components/ReconciliationQueue.vue';
import LeasesDepositView from '../src/components/LeasesDepositView.vue';
import ElectricityBreakdown from '../src/components/ElectricityBreakdown.vue';
import FirstSteps from '../src/components/FirstSteps.vue';
import BuildingForm from '../src/components/BuildingForm.vue';
import AccountPanel from '../src/components/AccountPanel.vue';
import SepayConnection from '../src/components/SepayConnection.vue';
import InvoiceTransfers from '../src/components/InvoiceTransfers.vue';
import { useRentStore } from '../src/stores/rentStore';
import { api, daysInMonth, tokenStore, type BankWebhookItem, type InvoiceItem, type LeaseItem } from '../src/api';

afterEach(() => {
  vi.restoreAllMocks();
  localStorage.clear();
});

const SAMPLE_LEASE: LeaseItem = {
  id: 'lease-1',
  buildingId: 'b-1',
  unitCode: 'P302',
  tenantName: 'Vu Thi Mai Anh',
  tenantPhone: '0988000106',
  occupants: 2,
  monthlyRentVnd: 5_000_000,
  securityDepositVnd: 5_000_000,
  lastElecMeter: 2030,
  lastWaterMeter: 108,
  creditBalanceVnd: 300_000,
  electricityQuota: 'HOUSEHOLD',
  active: true,
  status: 'ACTIVE',
  settledAt: null,
  version: 7,
};

const SAMPLE_INVOICE: InvoiceItem = {
  id: 'inv-1',
  kind: 'MONTHLY',
  buildingId: 'b-1',
  leaseId: 'lease-1',
  unitCode: 'P302',
  tenantName: 'Vu Thi Mai Anh',
  billingPeriod: '2026-12',
  referenceCode: 'RL202612P302ABCD',
  daysOccupied: 30,
  daysInMonth: 30,
  rentAmountVnd: 5_000_000,
  elecKwh: 430,
  elecAmountVnd: 1_073_000,
  elecVatVnd: 0,
  elecVatPercent: null,
  elecBreakdownJson: '[]',
  waterM3: 13,
  waterAmountVnd: 325_000,
  serviceFeeVnd: 300_000,
  lateFeeVnd: 0,
  creditAppliedVnd: 0,
  totalAmountVnd: 6_698_000,
  paidAmountVnd: 5_000_000,
  amountDueVnd: 1_698_000,
  status: 'PARTIALLY_PAID',
  vietqrPayload: '000201010212',
  issuedAt: '2026-12-01T00:00:00Z',
  dueDate: '2026-12-06',
  daysOverdue: 0,
  lateFeeChargeableVnd: 0,
  paidAt: null,
};

const SAMPLE_UNMATCHED: BankWebhookItem = {
  id: 'wh-1',
  externalTxId: 'FT202612UNM01',
  bankCode: 'TCB',
  amountVnd: 1_200_000,
  rawMemo: 'TCB EM ANH CHUYEN TIEN PHONG',
  extractedRefCode: null,
  outcome: 'UNMATCHED',
  overpaymentVnd: 0,
  receivedAt: '2026-12-10T00:00:00Z',
};

describe('Layer 2 — RentLedger v2 Vue 3 + Pinia Component Tests', () => {
  it('AuthGate performs 1-click Landlord Demo login and persists JWT tokens', async () => {
    setActivePinia(createPinia());
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      new Response(
        JSON.stringify({
          accessToken: 'jwt-access-1',
          refreshToken: 'jwt-refresh-1',
          user: {
            id: 'u-1',
            email: 'landlord@rentledger.dev',
            name: 'Building Landlord',
            role: 'LANDLORD',
            leaseId: null,
            unitCode: null,
          },
        }),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      ),
    );

    expect(mount(AuthGate, { props: { demo: false } }).text()).not.toContain('Demo');

    const wrapper = mount(AuthGate, { props: { demo: true } });
    const landlordBtn = wrapper.findAll('button').find((b) => b.text().includes('Landlord Demo'))!;
    await landlordBtn.trigger('click');
    await flushPromises();

    expect(fetchMock).toHaveBeenCalledWith(
      expect.stringContaining('/v1/auth/login'),
      expect.objectContaining({ method: 'POST' }),
    );
    expect(localStorage.getItem('rentledger_access_token')).toBe('jwt-access-1');
    expect(wrapper.emitted('authenticated')?.[0]?.[0]).toMatchObject({ role: 'LANDLORD' });
  });

  const answer = (body: unknown, status = 200) =>
    new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
  const sent = (mock: { mock: { calls: unknown[][] } }) => {
    const [url, init] = mock.mock.calls.at(-1) as [string, RequestInit];
    return { path: new URL(url).pathname, body: JSON.parse(String(init.body)) as unknown };
  };

  it('registers with an invitation code and shows why one is refused', async () => {
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(answer({ error: 'The invitation code is wrong' }, 400));
    const wrapper = mount(AuthGate, { props: { demo: false } });
    await wrapper.findAll('button').find((b) => b.text().includes('Register'))!.trigger('click');
    const [name, email, password, code] = wrapper.findAll('input');
    await name!.setValue('Lan');
    await email!.setValue('lan@example.test');
    await password!.setValue('a long password');
    await code!.setValue('ABCD-EFGH-JKMN-PQRS');
    await wrapper.get('form').trigger('submit');
    await flushPromises();
    expect(sent(fetchMock)).toEqual({
      path: '/v1/auth/register',
      body: { name: 'Lan', email: 'lan@example.test', password: 'a long password', inviteCode: 'ABCD-EFGH-JKMN-PQRS' },
    });
    expect(wrapper.get('[role=alert]').text()).toBe('The invitation code is wrong');
    expect(wrapper.emitted('authenticated')).toBeFalsy();
  });

  it('sets a new password with a reset code', async () => {
    const tokens = { accessToken: 'a', refreshToken: 'r', user: { id: 'u-1', email: 'lan@example.test', name: 'Lan', role: 'TENANT', leaseId: null, unitCode: null } };
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(answer(tokens));
    const wrapper = mount(AuthGate, { props: { demo: false } });
    await wrapper.get('#password').setValue('a wrong guess');
    await wrapper.findAll('button').find((b) => b.text() === 'Forgot the password?')!.trigger('click');
    expect(wrapper.get<HTMLInputElement>('#password').element.value).toBe('');
    expect(wrapper.findAll('form input')).toHaveLength(2);
    await wrapper.get('#reset-code').setValue('ABCD-EFGH-JKMN-PQRS');
    await wrapper.get('#password').setValue('a new password');
    await wrapper.get('form').trigger('submit');
    await flushPromises();
    expect(sent(fetchMock)).toEqual({ path: '/v1/auth/reset-password', body: { resetCode: 'ABCD-EFGH-JKMN-PQRS', newPassword: 'a new password' } });
    expect(wrapper.emitted('authenticated')).toEqual([[tokens.user]]);
    expect(tokenStore.getAccess()).toBe('a');
  });

  it('changes a lease, and asks why only for the deposit and the meters', async () => {
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(answer({ error: 'Lease P302 changed in the meantime' }, 409));
    const props = { buildingId: 'b-1', leases: [SAMPLE_LEASE], invoices: [] };
    expect(mount(LeasesDepositView, { props: { ...props, userRole: 'ACCOUNTANT' } }).text()).not.toContain('Change the lease');
    const wrapper = mount(LeasesDepositView, { props: { ...props, userRole: 'LANDLORD' } });
    await wrapper.findAll('button').find((b) => b.text() === 'Change the lease')!.trigger('click');
    const form = wrapper.get('[data-testid="lease-change-form"]');
    expect(form.findAll<HTMLInputElement>('input').map((i) => i.element.value)).toEqual(['Vu Thi Mai Anh', '0988000106', '2', '5000000', '5000000', '2030', '108']);
    expect(form.get('select').element.value).toBe('HOUSEHOLD');
    await form.get('select').setValue('PER_PERSON');
    await form.findAll('input')[3]!.setValue('5500000');
    expect(form.text()).not.toContain('Why the deposit');
    await form.findAll('input')[4]!.setValue('5500000');
    await form.findAll('input')[7]!.setValue('raised with the rent');
    await form.trigger('submit');
    await flushPromises();
    expect(sent(fetchMock)).toEqual({
      path: '/v1/leases/lease-1',
      body: {
        tenantName: 'Vu Thi Mai Anh',
        tenantPhone: '0988000106',
        occupants: 2,
        electricityQuota: 'PER_PERSON',
        monthlyRentVnd: 5_500_000,
        securityDepositVnd: 5_500_000,
        lastElecMeter: 2030,
        lastWaterMeter: 108,
        version: 7,
        reason: 'raised with the rent',
      },
    });
    expect((fetchMock.mock.calls[0]![1] as RequestInit).method).toBe('PUT');
    expect(wrapper.get('[role=alert]').text()).toContain('in the meantime');
    expect(wrapper.emitted('updated')).toBeTruthy();
  });

  it('shows a landlord the code for the tenant of a lease', async () => {
    const fetchMock = vi
      .spyOn(globalThis, 'fetch')
      .mockResolvedValue(answer({ code: 'ABCD-EFGH-JKMN-PQRS', role: 'TENANT', leaseId: 'lease-1', expiresAt: '2027-01-04T00:00:00Z' }, 201));
    const props = { buildingId: 'b-1', leases: [SAMPLE_LEASE], invoices: [] };
    expect(mount(LeasesDepositView, { props: { ...props, userRole: 'ACCOUNTANT' } }).text()).not.toContain('Invite');
    const wrapper = mount(LeasesDepositView, { props: { ...props, userRole: 'LANDLORD' } });
    await wrapper.findAll('button').find((b) => b.text().includes('Invite the tenant'))!.trigger('click');
    await flushPromises();
    expect(sent(fetchMock)).toEqual({ path: '/v1/invitations', body: { role: 'TENANT', leaseId: 'lease-1' } });
    expect(wrapper.get('[data-testid="invitation-code"]').text()).toBe('ABCD-EFGH-JKMN-PQRS');
  });

  it('offers the right first step to every role', async () => {
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(answer({ user: {} }));
    const tenant = mount(FirstSteps, { props: { role: 'TENANT' } });
    await tenant.get('input').setValue('CODE');
    await tenant.get('form').trigger('submit');
    await flushPromises();
    expect(sent(fetchMock)).toEqual({ path: '/v1/auth/redeem', body: { inviteCode: 'CODE' } });
    expect(tenant.emitted('done')).toBeTruthy();
    expect(mount(FirstSteps, { props: { role: 'LANDLORD' } }).text()).toContain('Set up your building');
    expect(mount(FirstSteps, { props: { role: 'ACCOUNTANT' } }).find('form').exists()).toBe(false);
  });

  it('sends the lease that was typed, and starts without any value', async () => {
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => answer({ lease: SAMPLE_LEASE }, 201));
    const wrapper = mount(LeasesDepositView, { props: { buildingId: 'b-1', leases: [], invoices: [], userRole: 'LANDLORD' } });
    const inputs = wrapper.findAll<HTMLInputElement>('form input');
    expect(inputs.map((i) => i.element.value)).toEqual(Array(8).fill(''));
    expect(inputs.filter((i) => !i.element.required)).toHaveLength(1); // the phone
    const typed = ['P7', 'Lan', '', '3', '2500000', '0', '1234', '56'];
    for (const [i, value] of typed.entries()) await inputs[i]!.setValue(value);
    const quota = wrapper.get('select');
    expect([quota.element.value, quota.element.required]).toEqual(['', true]);
    await quota.setValue('UNDECLARED');
    await wrapper.get('form').trigger('submit');
    await flushPromises();
    expect(sent(fetchMock)).toEqual({
      path: '/v1/leases',
      body: {
        buildingId: 'b-1',
        unitCode: 'P7',
        tenantName: 'Lan',
        tenantPhone: '',
        occupants: 3,
        electricityQuota: 'UNDECLARED',
        monthlyRentVnd: 2_500_000,
        securityDepositVnd: 0,
        initialElecMeter: 1234,
        initialWaterMeter: 56,
      },
    });
    expect(inputs.map((i) => i.element.value)).toEqual(Array(8).fill(''));
  });

  it('shows how the electricity adds up, with the VAT or with the rounding of earlier bills', () => {
    const tier = (tier: number, kwhUsed: number, unitPriceVnd: number, decision?: string) => ({ tier, rangeLabel: 'x', kwhUsed, unitPriceVnd, subtotalVnd: kwhUsed * unitPriceVnd, decision });
    const rows = (invoice: Partial<InvoiceItem>, tiers: unknown) =>
      mount(ElectricityBreakdown, { props: { invoice: { ...SAMPLE_INVOICE, elecBreakdownJson: JSON.stringify(tiers), ...invoice } } });
    const amounts = (w: ReturnType<typeof rows>) => w.findAll('tr td:last-child').map((c) => c.text().replace(/\D/g, ''));

    const now = rows({ elecKwh: 265, elecAmountVnd: 655_679, elecVatVnd: 48_569, elecVatPercent: 8 }, [tier(1, 100, 1901, '2892/QĐ-BCT'), tier(2, 100, 2289, '2892/QĐ-BCT'), tier(3, 65, 2894, '2892/QĐ-BCT')]);
    expect(amounts(now)).toEqual(['190100', '228900', '188110', '48569', '655679']);
    expect(now.text()).toContain('state prices of 2892/QĐ-BCT');
    expect(now.text()).toContain('VAT 8%');
    expect(now.text()).not.toContain('Rounding');

    const before = rows({ elecKwh: 265, elecAmountVnd: 578_000 }, [tier(1, 50, 1806), tier(2, 50, 1866), tier(3, 100, 2167), tier(4, 65, 2729)]);
    expect(amounts(before)).toEqual(['90300', '93300', '216700', '177385', '315', '578000']);
    expect(before.text()).toContain('Rounding');
    expect(before.text()).not.toContain('VAT');
  });

  it('books credit that went back to a tenant who has left', async () => {
    const left: LeaseItem = { ...SAMPLE_LEASE, active: false, status: 'SETTLED', securityDepositVnd: 0 };
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(answer({ lease: { ...left, creditBalanceVnd: 0 } }));
    const props = { buildingId: 'b-1', leases: [left], invoices: [] };
    expect(mount(LeasesDepositView, { props: { ...props, userRole: 'ACCOUNTANT' } }).text()).not.toContain('Pay the credit back');
    const wrapper = mount(LeasesDepositView, { props: { ...props, userRole: 'LANDLORD' } });
    await wrapper.findAll('button').find((b) => b.text().includes('Pay the credit back'))!.trigger('click');
    await wrapper.get('[data-testid="repay-form"]').trigger('submit');
    await flushPromises();
    expect(sent(fetchMock)).toEqual({ path: '/v1/leases/lease-1/repay-credit', body: { amountVnd: 300_000, note: '' } });
    expect(wrapper.emitted('updated')).toBeTruthy();
  });

  it('takes a transfer out of the ledger only with a reason, and only for a landlord', async () => {
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(answer({ event: SAMPLE_UNMATCHED }));
    const props = { unmatched: [SAMPLE_UNMATCHED], invoices: [SAMPLE_INVOICE] };
    expect(mount(ReconciliationQueue, { props: { ...props, userRole: 'ACCOUNTANT' } }).text()).not.toContain('Not for an invoice');
    const wrapper = mount(ReconciliationQueue, { props: { ...props, userRole: 'LANDLORD' } });
    await wrapper.findAll('button').find((b) => b.text().includes('Not for an invoice'))!.trigger('click');
    const reason = wrapper.get<HTMLInputElement>('[data-testid="return-form"] input');
    expect(reason.element.required).toBe(true);
    await reason.setValue('sent back');
    await wrapper.get('[data-testid="return-form"]').trigger('submit');
    await flushPromises();
    expect(sent(fetchMock)).toEqual({ path: '/v1/webhooks/wh-1/return', body: { reason: 'sent back' } });
    expect(wrapper.emitted('matched')).toBeTruthy();
  });

  it('puts a transfer back in the queue with a reason, and only for a landlord', async () => {
    const event = { ...SAMPLE_UNMATCHED, outcome: 'RECONCILED_OVERPAID', overpaymentVnd: 200_000 };
    const surplus = [
      { transferId: 'wh-1', externalTxId: 'FT202612UNM01', matchedInvoiceId: 'inv-1', matchedReference: 'RL202612P302ABCD', paidInvoiceId: 'inv-2', paidReference: 'RL202701P302BBBB', amountVnd: 150_000 },
      { transferId: 'wh-2', externalTxId: 'FT2', matchedInvoiceId: 'inv-3', matchedReference: 'RL202611P302CCCC', paidInvoiceId: 'inv-1', paidReference: 'RL202612P302ABCD', amountVnd: 70_000 },
    ];
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => answer({ events: [event], surplus, event }));
    const staff = mount(InvoiceTransfers, { props: { invoice: SAMPLE_INVOICE, userRole: 'ACCOUNTANT' } });
    await flushPromises();
    expect(staff.text()).toContain('FT202612UNM01');
    expect(staff.text()).toMatch(/150\.000\s₫ paid RL202701P302BBBB\s*50\.000\s₫ became credit/);
    expect(staff.text()).toMatch(/FT2\s*70\.000\s₫\s*left over from RL202611P302CCCC/);
    expect(staff.find('button').exists()).toBe(false);
    const wrapper = mount(InvoiceTransfers, { props: { invoice: SAMPLE_INVOICE, userRole: 'LANDLORD' } });
    await flushPromises();
    await wrapper.get('button').trigger('click');
    const reason = wrapper.get<HTMLInputElement>('[data-testid="undo-form"] input');
    expect(reason.element.required).toBe(true);
    await reason.setValue('this was P203');
    await wrapper.get('[data-testid="undo-form"]').trigger('submit');
    await flushPromises();
    expect(sent(fetchMock)).toEqual({ path: '/v1/webhooks/wh-1/undo-match', body: { reason: 'this was P203' } });
    expect(wrapper.emitted('undone')?.[0]?.[0]).toContain('FT202612UNM01');
  });

  const person = { id: 'u-1', email: 'own@example.test', name: 'Own', role: 'LANDLORD' as const, leaseId: null, unitCode: null };

  it('closes an account only after a second click, and never the own one', async () => {
    const accounts = [{ ...person, open: true, demo: false }, { ...person, id: 'u-2', email: 'left@example.test', role: 'ACCOUNTANT', open: true, demo: false }, { ...person, id: 'u-3', open: false, demo: true }];
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => answer({ accounts, account: accounts[1] }));
    const wrapper = mount(AccountPanel, { props: { user: person } });
    await flushPromises();
    const [own, other, demo] = wrapper.findAll('[data-testid="account-row"]');
    expect([own!, demo!].some((row) => row.find('button').exists())).toBe(false);
    await other!.findAll('button').find((b) => b.text() === 'Close')!.trigger('click');
    expect(fetchMock).toHaveBeenCalledTimes(1);
    await other!.findAll('button').find((b) => b.text() === 'Yes, close it')!.trigger('click');
    await flushPromises();
    expect(new URL(String(fetchMock.mock.calls[1]![0])).pathname).toBe('/v1/accounts/u-2/close');
    expect(mount(AccountPanel, { props: { user: { ...person, role: 'TENANT' } } }).text()).not.toContain('People with an account');
  });

  it('shows a landlord the reset code of somebody else once', async () => {
    const accounts = [{ ...person, id: 'u-2', email: 'lan@example.test', role: 'TENANT', open: true, demo: false }, { ...person, id: 'u-4', open: true, demo: false }];
    const code = { code: 'ABCD-EFGH-JKMN-PQRS', email: 'lan@example.test', expiresAt: '2027-01-04T00:00:00Z' };
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => answer(String(url).endsWith('/reset-code') ? code : { accounts }));
    const wrapper = mount(AccountPanel, { props: { user: person } });
    await flushPromises();
    expect(wrapper.findAll('button').filter((b) => b.text() === 'Forgot the password')).toHaveLength(1); // not for a landlord
    await wrapper.findAll('button').find((b) => b.text() === 'Forgot the password')!.trigger('click');
    await flushPromises();
    expect(new URL(String(fetchMock.mock.calls[1]![0])).pathname).toBe('/v1/accounts/u-2/reset-code');
    expect(wrapper.get('[data-testid="reset-code"]').text()).toContain('ABCD-EFGH-JKMN-PQRS');
    await wrapper.findAll('button').find((b) => b.text() === 'Close')!.trigger('click');
    await wrapper.findAll('button').find((b) => b.text() === 'Yes, close it')!.trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="reset-code"]').exists()).toBe(false);
  });

  it('connects SePay, shows the key once and asks before it ends', async () => {
    let connection: { id: string; createdAt: string; lastMessageAt: string | null } | null = null;
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async (_url, init) => {
      if (init?.method === 'DELETE') connection = null;
      if (init?.method === 'DELETE') return new Response(null, { status: 204 });
      if (init?.method !== 'POST') return answer({ connection });
      connection = { id: 'c-1', createdAt: '2027-01-04T00:00:00Z', lastMessageAt: null };
      return answer({ id: 'c-1', secretKey: 'the-key' }, 201);
    });
    const wrapper = mount(SepayConnection);
    await flushPromises();
    const click = async (text: string) => {
      await wrapper.findAll('button').find((b) => b.text() === text)!.trigger('click');
      await flushPromises();
    };
    await click('Connect SePay');
    expect(wrapper.text()).toContain('/v1/webhooks/sepay/c-1');
    expect(wrapper.text()).toContain('No message from SePay yet');
    expect(wrapper.get('[data-testid="sepay-key"]').text()).toContain('the-key');

    const again = mount(SepayConnection);
    await flushPromises();
    expect(again.text()).toContain('/v1/webhooks/sepay/c-1');
    expect(again.find('[data-testid="sepay-key"]').exists()).toBe(false);

    connection = { ...connection!, lastMessageAt: '2027-01-05T00:00:00Z' };
    await click('Check again');
    expect(wrapper.text()).toContain('Last message from SePay');
    connection = { ...connection, id: 'c-2' };
    await click('Check again');
    expect(wrapper.text(), 'a key of another tab').not.toContain('the-key');
    connection = { ...connection, id: 'c-1' };
    const calls = fetchMock.mock.calls.length;
    await click('Disconnect');
    expect(fetchMock.mock.calls.length).toBe(calls);
    await click('Yes, disconnect');
    expect(wrapper.text()).toContain('Connect SePay');
    expect(wrapper.text()).not.toContain('the-key');
  });

  describe('a session', () => {
    const path = (call: unknown[]) => new URL(String(call[0])).pathname;
    const signedIn = () => {
      setActivePinia(createPinia());
      const store = useRentStore();
      store.user = person;
      tokenStore.set({ accessToken: 'old', refreshToken: 'refresh-1', user: person });
      return store;
    };

    it('is renewed once for several requests', async () => {
      signedIn();
      const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
        if (String(url).endsWith('/refresh')) return answer({ accessToken: 'new', refreshToken: 'refresh-2', user: person });
        const token = (init!.headers as Record<string, string>).Authorization;
        return token === 'Bearer new' ? answer({ accounts: [] }) : answer({ error: 'no' }, 401);
      });
      await Promise.all([api.accounts(), api.accounts(), api.accounts()]);
      expect(fetchMock.mock.calls.filter((c) => path(c) === '/v1/auth/refresh')).toHaveLength(1);
      expect(tokenStore.getRefresh()).toBe('refresh-2');
    });

    it('leads to the sign-in page when the server ended it, and not when the server is away', async () => {
      const store = signedIn();
      const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) => answer({ error: 'x' }, String(url).endsWith('/refresh') ? 503 : 401));
      await expect(api.accounts()).rejects.toThrow('cannot be reached');
      expect([store.user?.id, tokenStore.getRefresh()]).toEqual(['u-1', 'refresh-1']);
      fetchMock.mockImplementation(async () => answer({ error: 'x' }, 401));
      await expect(api.accounts()).rejects.toThrow();
      expect([store.user, tokenStore.getRefresh()]).toEqual([null, null]);
      expect(store.signInNotice).toContain('session has ended');
    });

    it('is over here too after signing out in another tab', async () => {
      const store = signedIn();
      vi.spyOn(globalThis, 'fetch').mockImplementation(async () => answer({ error: 'x' }, 401));
      tokenStore.clear();
      await expect(api.accounts()).rejects.toThrow();
      expect(store.user).toBeNull();
    });

    it('does not repeat a request as somebody else who signed in in another tab', async () => {
      const store = signedIn();
      const other = { accessToken: 'theirs', refreshToken: 'refresh-9', user: { ...person, id: 'u-9' } };
      const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => {
        tokenStore.set(other);
        return answer({ error: 'x' }, 401);
      });
      await expect(api.setAccess('u-2', false)).rejects.toThrow();
      expect(fetchMock).toHaveBeenCalledTimes(1);
      expect([store.user, tokenStore.getAccess()]).toEqual([null, 'theirs']);

      store.user = person;
      fetchMock.mockImplementation(async (url) => answer(String(url).endsWith('/me') ? { user: other.user } : { buildings: [] }));
      window.dispatchEvent(new StorageEvent('storage'));
      await flushPromises();
      expect(store.user?.id).toBe('u-9');
    });

    it('does not come back when the new password arrives after signing out', async () => {
      const store = signedIn();
      const wrapper = mount(AccountPanel, { props: { user: { ...person, role: 'TENANT' } } });
      let arrive = (_: Response) => {};
      const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async (url) =>
        String(url).endsWith('/password') ? new Promise<Response>((r) => (arrive = r)) : new Response(null, { status: 204 }),
      );
      await wrapper.get('[data-testid="password-form"]').trigger('submit');
      store.logout();
      arrive(answer({ accessToken: 'live', refreshToken: 'refresh-live', user: person }));
      await flushPromises();
      expect(tokenStore.getAccess()).toBeNull();
      expect(sent(fetchMock)).toEqual({ path: '/v1/auth/logout', body: { refreshToken: 'refresh-live' } });
    });

    it('ends on the server when somebody signs out', async () => {
      const store = signedIn();
      const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => new Response(null, { status: 204 }));
      store.logout();
      expect([store.user, tokenStore.getAccess()]).toEqual([null, null]);
      await flushPromises();
      expect(sent(fetchMock)).toEqual({ path: '/v1/auth/logout', body: { refreshToken: 'refresh-1' } });
      expect(store.signInNotice).toBe('');
    });
  });

  it('changes a building with its present values as the start', async () => {
    const payload = {
      name: 'House',
      address: '1 Street',
      bankBin: '970422',
      bankName: 'MB',
      bankAccountNo: '1111',
      bankAccountName: 'OWNER',
      waterPriceVnd: 25_000,
      serviceFeePerPersonVnd: 0,
      paymentTermDays: 5,
    };
    const building = { ...payload, id: 'b-1', version: 3, useEvnProgressive: true };
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(answer({ building: { ...building, version: 4, bankAccountNo: '2222' } }));
    const wrapper = mount(BuildingForm, { props: { building } });
    await wrapper.findAll('input')[4]!.setValue('2222');
    await wrapper.get('form').trigger('submit');
    await flushPromises();
    expect(sent(fetchMock)).toEqual({ path: '/v1/buildings/b-1', body: { ...payload, bankAccountNo: '2222', version: 3 } });
    expect((fetchMock.mock.calls[0]![1] as RequestInit).method).toBe('PUT');
    expect(wrapper.get('[data-testid="building-notice"]').text()).toContain('2222');
    expect(mount(BuildingForm).findAll<HTMLInputElement>('input').map((i) => i.element.value)).toEqual(Array(9).fill(''));
  });

  it('knows how long a month is', () => {
    expect(['2027-01', '2027-02', '2028-02', '2027-04', ''].map(daysInMonth)).toEqual([31, 28, 29, 30, 31]);
  });

  it('warns about a transfer to an account that is not known', () => {
    const queue = (event: Partial<BankWebhookItem>) =>
      mount(ReconciliationQueue, { props: { unmatched: [{ ...SAMPLE_UNMATCHED, ...event }], invoices: [SAMPLE_INVOICE], userRole: 'LANDLORD' as const } });
    expect(queue({ accountNo: '999000111', buildingId: null }).get('[data-testid="unknown-account"]').text()).toContain('999000111');
    expect(queue({ accountNo: '999000111', buildingId: 'b-1' }).find('[data-testid="unknown-account"]').exists()).toBe(false);
  });

  it('suggests an invoice, also of another building, and only a person chooses it', async () => {
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(answer({ externalTxId: 'FT1', extractedRefCode: 'RL1', appliedToInvoiceVnd: 1, overpaymentCreditedVnd: 0, surplusPaidVnd: 0 }));
    const suggestion = { invoiceId: 'inv-9', buildingName: 'House B', unitCode: 'B9', tenantName: 'Le Van Tam', referenceCode: 'RL202612B9ABCD', amountDueVnd: 1_200_000, signs: ['NAME' as const, 'AMOUNT' as const] };
    const props = { unmatched: [SAMPLE_UNMATCHED], invoices: [SAMPLE_INVOICE], suggestions: { 'wh-1': [suggestion] } };
    const wrapper = mount(ReconciliationQueue, { props });
    const matchBtn = wrapper.findAll('button').find((b) => b.text().includes('Match & Post Journal'))!;
    expect(wrapper.get('[data-testid="suggestions"]').text()).toMatch(/House B: B9 Le Van Tam, RL202612B9ABCD, .*\(name, same amount\)/);
    expect(wrapper.get('select').text()).toContain('House B: B9');
    expect(matchBtn.attributes('disabled')).toBeDefined();
    await wrapper.get('[data-testid="suggestions"] button').trigger('click');
    expect(wrapper.get('select').element.value).toBe('inv-9');
    await matchBtn.trigger('click');
    await flushPromises();
    expect(sent(fetchMock)).toEqual({ path: '/v1/webhooks/wh-1/manual-match', body: { invoiceId: 'inv-9' } });
    await wrapper.setProps({ suggestions: {} });
    expect(wrapper.get('select').element.value).toBe('');
    expect(wrapper.find('[data-testid="suggestions"]').exists()).toBe(false);
  });

  it('ReconciliationQueue manually matches an unmatched bank transfer to an open invoice', async () => {
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      new Response(
        JSON.stringify({
          deduplicated: false,
          outcome: 'MANUALLY_RECONCILED',
          externalTxId: 'FT202612UNM01',
          extractedRefCode: 'RL202612P302ABCD',
          invoiceStatus: 'PARTIALLY_PAID',
          appliedToInvoiceVnd: 1_200_000,
          overpaymentCreditedVnd: 200_000,
          surplusPaidVnd: 150_000,
          remainingDueVnd: 498_000,
        }),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      ),
    );

    const wrapper = mount(ReconciliationQueue, {
      props: {
        unmatched: [SAMPLE_UNMATCHED],
        invoices: [SAMPLE_INVOICE],
      },
    });

    expect(wrapper.text()).toContain('FT202612UNM01');
    const matchBtn = wrapper.findAll('button').find((b) => b.text().includes('Match & Post Journal'))!;
    expect(matchBtn.attributes('disabled')).toBeDefined();
    await wrapper.get('select').setValue('inv-1');
    await matchBtn.trigger('click');
    await flushPromises();

    expect(fetchMock).toHaveBeenCalledWith(
      expect.stringContaining('/v1/webhooks/wh-1/manual-match'),
      expect.objectContaining({ method: 'POST' }),
    );
    expect(wrapper.get('[data-testid="manual-match-notice"]').text()).toMatch(/RL202612P302ABCD .*other open invoices 150\.000\s₫, credit 50\.000\s₫/);
    expect(wrapper.emitted('matched')).toBeTruthy();
  });

  it('LeasesDepositView calculates accurate Move-Out Settlement refund preview and guards non-Landlord roles', async () => {
    // 1. Accountant cannot trigger Move-Out Deposit Settlement or create new leases
    const accWrapper = mount(LeasesDepositView, {
      props: {
        buildingId: 'b-1',
        leases: [SAMPLE_LEASE],
        invoices: [SAMPLE_INVOICE],
        userRole: 'ACCOUNTANT',
      },
    });
    expect(accWrapper.text()).not.toContain('Move-Out Deposit Settlement');

    // 2. Landlord opens settlement panel: Pool = 5,000,000 + 300,000 = 5,300,000; AR = 1,698,000; Damage = 200,000 -> Refund = 3,402,000 VND!
    const landlordWrapper = mount(LeasesDepositView, {
      props: {
        buildingId: 'b-1',
        leases: [SAMPLE_LEASE],
        invoices: [SAMPLE_INVOICE],
        userRole: 'LANDLORD',
      },
    });
    const settleBtn = landlordWrapper
      .findAll('button')
      .find((b) => b.text().includes('Move-Out Deposit Settlement'))!;
    await settleBtn.trigger('click');
    const damage = landlordWrapper.get<HTMLInputElement>('#damage-fee');
    expect([damage.element.value, damage.element.required]).toEqual(['', true]);
    const fetchMock = vi.spyOn(globalThis, 'fetch');
    await landlordWrapper.get('[data-testid="deposit-settlement-panel"]').trigger('submit');
    expect(fetchMock).not.toHaveBeenCalled(); // an empty field is not a decision for zero
    await damage.setValue(200_000);

    const refundText = landlordWrapper.get('[data-testid="settlement-refund-preview"]').text();
    expect(refundText.replace(/[^\d]/g, '')).toBe('3402000');
    await landlordWrapper.setProps({ leases: [{ ...SAMPLE_LEASE, creditBalanceVnd: 0 }] }); // paid back while the panel is open
    expect(landlordWrapper.get('[data-testid="settlement-refund-preview"]').text().replace(/[^\d]/g, '')).toBe('3102000');
  });
});

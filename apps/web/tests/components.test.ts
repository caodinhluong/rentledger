import { afterEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import AuthGate from '../src/components/AuthGate.vue';
import ReconciliationQueue from '../src/components/ReconciliationQueue.vue';
import LeasesDepositView from '../src/components/LeasesDepositView.vue';
import FirstSteps from '../src/components/FirstSteps.vue';
import BuildingForm from '../src/components/BuildingForm.vue';
import { daysInMonth, type BankWebhookItem, type InvoiceItem, type LeaseItem } from '../src/api';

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
  active: true,
  status: 'ACTIVE',
  settledAt: null,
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
        monthlyRentVnd: 2_500_000,
        securityDepositVnd: 0,
        initialElecMeter: 1234,
        initialWaterMeter: 56,
      },
    });
    expect(inputs.map((i) => i.element.value)).toEqual(Array(8).fill(''));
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
          overpaymentCreditedVnd: 0,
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
    await matchBtn.trigger('click');
    await flushPromises();

    expect(fetchMock).toHaveBeenCalledWith(
      expect.stringContaining('/v1/webhooks/wh-1/manual-match'),
      expect.objectContaining({ method: 'POST' }),
    );
    expect(wrapper.get('[data-testid="manual-match-notice"]').text()).toContain('RL202612P302ABCD');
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

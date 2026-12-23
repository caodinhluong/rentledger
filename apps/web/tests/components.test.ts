import { afterEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import AuthGate from '../src/components/AuthGate.vue';
import ReconciliationQueue from '../src/components/ReconciliationQueue.vue';
import LeasesDepositView from '../src/components/LeasesDepositView.vue';
import type { BankWebhookItem, InvoiceItem, LeaseItem } from '../src/api';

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
            unitCode: null,
          },
        }),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      ),
    );

    const wrapper = mount(AuthGate);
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

    const refundText = landlordWrapper.get('[data-testid="settlement-refund-preview"]').text();
    expect(refundText.replace(/[^\d]/g, '')).toBe('3402000');
  });
});

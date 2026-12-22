export const API_BASE = (import.meta.env.VITE_API_URL || 'http://localhost:8081').replace(/\/$/, '');

export interface BuildingItem {
  id: string;
  name: string;
  address: string;
  bankBin: string;
  bankName: string;
  bankAccountNo: string;
  bankAccountName: string;
  useEvnProgressive: boolean;
  waterPriceVnd: number;
  serviceFeePerPersonVnd: number;
}

export interface LeaseItem {
  id: string;
  buildingId: string;
  unitCode: string;
  tenantName: string;
  tenantPhone: string;
  occupants: number;
  monthlyRentVnd: number;
  lastElecMeter: number;
  lastWaterMeter: number;
  creditBalanceVnd: number;
  active: boolean;
}

export interface TierBreakdown {
  tier: number;
  rangeLabel: string;
  kwhUsed: number;
  unitPriceVnd: number;
  subtotalVnd: number;
}

export interface InvoiceItem {
  id: string;
  buildingId: string;
  leaseId: string;
  unitCode: string;
  tenantName: string;
  billingPeriod: string;
  referenceCode: string;
  daysOccupied: number;
  daysInMonth: number;
  rentAmountVnd: number;
  elecKwh: number;
  elecAmountVnd: number;
  elecBreakdownJson: string;
  waterM3: number;
  waterAmountVnd: number;
  serviceFeeVnd: number;
  totalAmountVnd: number;
  paidAmountVnd: number;
  amountDueVnd: number;
  status: 'UNPAID' | 'PARTIALLY_PAID' | 'PAID';
  vietqrPayload: string;
  issuedAt: string;
  paidAt: string | null;
}

export interface JournalLineItem {
  id: string;
  accountCode: string;
  accountName: string;
  debitVnd: number;
  creditVnd: number;
}

export interface JournalEntryItem {
  id: string;
  eventType: string;
  description: string;
  externalRef: string | null;
  postedAt: string;
  lines: JournalLineItem[];
}

export interface TrialBalance {
  accounts: Array<{
    accountCode: string;
    accountName: string;
    totalDebits: number;
    totalCredits: number;
    netBalance: number;
  }>;
  totalDebits: number;
  totalCredits: number;
  balanced: boolean;
}

export interface BankWebhookItem {
  id: string;
  externalTxId: string;
  bankCode: string;
  amountVnd: number;
  rawMemo: string;
  extractedRefCode: string | null;
  outcome: string;
  overpaymentVnd: number;
  receivedAt: string;
}

export interface BuildingOverview {
  building: BuildingItem;
  kpi: {
    totalBilledVnd: number;
    totalCollectedVnd: number;
    totalOutstandingVnd: number;
    totalTenantCreditVnd: number;
    collectionRatePct: number;
    ledgerBalanced: boolean;
  };
  leases: LeaseItem[];
  invoices: InvoiceItem[];
  trialBalance: TrialBalance;
  journal: JournalEntryItem[];
  webhooks: BankWebhookItem[];
}

export interface ReconciliationResult {
  deduplicated: boolean;
  outcome: string;
  externalTxId: string;
  extractedRefCode: string | null;
  invoiceStatus: string;
  appliedToInvoiceVnd: number;
  overpaymentCreditedVnd: number;
  remainingDueVnd: number;
}

async function req<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await fetch(`${API_BASE}${path}`, {
    ...init,
    headers: { 'Content-Type': 'application/json', ...(init?.headers || {}) },
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) {
    throw new Error((data as { error?: string }).error || `HTTP ${res.status}`);
  }
  return data as T;
}

export const api = {
  listBuildings: () => req<{ buildings: BuildingItem[] }>('/v1/buildings'),
  getOverview: (id: string) => req<BuildingOverview>(`/v1/buildings/${id}/overview`),
  issueInvoice: (payload: {
    leaseId: string;
    billingPeriod: string;
    daysOccupied: number;
    daysInMonth: number;
    newElecMeter: number;
    newWaterMeter: number;
  }) => req<{ invoice: InvoiceItem }>('/v1/invoices', { method: 'POST', body: JSON.stringify(payload) }),
  simulateWebhook: (payload: {
    externalTxId: string;
    bankCode: string;
    amountVnd: number;
    memo: string;
  }) =>
    req<ReconciliationResult>('/v1/webhooks/simulate', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
};

export function formatVnd(amount: number): string {
  return new Intl.NumberFormat('vi-VN').format(amount) + ' ₫';
}

export const API_BASE = (import.meta.env.VITE_API_URL || 'http://localhost:8081').replace(/\/$/, '');

export type UserRole = 'TENANT' | 'ACCOUNTANT' | 'LANDLORD';

const ROLE_ORDER: Record<UserRole, number> = {
  TENANT: 1,
  ACCOUNTANT: 2,
  LANDLORD: 3,
};

export function canRole(role: UserRole | undefined, minRole: UserRole): boolean {
  if (!role) return false;
  return ROLE_ORDER[role] >= ROLE_ORDER[minRole];
}

export interface AuthUser {
  id: string;
  email: string;
  name: string;
  role: UserRole;
  /** Without a lease a tenant sees nothing. */
  leaseId: string | null;
  unitCode: string | null;
}

export interface AuthTokens {
  accessToken: string;
  refreshToken: string;
  user: AuthUser;
}

const ACCESS_KEY = 'rentledger_access_token';
const REFRESH_KEY = 'rentledger_refresh_token';

export const tokenStore = {
  getAccess: () => (typeof window !== 'undefined' ? localStorage.getItem(ACCESS_KEY) : null),
  getRefresh: () => (typeof window !== 'undefined' ? localStorage.getItem(REFRESH_KEY) : null),
  set: (access: string, refresh: string) => {
    if (typeof window === 'undefined') return;
    localStorage.setItem(ACCESS_KEY, access);
    localStorage.setItem(REFRESH_KEY, refresh);
  },
  clear: () => {
    if (typeof window === 'undefined') return;
    localStorage.removeItem(ACCESS_KEY);
    localStorage.removeItem(REFRESH_KEY);
  },
};

export interface BuildingItem {
  id: string;
  /** Comes back with a change, so that an old form does not undo a newer one. */
  version: number;
  name: string;
  address: string;
  bankBin: string;
  bankName: string;
  bankAccountNo: string;
  bankAccountName: string;
  useEvnProgressive: boolean;
  waterPriceVnd: number;
  serviceFeePerPersonVnd: number;
  paymentTermDays: number;
}

export interface LeaseItem {
  id: string;
  buildingId: string;
  unitCode: string;
  tenantName: string;
  tenantPhone: string;
  occupants: number;
  monthlyRentVnd: number;
  securityDepositVnd: number;
  lastElecMeter: number;
  lastWaterMeter: number;
  creditBalanceVnd: number;
  active: boolean;
  status: 'ACTIVE' | 'SETTLED';
  settledAt: string | null;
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
  kind: 'MONTHLY' | 'SETTLEMENT';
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
  lateFeeVnd: number;
  creditAppliedVnd: number;
  totalAmountVnd: number;
  paidAmountVnd: number;
  amountDueVnd: number;
  status: 'UNPAID' | 'PARTIALLY_PAID' | 'PAID' | 'VOIDED';
  vietqrPayload: string;
  issuedAt: string;
  /** The last day to pay without a late fee, like 2027-01-05. */
  dueDate: string;
  daysOverdue: number;
  /** What the rule adds today to `lateFeeVnd`. */
  lateFeeChargeableVnd: number;
  paidAt: string | null;
  voidedAt?: string | null;
  voidReason?: string | null;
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

/** What the ledger says minus what invoices, leases and waiting transfers say. */
export interface LedgerIntegrity {
  receivableDiffVnd: number;
  creditDiffVnd: number;
  depositDiffVnd: number;
  unidentifiedDiffVnd: number;
  ok: boolean;
}

export interface NewLease {
  unitCode: string;
  tenantName: string;
  tenantPhone: string;
  occupants: number;
  monthlyRentVnd: number;
  securityDepositVnd: number;
  initialElecMeter: number;
  initialWaterMeter: number;
}

export interface Invitation {
  code: string;
  role: UserRole;
  leaseId: string | null;
  expiresAt: string;
}

export interface BuildingPayload {
  name: string;
  address: string;
  bankBin: string;
  bankName: string;
  bankAccountNo: string;
  bankAccountName: string;
  waterPriceVnd: number;
  serviceFeePerPersonVnd: number;
  paymentTermDays: number;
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
  manuallyMatchedBy?: string | null;
  receivedAt: string;
}

export interface AuditLogItem {
  id: string;
  actorEmail: string;
  action: string;
  resourceType: string;
  resourceId: string;
  detail: string;
  createdAt: string;
}

export interface BuildingOverview {
  building: BuildingItem;
  kpi: {
    totalBilledVnd: number;
    totalCollectedVnd: number;
    totalOutstandingVnd: number;
    totalTenantCreditVnd: number;
    totalSecurityDepositVnd: number;
    collectionRatePct: number;
    ledgerBalanced: boolean;
    unmatchedCount: number;
  };
  leases: LeaseItem[];
  invoices: InvoiceItem[];
  trialBalance: TrialBalance;
  integrity: LedgerIntegrity;
  journal: JournalEntryItem[];
  webhooks: BankWebhookItem[];
  unmatchedWebhooks: BankWebhookItem[];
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

export interface DepositSettlementResult {
  leaseId: string;
  unitCode: string;
  depositReleasedVnd: number;
  creditReleasedVnd: number;
  unpaidArDeductedVnd: number;
  damageFeeDeductedVnd: number;
  cashRefundedToTenantVnd: number;
  remainingBalanceOwedByTenantVnd: number;
}

async function send(path: string, init?: RequestInit, retryRefresh = true): Promise<Response> {
  const token = tokenStore.getAccess();
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    ...((init?.headers as Record<string, string>) || {}),
  };
  if (token && !headers.Authorization) {
    headers.Authorization = `Bearer ${token}`;
  }

  const res = await fetch(`${API_BASE}${path}`, { ...init, headers });

  if (res.status === 401 && retryRefresh && tokenStore.getRefresh()) {
    try {
      const ref = await fetch(`${API_BASE}/v1/auth/refresh`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ refreshToken: tokenStore.getRefresh() }),
      });
      if (ref.ok) {
        const refreshed = (await ref.json()) as AuthTokens;
        tokenStore.set(refreshed.accessToken, refreshed.refreshToken);
        return send(path, init, false);
      }
      tokenStore.clear();
    } catch {
      tokenStore.clear();
    }
  }

  if (!res.ok) {
    const data = (await res.json().catch(() => ({}))) as { error?: string };
    throw new Error(data.error || `HTTP ${res.status}`);
  }
  return res;
}

async function req<T>(path: string, init?: RequestInit, retryRefresh = true): Promise<T> {
  return (await (await send(path, init, retryRefresh)).json()) as T;
}

export const api = {
  login: (email: string, password: string) =>
    req<AuthTokens>('/v1/auth/login', { method: 'POST', body: JSON.stringify({ email, password }) }, false),
  register: (name: string, email: string, password: string, inviteCode: string) =>
    req<AuthTokens>(
      '/v1/auth/register',
      { method: 'POST', body: JSON.stringify({ name, email, password, inviteCode }) },
      false,
    ),
  redeem: (inviteCode: string) =>
    req<{ user: AuthUser }>('/v1/auth/redeem', { method: 'POST', body: JSON.stringify({ inviteCode }) }),
  invite: (role: 'TENANT' | 'ACCOUNTANT', leaseId: string | null) =>
    req<Invitation>('/v1/invitations', { method: 'POST', body: JSON.stringify({ role, leaseId }) }),
  health: () => req<{ demo: boolean }>('/health'),
  me: () => req<{ user: AuthUser }>('/v1/auth/me'),
  listAuditLogs: () => req<{ logs: AuditLogItem[] }>('/v1/audit-logs'),

  listBuildings: () => req<{ buildings: BuildingItem[] }>('/v1/buildings'),
  createBuilding: (payload: BuildingPayload) =>
    req<{ building: BuildingItem }>('/v1/buildings', { method: 'POST', body: JSON.stringify(payload) }),
  updateBuilding: (id: string, payload: BuildingPayload & { version: number }) =>
    req<{ building: BuildingItem }>(`/v1/buildings/${id}`, { method: 'PUT', body: JSON.stringify(payload) }),
  getOverview: (id: string) => req<BuildingOverview>(`/v1/buildings/${id}/overview`),
  issueInvoice: (payload: {
    leaseId: string;
    billingPeriod: string;
    daysOccupied: number;
    newElecMeter: number;
    newWaterMeter: number;
    autoApplyCredit: boolean;
  }) => req<{ invoice: InvoiceItem }>('/v1/invoices', { method: 'POST', body: JSON.stringify(payload) }),
  applyCredit: (invoiceId: string) =>
    req<{ invoice: InvoiceItem }>(`/v1/invoices/${invoiceId}/apply-credit`, { method: 'POST' }),
  applyLateFee: (invoiceId: string) =>
    req<{ invoice: InvoiceItem }>(`/v1/invoices/${invoiceId}/apply-late-fee`, { method: 'POST' }),
  voidInvoice: (invoiceId: string, reason: string) =>
    req<{ invoice: InvoiceItem }>(`/v1/invoices/${invoiceId}/void`, {
      method: 'POST',
      body: JSON.stringify({ reason }),
    }),
  createLease: (payload: NewLease & { buildingId: string }) => req<{ lease: LeaseItem }>('/v1/leases', { method: 'POST', body: JSON.stringify(payload) }),
  settleDeposit: (leaseId: string, damageFeeVnd: number, note: string) =>
    req<DepositSettlementResult>(`/v1/leases/${leaseId}/settle-deposit`, {
      method: 'POST',
      body: JSON.stringify({ damageFeeVnd, note }),
    }),
  repayCredit: (leaseId: string, amountVnd: number, note: string) =>
    req<{ lease: LeaseItem }>(`/v1/leases/${leaseId}/repay-credit`, {
      method: 'POST',
      body: JSON.stringify({ amountVnd, note }),
    }),
  returnTransfer: (eventId: string, reason: string) =>
    req<{ event: BankWebhookItem }>(`/v1/webhooks/${eventId}/return`, { method: 'POST', body: JSON.stringify({ reason }) }),
  manualMatchWebhook: (eventId: string, invoiceId: string) =>
    req<ReconciliationResult>(`/v1/webhooks/${eventId}/manual-match`, {
      method: 'POST',
      body: JSON.stringify({ invoiceId }),
    }),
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
  ledgerCsv: async (buildingId: string) => (await send(`/v1/buildings/${buildingId}/ledger.csv`)).blob(),
};

/** `period` is a month like 2026-12. */
export function daysInMonth(period: string): number {
  const [year, month] = period.split('-').map(Number);
  return year && month ? new Date(year, month, 0).getDate() : 31;
}

export function formatVnd(amount: number): string {
  return new Intl.NumberFormat('vi-VN').format(amount) + ' ₫';
}

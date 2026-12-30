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
/** Whose tokens these are. All tabs share them, and another tab may belong to somebody else. */
const USER_KEY = 'rentledger_user';

export const tokenStore = {
  getAccess: () => (typeof window !== 'undefined' ? localStorage.getItem(ACCESS_KEY) : null),
  getRefresh: () => (typeof window !== 'undefined' ? localStorage.getItem(REFRESH_KEY) : null),
  getUser: () => (typeof window !== 'undefined' ? localStorage.getItem(USER_KEY) : null),
  set: (tokens: AuthTokens) => {
    if (typeof window === 'undefined') return;
    localStorage.setItem(ACCESS_KEY, tokens.accessToken);
    localStorage.setItem(REFRESH_KEY, tokens.refreshToken);
    localStorage.setItem(USER_KEY, tokens.user.id);
  },
  clear: () => {
    if (typeof window === 'undefined') return;
    localStorage.removeItem(ACCESS_KEY);
    localStorage.removeItem(REFRESH_KEY);
    localStorage.removeItem(USER_KEY);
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

/** How much of the cheap electricity tiers the unit gets: a family all of it, people who share a quarter each, nobody registered none. */
export type ElectricityQuota = 'HOUSEHOLD' | 'PER_PERSON' | 'UNDECLARED';

export interface LeaseItem {
  id: string;
  buildingId: string;
  unitCode: string;
  tenantName: string;
  tenantPhone: string;
  occupants: number;
  electricityQuota: ElectricityQuota;
  monthlyRentVnd: number;
  securityDepositVnd: number;
  lastElecMeter: number;
  lastWaterMeter: number;
  creditBalanceVnd: number;
  active: boolean;
  status: 'ACTIVE' | 'SETTLED';
  settledAt: string | null;
  version: number;
}

export interface TierBreakdown {
  tier: number;
  rangeLabel: string;
  kwhUsed: number;
  unitPriceVnd: number;
  subtotalVnd: number;
  /** The decision that set the price. Missing at a flat price and on bills from before 2.6. */
  decision?: string | null;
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
  /** With the VAT. */
  elecAmountVnd: number;
  elecVatVnd: number;
  /** Null at a flat price and on bills from before 2.6. */
  elecVatPercent: number | null;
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
  electricityQuota: ElectricityQuota;
  monthlyRentVnd: number;
  securityDepositVnd: number;
  initialElecMeter: number;
  initialWaterMeter: number;
}

/** The contract as it should be. `reason` is needed for another deposit or another meter reading. */
export type LeaseChange = Pick<
  LeaseItem,
  'tenantName' | 'tenantPhone' | 'occupants' | 'electricityQuota' | 'monthlyRentVnd' | 'securityDepositVnd' | 'lastElecMeter' | 'lastWaterMeter'
> & { version: number; reason: string };

export interface SepayConnection {
  id: string;
  createdAt: string;
  lastMessageAt: string | null;
}

export interface SepayKey {
  id: string;
  secretKey: string;
}

export interface ResetCode {
  code: string;
  email: string;
  expiresAt: string;
}

export interface Invitation {
  code: string;
  role: UserRole;
  leaseId: string | null;
  expiresAt: string;
}

export interface AccountItem {
  id: string;
  email: string;
  name: string;
  role: UserRole;
  unitCode: string | null;
  /** False: this person cannot sign in. */
  open: boolean;
  /** Stays as it is. */
  demo: boolean;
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
  /** Where it arrived, if the bank said so. */
  accountNo?: string | null;
  /** Without a building it is in no ledger yet. */
  buildingId?: string | null;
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

/** An open invoice that a waiting transfer may be for, perhaps of another building. A person decides. */
export interface MatchSuggestion {
  invoiceId: string;
  buildingName: string;
  unitCode: string;
  tenantName: string;
  referenceCode: string;
  amountDueVnd: number;
  signs: Array<'CODE' | 'PHONE' | 'NAME' | 'UNIT' | 'AMOUNT'>;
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
  /** By the id of the transfer. Not for tenants. */
  matchSuggestions?: Record<string, MatchSuggestion[]>;
}

/** What was left of a transfer after its invoice paid another one of the same lease. */
export interface SurplusItem {
  transferId: string;
  externalTxId: string;
  matchedInvoiceId: string;
  matchedReference: string;
  paidInvoiceId: string;
  paidReference: string;
  amountVnd: number;
}

export interface ReconciliationResult {
  deduplicated: boolean;
  outcome: string;
  externalTxId: string;
  extractedRefCode: string | null;
  invoiceStatus: string;
  appliedToInvoiceVnd: number;
  overpaymentCreditedVnd: number;
  /** The part of that credit which has paid other open invoices of the lease already. */
  surplusPaidVnd: number;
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

let tellSessionEnd = () => {};
/** Runs when the server says that the session is over, not when it cannot be reached. */
export function onSessionEnd(listener: () => void) {
  tellSessionEnd = listener;
}

/** False when the session is over. Another request or another tab may be faster, or sign out or in, while this is on its way. */
async function renew(refused: string | null, owner: string | null): Promise<boolean> {
  const unchanged = () => tokenStore.getAccess() === refused;
  const refreshToken = tokenStore.getRefresh();
  if (unchanged() && refreshToken) {
    const res = await fetch(`${API_BASE}/v1/auth/refresh`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ refreshToken }),
    });
    if (res.status >= 500) throw new Error('RentLedger cannot be reached. Please try again in a moment');
    const tokens = res.ok ? ((await res.json()) as AuthTokens) : null;
    if (unchanged()) {
      if (tokens) tokenStore.set(tokens);
      else tokenStore.clear();
    }
  }
  // Never repeat the request of one person as another
  if (tokenStore.getAccess() && tokenStore.getUser() === owner) return true;
  tellSessionEnd();
  return false;
}
let renewing: Promise<boolean> | null = null;

async function send(path: string, init?: RequestInit, retryRefresh = true): Promise<Response> {
  const token = tokenStore.getAccess();
  const owner = tokenStore.getUser();
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    ...((init?.headers as Record<string, string>) || {}),
  };
  if (token && !headers.Authorization) {
    headers.Authorization = `Bearer ${token}`;
  }

  const res = await fetch(`${API_BASE}${path}`, { ...init, headers });

  if (res.status === 401 && retryRefresh) {
    renewing ??= renew(token, owner).finally(() => (renewing = null));
    if (await renewing) return send(path, init, false);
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
  resetPassword: (resetCode: string, newPassword: string) =>
    req<AuthTokens>('/v1/auth/reset-password', { method: 'POST', body: JSON.stringify({ resetCode, newPassword }) }, false),
  createResetCode: (accountId: string) => req<ResetCode>(`/v1/accounts/${accountId}/reset-code`, { method: 'POST' }),
  /** With the refresh token, so that it also works after the access token has expired. */
  logout: (refreshToken: string) =>
    send('/v1/auth/logout', { method: 'POST', body: JSON.stringify({ refreshToken }), keepalive: true }, false),
  logoutEverywhere: () => send('/v1/auth/logout-everywhere', { method: 'POST' }),
  changePassword: (currentPassword: string, newPassword: string) =>
    req<AuthTokens>('/v1/auth/password', { method: 'POST', body: JSON.stringify({ currentPassword, newPassword }) }),
  accounts: () => req<{ accounts: AccountItem[] }>('/v1/accounts'),
  setAccess: (id: string, open: boolean) =>
    req<{ account: AccountItem }>(`/v1/accounts/${id}/${open ? 'reopen' : 'close'}`, { method: 'POST' }),
  redeem: (inviteCode: string) =>
    req<{ user: AuthUser }>('/v1/auth/redeem', { method: 'POST', body: JSON.stringify({ inviteCode }) }),
  invite: (role: 'TENANT' | 'ACCOUNTANT', leaseId: string | null) =>
    req<Invitation>('/v1/invitations', { method: 'POST', body: JSON.stringify({ role, leaseId }) }),
  sepayConnection: () => req<{ connection: SepayConnection | null }>('/v1/sepay-connection'),
  connectSepay: () => req<SepayKey>('/v1/sepay-connection', { method: 'POST' }),
  disconnectSepay: () => send('/v1/sepay-connection', { method: 'DELETE' }),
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
  releaseCredit: (invoiceId: string) =>
    req<{ invoice: InvoiceItem }>(`/v1/invoices/${invoiceId}/release-credit`, { method: 'POST' }),
  applyLateFee: (invoiceId: string) =>
    req<{ invoice: InvoiceItem }>(`/v1/invoices/${invoiceId}/apply-late-fee`, { method: 'POST' }),
  voidInvoice: (invoiceId: string, reason: string) =>
    req<{ invoice: InvoiceItem }>(`/v1/invoices/${invoiceId}/void`, {
      method: 'POST',
      body: JSON.stringify({ reason }),
    }),
  createLease: (payload: NewLease & { buildingId: string }) => req<{ lease: LeaseItem }>('/v1/leases', { method: 'POST', body: JSON.stringify(payload) }),
  updateLease: (leaseId: string, payload: LeaseChange) =>
    req<{ lease: LeaseItem }>(`/v1/leases/${leaseId}`, { method: 'PUT', body: JSON.stringify(payload) }),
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
  transfersOfInvoice: (invoiceId: string) => req<{ events: BankWebhookItem[]; surplus: SurplusItem[] }>(`/v1/invoices/${invoiceId}/transfers`),
  undoMatch: (eventId: string, reason: string) =>
    req<{ event: BankWebhookItem }>(`/v1/webhooks/${eventId}/undo-match`, { method: 'POST', body: JSON.stringify({ reason }) }),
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

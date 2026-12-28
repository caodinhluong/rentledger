<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import QRCode from 'qrcode';
import {
  Ban,
  Building2,
  CheckCircle2,
  Coins,
  Download,
  FileSpreadsheet,
  Inbox,
  KeyRound,
  Landmark,
  LogOut,
  Percent,
  PlusCircle,
  QrCode,
  RefreshCw,
  Repeat,
  Scale,
  ShieldCheck,
  UserCog,
  Zap,
} from 'lucide-vue-next';
import { api, canRole, daysInMonth, formatVnd, type TierBreakdown } from './api';
import { useRentStore } from './stores/rentStore';
import AuthGate from './components/AuthGate.vue';
import ReconciliationQueue from './components/ReconciliationQueue.vue';
import LeasesDepositView from './components/LeasesDepositView.vue';
import FirstSteps from './components/FirstSteps.vue';
import BuildingForm from './components/BuildingForm.vue';
import AccountPanel from './components/AccountPanel.vue';
import InvoiceTransfers from './components/InvoiceTransfers.vue';

const store = useRentStore();
const activeTab = ref<'invoices' | 'queue' | 'leases' | 'ledger' | 'issue' | 'building' | 'account'>('invoices');
/** The next person in this window may not have the tab of the one before. */
watch(() => store.user?.id, () => (activeTab.value = 'invoices'));
const statusFilter = ref<'ALL' | 'UNPAID' | 'PARTIALLY_PAID' | 'PAID' | 'VOIDED'>('ALL');
const qrDataUrl = ref('');
const busy = ref(false);
const actionNotice = ref('');
const actionError = ref('');

// Issue new invoice form state
const formLeaseId = ref('');
const formPeriod = ref(new Date().toLocaleDateString('sv').slice(0, 7));
/** Empty: the whole month. */
const formDaysOccupied = ref<number | ''>('');
const formDaysInMonth = computed(() => daysInMonth(formPeriod.value));
/** Empty until somebody has read the meter. */
const formElecMeter = ref<number | ''>('');
const formWaterMeter = ref<number | ''>('');
const formAutoApplyCredit = ref(true);
const formLease = computed(() => store.overview?.leases.find((l) => l.id === formLeaseId.value));
const issueMessage = ref('');
const ledgerError = ref('');

onMounted(() => {
  void store.checkSession();
});

const isAccountant = computed(() => canRole(store.user?.role, 'ACCOUNTANT'));
const isLandlord = computed(() => canRole(store.user?.role, 'LANDLORD'));

const filteredInvoices = computed(() => {
  const list = store.overview?.invoices || [];
  if (statusFilter.value === 'ALL') return list;
  return list.filter((i) => i.status === statusFilter.value);
});

const selectedLease = computed(() => {
  if (!store.selectedInvoice || !store.overview) return null;
  return store.overview.leases.find((l) => l.id === store.selectedInvoice!.leaseId) || null;
});

watch(
  () => store.selectedInvoice?.vietqrPayload,
  async (payload) => {
    if (!payload) {
      qrDataUrl.value = '';
      return;
    }
    qrDataUrl.value = await QRCode.toDataURL(payload, {
      width: 220,
      margin: 2,
      color: { dark: '#0f172a', light: '#ffffff' },
    });
  },
  { immediate: true },
);

watch(
  () => store.overview?.leases,
  (leases) => {
    if (leases && !formLease.value?.active) {
      selectLeaseForForm(leases.find((l) => l.active)?.id ?? '');
    }
  },
  { immediate: true },
);

function selectLeaseForForm(leaseId: string) {
  formLeaseId.value = leaseId;
  formElecMeter.value = '';
  formWaterMeter.value = '';
}

const elecTiers = computed<TierBreakdown[]>(() => {
  const raw = store.selectedInvoice?.elecBreakdownJson;
  if (!raw) return [];
  try {
    return JSON.parse(raw) as TierBreakdown[];
  } catch {
    return [];
  }
});

async function runSim(mode: 'exact' | 'partial' | 'overpay' | 'unmatched' | 'replay') {
  busy.value = true;
  actionError.value = '';
  actionNotice.value = '';
  try {
    await store.simulatePayment(mode);
  } catch (err) {
    actionError.value = err instanceof Error ? err.message : 'Simulation failed';
  } finally {
    busy.value = false;
  }
}

async function handleApplyCredit() {
  if (!store.selectedInvoice) return;
  busy.value = true;
  actionError.value = '';
  actionNotice.value = '';
  try {
    const res = await api.applyCredit(store.selectedInvoice.id);
    await store.refreshOverview();
    actionNotice.value = `Applied Account 2100 credit to ${res.invoice.referenceCode}. Remaining due: ${formatVnd(res.invoice.amountDueVnd)}.`;
  } catch (err) {
    actionError.value = err instanceof Error ? err.message : 'Credit application failed';
  } finally {
    busy.value = false;
  }
}

async function handleLateFee() {
  if (!store.selectedInvoice) return;
  busy.value = true;
  actionError.value = '';
  actionNotice.value = '';
  try {
    const res = await api.applyLateFee(store.selectedInvoice.id);
    await store.refreshOverview();
    actionNotice.value = `Late fee on this invoice is now ${formatVnd(res.invoice.lateFeeVnd)}: ${res.invoice.referenceCode}, with a new VietQR.`;
  } catch (err) {
    actionError.value = err instanceof Error ? err.message : 'Late fee failed';
  } finally {
    busy.value = false;
  }
}

async function onMatchUndone(notice: string) {
  actionError.value = '';
  actionNotice.value = notice;
  await store.refreshOverview();
}

async function handleVoidInvoice() {
  if (!store.selectedInvoice) return;
  busy.value = true;
  actionError.value = '';
  actionNotice.value = '';
  try {
    const res = await api.voidInvoice(store.selectedInvoice.id, 'Voided via credit memo reversal');
    await store.refreshOverview();
    actionNotice.value = `Voided ${res.invoice.referenceCode} via balanced Credit Memo Reversal JE (DR 4100/4200 / CR 1200).`;
  } catch (err) {
    actionError.value = err instanceof Error ? err.message : 'Void failed';
  } finally {
    busy.value = false;
  }
}

/** Also after moving out: the account stays, and the next lease comes with a new code. */
const needsFirstSteps = computed(
  () =>
    !store.loading &&
    !store.error &&
    (store.buildings.length === 0 ||
      (store.user?.role === 'TENANT' && store.overview !== null && !store.overview.leases.some((l) => l.active))),
);

async function downloadCsv() {
  if (!store.overview) return;
  ledgerError.value = '';
  try {
    const url = URL.createObjectURL(await api.ledgerCsv(store.overview.building.id));
    const link = document.createElement('a');
    link.href = url;
    link.download = 'rentledger-gl.csv';
    link.click();
    URL.revokeObjectURL(url);
  } catch (err) {
    ledgerError.value = err instanceof Error ? err.message : 'Export failed';
  }
}

async function submitNewInvoice() {
  if (!formLeaseId.value || formElecMeter.value === '' || formWaterMeter.value === '') return;
  busy.value = true;
  issueMessage.value = '';
  try {
    const res = await api.issueInvoice({
      leaseId: formLeaseId.value,
      billingPeriod: formPeriod.value,
      daysOccupied: formDaysOccupied.value || formDaysInMonth.value,
      newElecMeter: formElecMeter.value,
      newWaterMeter: formWaterMeter.value,
      autoApplyCredit: formAutoApplyCredit.value,
    });
    await store.refreshOverview();
    store.selectedInvoiceId = res.invoice.id;
    selectLeaseForForm(formLeaseId.value);
    issueMessage.value = `Issued ${res.invoice.referenceCode} (${formatVnd(res.invoice.totalAmountVnd)}, credit applied: ${formatVnd(res.invoice.creditAppliedVnd)}).`;
    activeTab.value = 'invoices';
  } catch (err) {
    issueMessage.value = `Error: ${err instanceof Error ? err.message : 'failed'}`;
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <div v-if="!store.authChecked" class="min-h-screen bg-[#070b13] text-slate-400 flex items-center justify-center text-sm">
    Checking RentLedger session...
  </div>

  <AuthGate v-else-if="!store.user" :demo="store.demo" :notice="store.signInNotice" @authenticated="(u) => store.setAuthenticated(u)" />

  <div v-else class="min-h-screen bg-[#070b13] text-slate-100">
    <!-- Header -->
    <header class="sticky top-0 z-30 border-b border-slate-800/90 bg-[#070b13]/90 backdrop-blur-md">
      <div class="mx-auto flex max-w-7xl flex-wrap items-center justify-between gap-3 px-5 py-3">
        <div class="flex items-center gap-3">
          <div class="flex h-8 w-8 items-center justify-center rounded-lg border border-emerald-500/40 bg-emerald-500/15 text-emerald-400">
            <Landmark class="h-4 w-4" />
          </div>
          <div>
            <div class="flex items-center gap-2">
              <span class="font-semibold tracking-tight text-white">RentLedger</span>
              <span class="rounded bg-emerald-500/15 border border-emerald-500/30 px-1.5 py-0.5 font-mono text-[10px] font-bold text-emerald-300">
                v2.4
              </span>
              <span
                v-if="store.user.role === 'TENANT'"
                data-testid="tenant-isolation-badge"
                class="rounded bg-amber-500/15 border border-amber-500/30 px-2 py-0.5 font-mono text-[10px] font-semibold text-amber-300"
              >
                TENANT PORTAL · {{ store.user.unitCode ? `UNIT ${store.user.unitCode}` : 'NO LEASE YET' }}
              </span>
            </div>
            <p class="text-[11px] text-slate-400">
              EVN 6-Tier Billing · EMVCo VietQR · 8-Account Double-Entry Ledger
            </p>
          </div>
        </div>

        <div class="flex flex-wrap items-center gap-2.5">
          <div
            v-if="store.overview && isAccountant"
            data-testid="trial-balance-pill"
            class="hidden lg:flex items-center gap-1.5 rounded-full border px-3 py-1 font-mono text-[11px]"
            :class="
              store.overview.kpi.ledgerBalanced && store.overview.integrity.ok
                ? 'border-emerald-500/35 bg-emerald-500/10 text-emerald-300'
                : 'border-rose-500/40 bg-rose-500/15 text-rose-300'
            "
          >
            <Scale class="h-3.5 w-3.5" />
            Trial Balance: {{ store.overview.kpi.ledgerBalanced ? 'BALANCED (DR = CR)' : 'IMBALANCED' }}
            {{ store.overview.integrity.ok ? '· matches invoices' : '· DIFFERS FROM INVOICES' }}
          </div>
          <button
            type="button"
            class="inline-flex items-center gap-1 rounded-lg border border-slate-700 bg-slate-900 px-2.5 py-1.5 text-xs text-slate-200 hover:bg-slate-800"
            @click="store.refreshOverview()"
          >
            <RefreshCw class="h-3.5 w-3.5" />
          </button>
          <div class="flex items-center gap-2 rounded-lg border border-slate-800 bg-slate-900 px-2.5 py-1 text-xs">
            <ShieldCheck class="h-3.5 w-3.5 text-emerald-400" />
            <span class="font-medium text-slate-200">{{ store.user.name }}</span>
            <span class="rounded bg-slate-800 px-1.5 py-0.5 font-mono text-[10px] uppercase text-emerald-300">
              {{ store.user.role }}
            </span>
            <button
              type="button"
              title="Sign out"
              aria-label="Sign out"
              class="text-slate-400 hover:text-rose-300"
              @click="store.logout()"
            >
              <LogOut class="h-3.5 w-3.5" />
            </button>
          </div>
        </div>
      </div>

      <div class="mx-auto flex max-w-7xl items-center gap-1 overflow-x-auto px-5 border-t border-slate-800/60">
        <button
          type="button"
          class="shrink-0 inline-flex items-center gap-1.5 border-b-2 px-3 py-2.5 text-xs font-medium"
          :class="activeTab === 'invoices' ? 'border-emerald-400 text-emerald-300' : 'border-transparent text-slate-400 hover:text-slate-200'"
          @click="activeTab = 'invoices'"
        >
          <QrCode class="h-3.5 w-3.5" /> Invoices &amp; VietQR
        </button>
        <button
          v-if="isAccountant"
          type="button"
          class="shrink-0 inline-flex items-center gap-1.5 border-b-2 px-3 py-2.5 text-xs font-medium"
          :class="activeTab === 'queue' ? 'border-emerald-400 text-emerald-300' : 'border-transparent text-slate-400 hover:text-slate-200'"
          @click="activeTab = 'queue'"
        >
          <Inbox class="h-3.5 w-3.5" /> Reconciliation Queue
          <span
            v-if="store.overview && store.overview.kpi.unmatchedCount > 0"
            class="rounded-full bg-amber-500/20 px-1.5 py-0.5 font-mono text-[10px] text-amber-300"
          >
            {{ store.overview.kpi.unmatchedCount }}
          </span>
        </button>
        <button
          v-if="isAccountant"
          type="button"
          class="shrink-0 inline-flex items-center gap-1.5 border-b-2 px-3 py-2.5 text-xs font-medium"
          :class="activeTab === 'leases' ? 'border-emerald-400 text-emerald-300' : 'border-transparent text-slate-400 hover:text-slate-200'"
          @click="activeTab = 'leases'"
        >
          <KeyRound class="h-3.5 w-3.5" /> Leases &amp; Deposits (2200)
        </button>
        <button
          v-if="isAccountant"
          type="button"
          class="shrink-0 inline-flex items-center gap-1.5 border-b-2 px-3 py-2.5 text-xs font-medium"
          :class="activeTab === 'ledger' ? 'border-emerald-400 text-emerald-300' : 'border-transparent text-slate-400 hover:text-slate-200'"
          @click="activeTab = 'ledger'"
        >
          <FileSpreadsheet class="h-3.5 w-3.5" /> Double-Entry Ledger &amp; Audit
        </button>
        <button
          v-if="isAccountant"
          type="button"
          class="shrink-0 inline-flex items-center gap-1.5 border-b-2 px-3 py-2.5 text-xs font-medium"
          :class="activeTab === 'issue' ? 'border-emerald-400 text-emerald-300' : 'border-transparent text-slate-400 hover:text-slate-200'"
          @click="activeTab = 'issue'"
        >
          <PlusCircle class="h-3.5 w-3.5" /> Issue Monthly Bill
        </button>
        <button
          v-if="isLandlord"
          type="button"
          class="shrink-0 inline-flex items-center gap-1.5 border-b-2 px-3 py-2.5 text-xs font-medium"
          :class="activeTab === 'building' ? 'border-emerald-400 text-emerald-300' : 'border-transparent text-slate-400 hover:text-slate-200'"
          @click="activeTab = 'building'"
        >
          <Building2 class="h-3.5 w-3.5" /> Building
        </button>
        <button
          type="button"
          class="shrink-0 inline-flex items-center gap-1.5 border-b-2 px-3 py-2.5 text-xs font-medium"
          :class="activeTab === 'account' ? 'border-emerald-400 text-emerald-300' : 'border-transparent text-slate-400 hover:text-slate-200'"
          @click="activeTab = 'account'"
        >
          <UserCog class="h-3.5 w-3.5" /> Account
        </button>
      </div>
    </header>

    <main class="mx-auto max-w-7xl px-5 py-6 space-y-6">
      <div v-if="store.error" class="rounded-xl border border-rose-500/40 bg-rose-950/30 p-4 text-sm text-rose-200">
        {{ store.error }}
      </div>

      <!-- TAB 7: OWN ACCOUNT, AND THE PEOPLE (Landlord). Also without a building or a lease -->
      <AccountPanel v-if="activeTab === 'account'" :key="store.user.id" :user="store.user" @signed-out="store.leave()" />

      <FirstSteps
        v-else-if="needsFirstSteps"
        :role="store.user.role"
        @done="store.checkSession()"
      />

      <template v-if="store.overview && activeTab !== 'account'">
        <!-- KPI Strip -->
        <section class="grid grid-cols-2 lg:grid-cols-5 gap-4">
          <div class="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
            <div class="text-xs text-slate-400">Active Billed</div>
            <div class="mt-1 font-mono text-lg font-bold text-white">
              {{ formatVnd(store.overview.kpi.totalBilledVnd) }}
            </div>
            <div class="mt-1 text-[11px] text-slate-500 flex items-center gap-1">
              <Building2 class="h-3 w-3" /> {{ store.overview.building.name }}
            </div>
          </div>

          <div class="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
            <div class="text-xs text-slate-400">Reconciled Cash</div>
            <div class="mt-1 font-mono text-lg font-bold text-emerald-400">
              {{ formatVnd(store.overview.kpi.totalCollectedVnd) }}
            </div>
            <div class="mt-1 font-mono text-[11px] text-emerald-300/80">
              {{ store.overview.kpi.collectionRatePct }}% collected
            </div>
          </div>

          <div class="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
            <div class="text-xs text-slate-400">Accounts Receivable</div>
            <div class="mt-1 font-mono text-lg font-bold text-amber-300">
              {{ formatVnd(store.overview.kpi.totalOutstandingVnd) }}
            </div>
            <div class="mt-1 text-[11px] text-slate-500">Account 1200</div>
          </div>

          <div class="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
            <div class="text-xs text-slate-400">Tenant Credit (2100)</div>
            <div class="mt-1 font-mono text-lg font-bold text-sky-300">
              {{ formatVnd(store.overview.kpi.totalTenantCreditVnd) }}
            </div>
            <div class="mt-1 text-[11px] text-slate-500">Auto-offsets next bill</div>
          </div>

          <div class="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
            <div class="text-xs text-slate-400">Security Deposits</div>
            <div class="mt-1 font-mono text-lg font-bold text-purple-300">
              {{ formatVnd(store.overview.kpi.totalSecurityDepositVnd) }}
            </div>
            <div class="mt-1 text-[11px] text-slate-500">Account 2200 Liability</div>
          </div>
        </section>

        <!-- TAB 1: INVOICES & VIETQR RECONCILIATION -->
        <section v-if="activeTab === 'invoices'" class="grid grid-cols-1 lg:grid-cols-12 gap-5">
          <!-- Left: Invoice List -->
          <div class="lg:col-span-6 rounded-xl border border-slate-800 bg-slate-900/60 overflow-hidden h-fit">
            <div class="flex flex-wrap items-center justify-between gap-2 border-b border-slate-800 px-5 py-3">
              <span class="text-xs font-semibold uppercase tracking-wider text-slate-400">
                Invoices ({{ filteredInvoices.length }})
              </span>
              <div class="flex items-center gap-1">
                <button
                  v-for="st in (['ALL', 'UNPAID', 'PARTIALLY_PAID', 'PAID', 'VOIDED'] as const)"
                  :key="st"
                  type="button"
                  class="rounded px-2 py-0.5 font-mono text-[10px]"
                  :class="statusFilter === st ? 'bg-emerald-500/20 text-emerald-300' : 'text-slate-400 hover:text-white'"
                  @click="statusFilter = st"
                >
                  {{ st === 'PARTIALLY_PAID' ? 'PARTIAL' : st }}
                </button>
              </div>
            </div>
            <div class="divide-y divide-slate-800/80">
              <div
                v-for="inv in filteredInvoices"
                :key="inv.id"
                data-testid="invoice-row"
                class="flex items-center justify-between gap-3 px-5 py-3.5 cursor-pointer transition-colors"
                :class="
                  store.selectedInvoice?.id === inv.id
                    ? 'bg-emerald-500/10 border-l-2 border-emerald-400'
                    : 'hover:bg-slate-800/40'
                "
                @click="store.selectedInvoiceId = inv.id"
              >
                <div>
                  <div class="flex items-center gap-2">
                    <span class="font-mono text-xs font-bold text-emerald-300">{{ inv.unitCode }}</span>
                    <span class="text-sm font-semibold text-white">{{ inv.tenantName }}</span>
                    <span
                      v-if="inv.daysOccupied < inv.daysInMonth"
                      class="rounded bg-sky-500/15 px-1.5 py-0.5 font-mono text-[10px] text-sky-300"
                    >
                      Prorated {{ inv.daysOccupied }}/{{ inv.daysInMonth }}d
                    </span>
                  </div>
                  <div class="mt-1 font-mono text-[11px] text-slate-400">
                    {{ inv.referenceCode }} · {{ inv.billingPeriod }} · {{ inv.elecKwh }} kWh
                  </div>
                </div>

                <div class="text-right">
                  <div class="font-mono text-sm font-bold text-white">{{ formatVnd(inv.totalAmountVnd) }}</div>
                  <div class="mt-0.5 flex items-center justify-end gap-2">
                    <span v-if="inv.amountDueVnd > 0 && inv.paidAmountVnd > 0" class="font-mono text-[10px] text-amber-300">
                      Due {{ formatVnd(inv.amountDueVnd) }}
                    </span>
                    <span v-if="inv.daysOverdue > 0" class="rounded bg-rose-500/15 px-1.5 py-0.5 font-mono text-[10px] text-rose-300">
                      {{ inv.daysOverdue }}d late
                    </span>
                    <span
                      class="rounded px-2 py-0.5 font-mono text-[10px] font-semibold"
                      :class="{
                        'bg-emerald-500/15 text-emerald-300': inv.status === 'PAID',
                        'bg-amber-500/15 text-amber-300': inv.status === 'PARTIALLY_PAID',
                        'bg-rose-500/15 text-rose-300': inv.status === 'UNPAID',
                        'bg-slate-800 text-slate-400 line-through': inv.status === 'VOIDED',
                      }"
                    >
                      {{ inv.status }}
                    </span>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <!-- Right: Live VietQR + EVN 6-Tier Breakdown + FinTech Operations -->
          <div v-if="store.selectedInvoice" class="lg:col-span-6 space-y-4">
            <div class="rounded-xl border border-slate-800 bg-slate-900/60 p-5 space-y-4">
              <div class="flex flex-wrap items-start justify-between gap-4">
                <div class="space-y-1.5 flex-1">
                  <span class="font-mono text-xs text-emerald-400">
                    EMVCo NAPAS 247 VietQR · CRC-16 Verified
                  </span>
                  <h3 class="text-base font-bold text-white">
                    {{ store.selectedInvoice.unitCode }} — {{ store.selectedInvoice.tenantName }}
                  </h3>
                  <div class="font-mono text-xs text-slate-300">
                    Ref: <strong class="text-amber-300">{{ store.selectedInvoice.referenceCode }}</strong>
                  </div>
                  <div
                    data-testid="selected-due-date"
                    class="text-xs"
                    :class="store.selectedInvoice.daysOverdue > 0 ? 'text-rose-300' : 'text-slate-400'"
                  >
                    Pay by {{ store.selectedInvoice.dueDate }}
                    <span v-if="store.selectedInvoice.daysOverdue > 0">· {{ store.selectedInvoice.daysOverdue }} days late</span>
                  </div>
                  <div class="pt-2 space-y-1 text-xs">
                    <div class="flex justify-between">
                      <span class="text-slate-400">Rent ({{ store.selectedInvoice.daysOccupied }}/{{ store.selectedInvoice.daysInMonth }}d)</span>
                      <span class="font-mono">{{ formatVnd(store.selectedInvoice.rentAmountVnd) }}</span>
                    </div>
                    <div class="flex justify-between">
                      <span class="text-slate-400">Electricity ({{ store.selectedInvoice.elecKwh }} kWh EVN)</span>
                      <span class="font-mono">{{ formatVnd(store.selectedInvoice.elecAmountVnd) }}</span>
                    </div>
                    <div class="flex justify-between">
                      <span class="text-slate-400">Water ({{ store.selectedInvoice.waterM3 }} m³) + Service</span>
                      <span class="font-mono">{{ formatVnd(store.selectedInvoice.waterAmountVnd + store.selectedInvoice.serviceFeeVnd) }}</span>
                    </div>
                    <div v-if="store.selectedInvoice.lateFeeVnd > 0" class="flex justify-between text-rose-300">
                      <span>{{ store.selectedInvoice.kind === 'SETTLEMENT' ? 'Damage beyond the deposit' : 'Late Fee' }} (Account 4300)</span>
                      <span class="font-mono">+{{ formatVnd(store.selectedInvoice.lateFeeVnd) }}</span>
                    </div>
                    <div v-if="store.selectedInvoice.creditAppliedVnd > 0" class="flex justify-between text-sky-300">
                      <span>Advance Credit Applied (2100)</span>
                      <span class="font-mono">-{{ formatVnd(store.selectedInvoice.creditAppliedVnd) }}</span>
                    </div>
                    <div class="flex justify-between border-t border-slate-800 pt-1.5 font-semibold text-white">
                      <span>Remaining Due</span>
                      <span data-testid="selected-remaining-due" class="font-mono text-emerald-400">
                        {{ formatVnd(store.selectedInvoice.amountDueVnd) }}
                      </span>
                    </div>
                  </div>
                </div>

                <div class="rounded-xl bg-white p-2 shadow-lg shrink-0">
                  <img v-if="qrDataUrl" data-testid="vietqr-img" :src="qrDataUrl" alt="VietQR" class="h-40 w-40" />
                </div>
              </div>

              <div v-if="actionNotice" class="rounded-lg border border-emerald-500/40 bg-emerald-950/30 px-3 py-2 text-xs text-emerald-200">
                {{ actionNotice }}
              </div>
              <div v-if="actionError" role="alert" class="rounded-lg border border-rose-500/40 bg-rose-950/40 px-3 py-2 text-xs text-rose-200">
                {{ actionError }}
              </div>

              <!-- FinTech Invoice Actions (Accountant / Landlord) -->
              <div v-if="isAccountant" class="border-t border-slate-800 pt-3 flex flex-wrap gap-2">
                <button
                  v-if="selectedLease && selectedLease.creditBalanceVnd > 0 && store.selectedInvoice.amountDueVnd > 0"
                  type="button"
                  :disabled="busy"
                  class="inline-flex items-center gap-1 rounded-lg border border-sky-500/40 bg-sky-500/15 px-3 py-1.5 text-xs font-semibold text-sky-200 hover:bg-sky-500/25 disabled:opacity-40"
                  @click="handleApplyCredit()"
                >
                  <Coins class="h-3.5 w-3.5" /> Apply Credit ({{ formatVnd(selectedLease.creditBalanceVnd) }})
                </button>
                <button
                  v-if="store.selectedInvoice.lateFeeChargeableVnd > 0"
                  type="button"
                  :disabled="busy"
                  class="inline-flex items-center gap-1 rounded-lg border border-amber-500/40 bg-amber-500/15 px-3 py-1.5 text-xs font-semibold text-amber-200 hover:bg-amber-500/25 disabled:opacity-40"
                  @click="handleLateFee()"
                >
                  <Percent class="h-3.5 w-3.5" /> Charge Late Fee ({{ formatVnd(store.selectedInvoice.lateFeeChargeableVnd) }}, {{ store.selectedInvoice.daysOverdue }} days late)
                </button>
                <button
                  v-if="isLandlord && store.selectedInvoice.status === 'UNPAID' && store.selectedInvoice.paidAmountVnd === 0"
                  type="button"
                  :disabled="busy"
                  class="inline-flex items-center gap-1 rounded-lg border border-rose-500/40 bg-rose-500/15 px-3 py-1.5 text-xs font-semibold text-rose-200 hover:bg-rose-500/25 disabled:opacity-40"
                  @click="handleVoidInvoice()"
                >
                  <Ban class="h-3.5 w-3.5" /> Void Invoice (Reversal JE)
                </button>
              </div>

              <InvoiceTransfers
                v-if="isAccountant"
                :invoice="store.selectedInvoice"
                :user-role="store.user.role"
                @undone="onMatchUndone"
              />

              <!-- Bank Webhook Simulator (Accountant / Landlord) -->
              <div v-if="isAccountant && store.demo" class="border-t border-slate-800 pt-4 space-y-2.5">
                <div class="flex items-center gap-1.5 text-xs font-semibold text-slate-200">
                  <Zap class="h-3.5 w-3.5 text-amber-400" />
                  Bank / SePay Webhook Auto-Reconciliation Simulator
                </div>
                <div class="flex flex-wrap gap-2">
                  <button
                    type="button"
                    :disabled="busy || store.selectedInvoice.amountDueVnd === 0"
                    class="rounded-lg bg-emerald-500 px-3 py-1.5 text-xs font-semibold text-slate-950 hover:bg-emerald-400 disabled:opacity-40"
                    @click="runSim('exact')"
                  >
                    Pay Exact Remaining
                  </button>
                  <button
                    type="button"
                    :disabled="busy || store.selectedInvoice.amountDueVnd === 0"
                    class="rounded-lg border border-amber-500/40 bg-amber-500/15 px-3 py-1.5 text-xs font-semibold text-amber-200 hover:bg-amber-500/25 disabled:opacity-40"
                    @click="runSim('partial')"
                  >
                    Pay 50% Partial (Updates QR)
                  </button>
                  <button
                    type="button"
                    :disabled="busy || store.selectedInvoice.amountDueVnd === 0"
                    class="rounded-lg border border-sky-500/40 bg-sky-500/15 px-3 py-1.5 text-xs font-semibold text-sky-200 hover:bg-sky-500/25 disabled:opacity-40"
                    @click="runSim('overpay')"
                  >
                    Overpay +300k (Credits Acc 2100)
                  </button>
                  <button
                    type="button"
                    :disabled="busy"
                    class="rounded-lg border border-purple-500/40 bg-purple-500/15 px-3 py-1.5 text-xs font-semibold text-purple-200 hover:bg-purple-500/25 disabled:opacity-40"
                    @click="runSim('unmatched')"
                  >
                    Send Unmatched Transfer
                  </button>
                  <button
                    type="button"
                    :disabled="busy || !store.lastTxId"
                    class="inline-flex items-center gap-1 rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 text-xs text-slate-300 hover:bg-slate-800 disabled:opacity-40"
                    @click="runSim('replay')"
                  >
                    <Repeat class="h-3 w-3" /> Replay Last Tx
                  </button>
                </div>

                <div
                  v-if="store.lastRecon"
                  data-testid="last-recon-banner"
                  class="rounded-lg border border-slate-800 bg-slate-950 p-3 font-mono text-[11px] text-emerald-300"
                >
                  tx={{ store.lastRecon.externalTxId }} · outcome={{ store.lastRecon.outcome }} ·
                  deduplicated={{ store.lastRecon.deduplicated }} ·
                  applied={{ formatVnd(store.lastRecon.appliedToInvoiceVnd) }}
                  <span v-if="store.lastRecon.overpaymentCreditedVnd > 0">
                    · credited={{ formatVnd(store.lastRecon.overpaymentCreditedVnd) }}
                  </span>
                </div>
              </div>
            </div>

            <!-- EVN 6-Tier Breakdown -->
            <div class="rounded-xl border border-slate-800 bg-slate-900/60 overflow-hidden">
              <div class="border-b border-slate-800 px-4 py-2.5 text-xs font-semibold text-slate-300">
                EVN 6-Tier Progressive Electricity Breakdown ({{ store.selectedInvoice.elecKwh }} kWh)
              </div>
              <table class="w-full text-left text-xs">
                <thead class="bg-slate-950/60 font-mono text-[10px] uppercase text-slate-500">
                  <tr>
                    <th class="px-4 py-2">Tier</th>
                    <th class="px-2 py-2">Range</th>
                    <th class="px-2 py-2 text-right">kWh</th>
                    <th class="px-2 py-2 text-right">Rate</th>
                    <th class="px-4 py-2 text-right">Subtotal</th>
                  </tr>
                </thead>
                <tbody class="divide-y divide-slate-800/70 font-mono">
                  <tr v-for="t in elecTiers" :key="t.tier">
                    <td class="px-4 py-1.5 text-slate-400">Bậc {{ t.tier }}</td>
                    <td class="px-2 py-1.5 text-slate-300">{{ t.rangeLabel }}</td>
                    <td class="px-2 py-1.5 text-right">{{ t.kwhUsed }}</td>
                    <td class="px-2 py-1.5 text-right text-slate-400">{{ formatVnd(t.unitPriceVnd) }}</td>
                    <td class="px-4 py-1.5 text-right text-emerald-300">{{ formatVnd(t.subtotalVnd) }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
        </section>

        <!-- TAB 2: UNMATCHED RECONCILIATION QUEUE -->
        <section v-if="activeTab === 'queue' && isAccountant">
          <ReconciliationQueue
            :unmatched="store.overview.unmatchedWebhooks"
            :invoices="store.overview.invoices"
            :user-role="store.user.role"
            @matched="store.refreshOverview()"
          />
        </section>

        <!-- TAB 3: LEASES & SECURITY DEPOSITS (2200) -->
        <section v-if="activeTab === 'leases' && isAccountant">
          <LeasesDepositView
            :key="store.overview.building.id"
            :building-id="store.overview.building.id"
            :leases="store.overview.leases"
            :invoices="store.overview.invoices"
            :user-role="store.user.role"
            @updated="store.refreshOverview()"
          />
        </section>

        <!-- TAB 4: DOUBLE-ENTRY LEDGER, TRIAL BALANCE & AUDIT -->
        <section v-if="activeTab === 'ledger' && isAccountant" class="space-y-5">
          <div class="rounded-xl border border-slate-800 bg-slate-900/60 overflow-hidden">
            <div class="flex flex-wrap items-center justify-between gap-2 border-b border-slate-800 px-5 py-3">
              <span class="text-sm font-semibold text-white">Live 8-Account Trial Balance (Double-Entry Proof)</span>
              <div class="flex items-center gap-3">
                <span class="inline-flex items-center gap-1 font-mono text-xs text-emerald-300">
                  <CheckCircle2 class="h-3.5 w-3.5" />
                  Total DR {{ formatVnd(store.overview.trialBalance.totalDebits) }} = Total CR
                  {{ formatVnd(store.overview.trialBalance.totalCredits) }}
                </span>
                <button
                  type="button"
                  class="inline-flex items-center gap-1 rounded-lg border border-emerald-500/40 bg-emerald-500/15 px-3 py-1 text-xs font-semibold text-emerald-200 hover:bg-emerald-500/25"
                  @click="downloadCsv()"
                >
                  <Download class="h-3.5 w-3.5" /> Export CSV
                </button>
              </div>
            </div>
            <p v-if="ledgerError" role="alert" class="px-5 py-2 text-xs text-rose-300">{{ ledgerError }}</p>
            <p v-if="!store.overview.integrity.ok" data-testid="integrity-warning" role="alert" class="border-b border-rose-500/40 bg-rose-950/40 px-5 py-2.5 text-xs text-rose-200">
              The ledger does not agree with invoices, leases and waiting transfers. Receivables {{ formatVnd(store.overview.integrity.receivableDiffVnd) }}, tenant credit
              {{ formatVnd(store.overview.integrity.creditDiffVnd) }}, deposits {{ formatVnd(store.overview.integrity.depositDiffVnd) }}, waiting transfers
              {{ formatVnd(store.overview.integrity.unidentifiedDiffVnd) }}. Compare the
              payments with your bank statement before you settle or bill anything else.
            </p>
            <table class="w-full text-left text-xs">
              <thead class="bg-slate-950/60 font-mono text-[10px] uppercase text-slate-400">
                <tr>
                  <th class="px-5 py-2.5">Code</th>
                  <th class="px-3 py-2.5">Account Name</th>
                  <th class="px-3 py-2.5 text-right">Total Debits</th>
                  <th class="px-3 py-2.5 text-right">Total Credits</th>
                  <th class="px-5 py-2.5 text-right">Net Balance</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-slate-800/70 font-mono">
                <tr v-for="acc in store.overview.trialBalance.accounts" :key="acc.accountCode">
                  <td class="px-5 py-2.5 text-emerald-400 font-bold">{{ acc.accountCode }}</td>
                  <td class="px-3 py-2.5 font-sans text-slate-200">{{ acc.accountName }}</td>
                  <td class="px-3 py-2.5 text-right">{{ formatVnd(acc.totalDebits) }}</td>
                  <td class="px-3 py-2.5 text-right">{{ formatVnd(acc.totalCredits) }}</td>
                  <td class="px-5 py-2.5 text-right font-bold text-white">{{ formatVnd(acc.netBalance) }}</td>
                </tr>
              </tbody>
            </table>
          </div>

          <div class="grid grid-cols-1 lg:grid-cols-12 gap-5">
            <div class="lg:col-span-8 rounded-xl border border-slate-800 bg-slate-900/60 overflow-hidden">
              <div class="border-b border-slate-800 px-5 py-3 text-sm font-semibold text-white">
                Immutable Journal Entries ({{ store.overview.journal.length }})
              </div>
              <div class="divide-y divide-slate-800/80 max-h-[540px] overflow-y-auto">
                <div v-for="je in store.overview.journal" :key="je.id" class="p-4 space-y-2">
                  <div class="flex flex-wrap items-center justify-between gap-2 text-xs">
                    <div class="flex items-center gap-2">
                      <span class="rounded bg-slate-800 px-2 py-0.5 font-mono text-[10px] text-sky-300">
                        {{ je.eventType }}
                      </span>
                      <span class="font-medium text-slate-100">{{ je.description }}</span>
                    </div>
                    <span class="font-mono text-[11px] text-slate-500">
                      {{ new Date(je.postedAt).toLocaleString() }}
                    </span>
                  </div>
                  <div class="grid grid-cols-1 sm:grid-cols-3 gap-2 font-mono text-[11px]">
                    <div
                      v-for="l in je.lines"
                      :key="l.id"
                      class="rounded-lg border border-slate-800 bg-slate-950 px-3 py-1.5 flex justify-between"
                    >
                      <span class="text-slate-400">{{ l.accountCode }} {{ l.accountName }}</span>
                      <span :class="l.debitVnd > 0 ? 'text-emerald-300' : 'text-amber-300'">
                        {{ l.debitVnd > 0 ? `DR ${formatVnd(l.debitVnd)}` : `CR ${formatVnd(l.creditVnd)}` }}
                      </span>
                    </div>
                  </div>
                </div>
              </div>
            </div>

            <div class="lg:col-span-4 rounded-xl border border-slate-800 bg-slate-900/60 overflow-hidden h-fit">
              <div class="border-b border-slate-800 px-4 py-3 text-sm font-semibold text-white">
                Governance Audit Trail ({{ store.auditLogs.length }})
              </div>
              <div class="divide-y divide-slate-800/70 max-h-[540px] overflow-y-auto">
                <div v-if="store.auditLogs.length === 0" class="p-4 text-xs text-slate-500">
                  No staff actions logged yet.
                </div>
                <div v-for="log in store.auditLogs" :key="log.id" class="px-4 py-2.5 text-xs space-y-0.5">
                  <div class="flex justify-between font-mono text-[11px]">
                    <span class="text-emerald-300">{{ log.action }}</span>
                    <span class="text-slate-500">{{ log.resourceId }}</span>
                  </div>
                  <div class="text-[11px] text-slate-400">{{ log.actorEmail }}</div>
                  <div class="text-[11px] text-slate-500 truncate">{{ log.detail }}</div>
                </div>
              </div>
            </div>
          </div>
        </section>

        <!-- TAB 5: ISSUE NEW MONTHLY INVOICE -->
        <section v-if="activeTab === 'issue' && isAccountant" class="max-w-xl rounded-xl border border-slate-800 bg-slate-900/60 p-6 space-y-4">
          <h3 class="text-sm font-semibold text-white">
            Issue Monthly Invoice (EVN 6-Tier + Proration + Auto-Credit 2100 + VietQR)
          </h3>
          <form class="space-y-3 text-xs" @submit.prevent="submitNewInvoice()">
            <div>
              <label class="block text-slate-400 mb-1">Active Apartment Lease</label>
              <select
                :value="formLeaseId"
                aria-label="Apartment Lease"
                class="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-white"
                @change="selectLeaseForForm(($event.target as HTMLSelectElement).value)"
              >
                <option
                  v-for="l in store.overview.leases.filter((x) => x.active)"
                  :key="l.id"
                  :value="l.id"
                >
                  {{ l.unitCode }} — {{ l.tenantName }} (Prev: {{ l.lastElecMeter }} kWh · Credit: {{ formatVnd(l.creditBalanceVnd) }})
                </option>
              </select>
            </div>
            <div class="grid grid-cols-2 gap-3">
              <div>
                <label for="billing-period" class="block text-slate-400 mb-1">Billing Period (YYYY-MM)</label>
                <input id="billing-period" v-model="formPeriod" type="month" required class="[color-scheme:dark] w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 font-mono text-white" />
              </div>
              <div>
                <label class="block text-slate-400 mb-1">Days Occupied (empty: all {{ formDaysInMonth }})</label>
                <input v-model.number="formDaysOccupied" type="number" min="1" :max="formDaysInMonth" class="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 font-mono text-white" />
              </div>
            </div>
            <div class="grid grid-cols-2 gap-3">
              <div>
                <label for="new-elec" class="block text-slate-400 mb-1">New Electricity Meter (kWh)</label>
                <input id="new-elec" v-model.number="formElecMeter" required type="number" :min="formLease?.lastElecMeter" :placeholder="`before: ${formLease?.lastElecMeter ?? ''}`" class="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 font-mono text-white" />
              </div>
              <div>
                <label for="new-water" class="block text-slate-400 mb-1">New Water Meter (m³)</label>
                <input id="new-water" v-model.number="formWaterMeter" required type="number" :min="formLease?.lastWaterMeter" :placeholder="`before: ${formLease?.lastWaterMeter ?? ''}`" class="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 font-mono text-white" />
              </div>
            </div>
            <label class="flex items-center gap-2 text-slate-300">
              <input v-model="formAutoApplyCredit" type="checkbox" class="accent-emerald-500" />
              Auto-apply tenant's Account 2100 advance credit balance (if any)
            </label>
            <button
              type="submit"
              :disabled="busy"
              class="w-full rounded-lg bg-emerald-500 py-2.5 text-xs font-bold text-slate-950 hover:bg-emerald-400 disabled:opacity-50"
            >
              Calculate EVN Tiers, Generate VietQR &amp; Post Ledger Entry
            </button>
            <p v-if="issueMessage" class="font-mono text-emerald-300">{{ issueMessage }}</p>
          </form>
        </section>

        <!-- TAB 6: BUILDING AND BANK ACCOUNT (Landlord) -->
        <section v-if="activeTab === 'building' && isLandlord" class="max-w-2xl rounded-xl border border-slate-800 bg-slate-900/60 p-6">
          <BuildingForm :key="store.overview.building.id" :building="store.overview.building" @saved="store.refreshOverview()" />
        </section>
      </template>
    </main>
  </div>
</template>

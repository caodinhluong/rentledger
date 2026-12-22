<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import QRCode from 'qrcode';
import {
  Building2,
  CheckCircle2,
  FileSpreadsheet,
  Landmark,
  PlusCircle,
  QrCode,
  RefreshCw,
  Repeat,
  Scale,
  Zap,
} from 'lucide-vue-next';
import { api, formatVnd, type TierBreakdown } from './api';
import { useRentStore } from './stores/rentStore';

const store = useRentStore();
const activeTab = ref<'invoices' | 'ledger' | 'issue'>('invoices');
const qrDataUrl = ref('');
const busy = ref(false);

// Issue new invoice form state
const formLeaseId = ref('');
const formPeriod = ref('2027-01');
const formDaysOccupied = ref(30);
const formElecMeter = ref(0);
const formWaterMeter = ref(0);
const issueMessage = ref('');

onMounted(() => {
  void store.bootstrap();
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
    if (leases && leases.length > 0 && !formLeaseId.value) {
      selectLeaseForForm(leases[0]!.id);
    }
  },
  { immediate: true },
);

function selectLeaseForForm(leaseId: string) {
  formLeaseId.value = leaseId;
  const lease = store.overview?.leases.find((l) => l.id === leaseId);
  if (lease) {
    formElecMeter.value = lease.lastElecMeter + 245;
    formWaterMeter.value = lease.lastWaterMeter + 9;
  }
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

async function runSim(mode: 'exact' | 'partial' | 'overpay' | 'replay') {
  busy.value = true;
  try {
    await store.simulatePayment(mode);
  } finally {
    busy.value = false;
  }
}

async function submitNewInvoice() {
  if (!formLeaseId.value) return;
  busy.value = true;
  issueMessage.value = '';
  try {
    const res = await api.issueInvoice({
      leaseId: formLeaseId.value,
      billingPeriod: formPeriod.value,
      daysOccupied: formDaysOccupied.value,
      daysInMonth: 30,
      newElecMeter: formElecMeter.value,
      newWaterMeter: formWaterMeter.value,
    });
    await store.refreshOverview();
    store.selectedInvoiceId = res.invoice.id;
    issueMessage.value = `Issued ${res.invoice.referenceCode} (${formatVnd(res.invoice.totalAmountVnd)}) and posted balanced AR/Revenue journal entry.`;
    activeTab.value = 'invoices';
  } catch (err) {
    issueMessage.value = `Error: ${err instanceof Error ? err.message : 'failed'}`;
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <div class="min-h-screen bg-[#070b13] text-slate-100">
    <!-- Header -->
    <header class="sticky top-0 z-30 border-b border-slate-800/90 bg-[#070b13]/90 backdrop-blur-md">
      <div class="mx-auto flex max-w-7xl flex-wrap items-center justify-between gap-3 px-5 py-3.5">
        <div class="flex items-center gap-3">
          <div class="flex h-8 w-8 items-center justify-center rounded-lg border border-emerald-500/40 bg-emerald-500/15 text-emerald-400">
            <Landmark class="h-4 w-4" />
          </div>
          <div>
            <div class="flex items-center gap-2">
              <span class="font-semibold tracking-tight text-white">RentLedger</span>
              <span class="rounded bg-slate-800 px-1.5 py-0.5 font-mono text-[10px] text-emerald-300">
                Java 21 + Spring Boot 3 + Vue 3
              </span>
            </div>
            <p class="text-[11px] text-slate-400">
              EVN 6-Tier Billing, EMVCo VietQR &amp; Double-Entry Auto-Reconciliation
            </p>
          </div>
        </div>

        <div class="flex items-center gap-3">
          <div
            v-if="store.overview"
            class="hidden md:flex items-center gap-1.5 rounded-full border px-3 py-1 font-mono text-[11px]"
            :class="
              store.overview.kpi.ledgerBalanced
                ? 'border-emerald-500/35 bg-emerald-500/10 text-emerald-300'
                : 'border-rose-500/40 bg-rose-500/15 text-rose-300'
            "
          >
            <Scale class="h-3.5 w-3.5" />
            Trial Balance: {{ store.overview.kpi.ledgerBalanced ? 'BALANCED (DR = CR)' : 'IMBALANCED' }}
          </div>
          <button
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 bg-slate-900 px-3 py-1.5 text-xs text-slate-200 hover:bg-slate-800"
            @click="store.refreshOverview()"
          >
            <RefreshCw class="h-3.5 w-3.5" /> Refresh
          </button>
        </div>
      </div>

      <div class="mx-auto flex max-w-7xl items-center gap-1 px-5 border-t border-slate-800/60">
        <button
          type="button"
          class="inline-flex items-center gap-2 border-b-2 px-3.5 py-2.5 text-xs font-medium"
          :class="activeTab === 'invoices' ? 'border-emerald-400 text-emerald-300' : 'border-transparent text-slate-400 hover:text-slate-200'"
          @click="activeTab = 'invoices'"
        >
          <QrCode class="h-3.5 w-3.5" /> Invoices &amp; VietQR Reconciliation
        </button>
        <button
          type="button"
          class="inline-flex items-center gap-2 border-b-2 px-3.5 py-2.5 text-xs font-medium"
          :class="activeTab === 'ledger' ? 'border-emerald-400 text-emerald-300' : 'border-transparent text-slate-400 hover:text-slate-200'"
          @click="activeTab = 'ledger'"
        >
          <FileSpreadsheet class="h-3.5 w-3.5" /> Double-Entry Ledger &amp; Trial Balance
        </button>
        <button
          type="button"
          class="inline-flex items-center gap-2 border-b-2 px-3.5 py-2.5 text-xs font-medium"
          :class="activeTab === 'issue' ? 'border-emerald-400 text-emerald-300' : 'border-transparent text-slate-400 hover:text-slate-200'"
          @click="activeTab = 'issue'"
        >
          <PlusCircle class="h-3.5 w-3.5" /> Issue Monthly Bill (EVN Meter)
        </button>
      </div>
    </header>

    <main class="mx-auto max-w-7xl px-5 py-6 space-y-6">
      <div v-if="store.error" class="rounded-xl border border-rose-500/40 bg-rose-950/30 p-4 text-sm text-rose-200">
        {{ store.error }}
      </div>

      <template v-if="store.overview">
        <!-- KPI Strip -->
        <section class="grid grid-cols-2 lg:grid-cols-4 gap-4">
          <div class="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
            <div class="text-xs text-slate-400">Total Billed</div>
            <div class="mt-1 font-mono text-xl font-bold text-white">
              {{ formatVnd(store.overview.kpi.totalBilledVnd) }}
            </div>
            <div class="mt-1 text-[11px] text-slate-500 flex items-center gap-1">
              <Building2 class="h-3 w-3" /> {{ store.overview.building.name }}
            </div>
          </div>

          <div class="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
            <div class="text-xs text-slate-400">Auto-Reconciled Cash</div>
            <div class="mt-1 font-mono text-xl font-bold text-emerald-400">
              {{ formatVnd(store.overview.kpi.totalCollectedVnd) }}
            </div>
            <div class="mt-1 font-mono text-[11px] text-emerald-300/80">
              {{ store.overview.kpi.collectionRatePct }}% collection rate
            </div>
          </div>

          <div class="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
            <div class="text-xs text-slate-400">Accounts Receivable (Due)</div>
            <div class="mt-1 font-mono text-xl font-bold text-amber-300">
              {{ formatVnd(store.overview.kpi.totalOutstandingVnd) }}
            </div>
            <div class="mt-1 text-[11px] text-slate-500">Account 1200</div>
          </div>

          <div class="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
            <div class="text-xs text-slate-400">Tenant Overpayment Credit</div>
            <div class="mt-1 font-mono text-xl font-bold text-sky-300">
              {{ formatVnd(store.overview.kpi.totalTenantCreditVnd) }}
            </div>
            <div class="mt-1 text-[11px] text-slate-500">Account 2100 Liability</div>
          </div>
        </section>

        <!-- TAB 1: INVOICES & VIETQR RECONCILIATION -->
        <section v-if="activeTab === 'invoices'" class="grid grid-cols-1 lg:grid-cols-12 gap-5">
          <!-- Left: Invoice List -->
          <div class="lg:col-span-6 rounded-xl border border-slate-800 bg-slate-900/60 overflow-hidden">
            <div class="border-b border-slate-800 px-5 py-3 text-xs font-semibold uppercase tracking-wider text-slate-400">
              Monthly Invoices ({{ store.overview.invoices.length }})
            </div>
            <div class="divide-y divide-slate-800/80">
              <div
                v-for="inv in store.overview.invoices"
                :key="inv.id"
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
                    {{ inv.referenceCode }} · {{ inv.elecKwh }} kWh · {{ inv.waterM3 }} m³
                  </div>
                </div>

                <div class="text-right">
                  <div class="font-mono text-sm font-bold text-white">{{ formatVnd(inv.totalAmountVnd) }}</div>
                  <div class="mt-0.5 flex items-center justify-end gap-2">
                    <span v-if="inv.amountDueVnd > 0 && inv.paidAmountVnd > 0" class="font-mono text-[10px] text-amber-300">
                      Due {{ formatVnd(inv.amountDueVnd) }}
                    </span>
                    <span
                      class="rounded px-2 py-0.5 font-mono text-[10px] font-semibold"
                      :class="{
                        'bg-emerald-500/15 text-emerald-300': inv.status === 'PAID',
                        'bg-amber-500/15 text-amber-300': inv.status === 'PARTIALLY_PAID',
                        'bg-rose-500/15 text-rose-300': inv.status === 'UNPAID',
                      }"
                    >
                      {{ inv.status }}
                    </span>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <!-- Right: Live VietQR + EVN 6-Tier Breakdown + Webhook Simulator -->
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
                  <div class="text-xs text-slate-400">
                    {{ store.overview.building.bankName }} · {{ store.overview.building.bankAccountNo }}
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
                    <div class="flex justify-between border-t border-slate-800 pt-1.5 font-semibold text-white">
                      <span>Remaining Due</span>
                      <span class="font-mono text-emerald-400">{{ formatVnd(store.selectedInvoice.amountDueVnd) }}</span>
                    </div>
                  </div>
                </div>

                <div class="rounded-xl bg-white p-2 shadow-lg shrink-0">
                  <img v-if="qrDataUrl" :src="qrDataUrl" alt="VietQR" class="h-40 w-40" />
                </div>
              </div>

              <!-- Webhook Simulator Controls -->
              <div class="border-t border-slate-800 pt-4 space-y-2.5">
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
                    :disabled="busy || !store.lastTxId"
                    class="inline-flex items-center gap-1 rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 text-xs text-slate-300 hover:bg-slate-800 disabled:opacity-40"
                    @click="runSim('replay')"
                  >
                    <Repeat class="h-3 w-3" /> Replay Last Tx
                  </button>
                </div>

                <div
                  v-if="store.lastRecon"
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

        <!-- TAB 2: DOUBLE-ENTRY LEDGER & TRIAL BALANCE -->
        <section v-if="activeTab === 'ledger'" class="space-y-5">
          <div class="rounded-xl border border-slate-800 bg-slate-900/60 overflow-hidden">
            <div class="flex items-center justify-between border-b border-slate-800 px-5 py-3">
              <span class="text-sm font-semibold text-white">Live Trial Balance (Double-Entry Proof)</span>
              <span class="inline-flex items-center gap-1 font-mono text-xs text-emerald-300">
                <CheckCircle2 class="h-3.5 w-3.5" />
                Total DR {{ formatVnd(store.overview.trialBalance.totalDebits) }} = Total CR
                {{ formatVnd(store.overview.trialBalance.totalCredits) }}
              </span>
            </div>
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

          <div class="rounded-xl border border-slate-800 bg-slate-900/60 overflow-hidden">
            <div class="border-b border-slate-800 px-5 py-3 text-sm font-semibold text-white">
              Immutable Journal Entries ({{ store.overview.journal.length }})
            </div>
            <div class="divide-y divide-slate-800/80">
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
        </section>

        <!-- TAB 3: ISSUE NEW MONTHLY INVOICE -->
        <section v-if="activeTab === 'issue'" class="max-w-xl rounded-xl border border-slate-800 bg-slate-900/60 p-6 space-y-4">
          <h3 class="text-sm font-semibold text-white">
            Issue Monthly Invoice (EVN 6-Tier + Proration + VietQR)
          </h3>
          <div class="space-y-3 text-xs">
            <div>
              <label class="block text-slate-400 mb-1">Apartment Lease</label>
              <select
                :value="formLeaseId"
                class="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-white"
                @change="selectLeaseForForm(($event.target as HTMLSelectElement).value)"
              >
                <option v-for="l in store.overview.leases" :key="l.id" :value="l.id">
                  {{ l.unitCode }} — {{ l.tenantName }} (Prev Elec: {{ l.lastElecMeter }}, Water: {{ l.lastWaterMeter }})
                </option>
              </select>
            </div>
            <div class="grid grid-cols-2 gap-3">
              <div>
                <label class="block text-slate-400 mb-1">Billing Period (YYYY-MM)</label>
                <input v-model="formPeriod" class="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 font-mono text-white" />
              </div>
              <div>
                <label class="block text-slate-400 mb-1">Days Occupied (out of 30)</label>
                <input v-model.number="formDaysOccupied" type="number" min="1" max="30" class="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 font-mono text-white" />
              </div>
            </div>
            <div class="grid grid-cols-2 gap-3">
              <div>
                <label class="block text-slate-400 mb-1">New Electricity Meter (kWh)</label>
                <input v-model.number="formElecMeter" type="number" class="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 font-mono text-white" />
              </div>
              <div>
                <label class="block text-slate-400 mb-1">New Water Meter (m³)</label>
                <input v-model.number="formWaterMeter" type="number" class="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 font-mono text-white" />
              </div>
            </div>
            <button
              type="button"
              :disabled="busy"
              class="w-full rounded-lg bg-emerald-500 py-2.5 text-xs font-bold text-slate-950 hover:bg-emerald-400 disabled:opacity-50"
              @click="submitNewInvoice()"
            >
              Calculate EVN Tiers, Generate VietQR &amp; Post Ledger Entry
            </button>
            <p v-if="issueMessage" class="font-mono text-emerald-300">{{ issueMessage }}</p>
          </div>
        </section>
      </template>
    </main>
  </div>
</template>

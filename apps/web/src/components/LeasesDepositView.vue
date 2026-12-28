<script setup lang="ts">
import { computed, ref } from 'vue';
import { DoorOpen, PlusCircle, ShieldCheck, UserPlus } from 'lucide-vue-next';
import { api, canRole, formatVnd, type InvoiceItem, type LeaseItem, type UserRole } from '../api';

const props = defineProps<{
  buildingId: string;
  leases: LeaseItem[];
  invoices: InvoiceItem[];
  userRole?: UserRole;
}>();

const emit = defineEmits<{ updated: [] }>();

const isLandlord = computed(() => canRole(props.userRole, 'LANDLORD'));

// New Lease state
const unitCode = ref('P401');
const tenantName = ref('');
const tenantPhone = ref('0909123456');
const occupants = ref(2);
const monthlyRentVnd = ref(4_500_000);
const securityDepositVnd = ref(4_500_000);
const initialElecMeter = ref(100);
const initialWaterMeter = ref(10);

// Move-out settlement state
const settlingLease = ref<LeaseItem | null>(null);
const damageFeeVnd = ref(200_000);
const settleNote = ref('Standard move-out inspection');
const busy = ref(false);
const notice = ref('');
const error = ref('');

function openArForLease(leaseId: string): number {
  return props.invoices
    .filter((i) => i.leaseId === leaseId && (i.status === 'UNPAID' || i.status === 'PARTIALLY_PAID'))
    .reduce((acc, i) => acc + i.amountDueVnd, 0);
}

const settlementPreview = computed(() => {
  if (!settlingLease.value) return null;
  const pool = settlingLease.value.securityDepositVnd + settlingLease.value.creditBalanceVnd;
  const openAr = openArForLease(settlingLease.value.id);
  const claims = openAr + Math.max(0, damageFeeVnd.value);
  return {
    pool,
    openAr,
    damage: Math.max(0, damageFeeVnd.value),
    refund: Math.max(0, pool - claims),
    owed: Math.max(0, claims - pool),
  };
});

const invitation = ref<{ who: string; code: string; expiresAt: string } | null>(null);

async function invite(lease: LeaseItem | null) {
  busy.value = true;
  error.value = '';
  invitation.value = null;
  try {
    const res = await api.invite(lease ? 'TENANT' : 'ACCOUNTANT', lease?.id ?? null);
    invitation.value = {
      who: lease ? `${lease.tenantName} (${lease.unitCode})` : 'an accountant',
      code: res.code,
      expiresAt: new Date(res.expiresAt).toLocaleDateString(),
    };
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'Invitation failed';
  } finally {
    busy.value = false;
  }
}

async function submitNewLease() {
  if (!tenantName.value.trim()) return;
  busy.value = true;
  error.value = '';
  notice.value = '';
  try {
    const res = await api.createLease({
      buildingId: props.buildingId,
      unitCode: unitCode.value,
      tenantName: tenantName.value,
      tenantPhone: tenantPhone.value,
      occupants: occupants.value,
      monthlyRentVnd: monthlyRentVnd.value,
      securityDepositVnd: securityDepositVnd.value,
      initialElecMeter: initialElecMeter.value,
      initialWaterMeter: initialWaterMeter.value,
    });
    notice.value = `Created lease ${res.lease.unitCode} & posted Account 2200 Security Deposit (${formatVnd(res.lease.securityDepositVnd)}).`;
    tenantName.value = '';
    emit('updated');
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'Failed to create lease';
  } finally {
    busy.value = false;
  }
}

async function confirmSettlement() {
  if (!settlingLease.value) return;
  busy.value = true;
  error.value = '';
  notice.value = '';
  try {
    const res = await api.settleDeposit(settlingLease.value.id, damageFeeVnd.value, settleNote.value);
    notice.value = `Settled ${res.unitCode}: Deposit released ${formatVnd(res.depositReleasedVnd)}, AR deducted ${formatVnd(res.unpaidArDeductedVnd)}, Cash refund ${formatVnd(res.cashRefundedToTenantVnd)}.`;
    settlingLease.value = null;
    emit('updated');
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'Deposit settlement failed';
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <div class="space-y-5">
    <div
      v-if="notice"
      data-testid="lease-notice"
      class="rounded-xl border border-emerald-500/40 bg-emerald-950/30 px-4 py-2.5 text-xs text-emerald-200"
    >
      {{ notice }}
    </div>
    <div
      v-if="error"
      role="alert"
      class="rounded-xl border border-rose-500/40 bg-rose-950/40 px-4 py-2.5 text-xs text-rose-200"
    >
      {{ error }}
    </div>

    <div
      v-if="invitation"
      data-testid="invitation"
      class="rounded-xl border border-sky-500/40 bg-sky-950/30 px-4 py-3 text-xs text-sky-100"
    >
      Code for {{ invitation.who }}:
      <strong data-testid="invitation-code" class="select-all font-mono text-sm text-white">{{ invitation.code }}</strong>
      <div class="mt-1 text-sky-200/80">
        Shown only now. It works once, until {{ invitation.expiresAt }}, for a new account or for one that already exists.
      </div>
    </div>

    <div v-if="isLandlord" class="flex justify-end">
      <button
        type="button"
        :disabled="busy"
        class="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 px-3 py-1.5 text-xs text-slate-200 hover:bg-slate-800 disabled:opacity-50"
        @click="invite(null)"
      >
        <UserPlus class="h-3.5 w-3.5" /> Invite an accountant
      </button>
    </div>

    <!-- Active & Settled Leases Grid -->
    <div class="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-4">
      <div
        v-for="l in leases"
        :key="l.id"
        data-testid="lease-card"
        class="rounded-xl border border-slate-800 bg-slate-900/60 p-4 space-y-3"
      >
        <div class="flex items-center justify-between">
          <div>
            <span class="font-mono text-sm font-bold text-emerald-300">{{ l.unitCode }}</span>
            <span class="ml-2 text-sm font-semibold text-white">{{ l.tenantName }}</span>
          </div>
          <span
            class="rounded px-2 py-0.5 font-mono text-[10px] font-bold"
            :class="l.active ? 'bg-emerald-500/15 text-emerald-300' : 'bg-slate-800 text-slate-400'"
          >
            {{ l.status }}
          </span>
        </div>

        <div class="space-y-1 text-xs font-mono">
          <div class="flex justify-between text-slate-300">
            <span class="font-sans text-slate-400">Monthly Rent</span>
            <span>{{ formatVnd(l.monthlyRentVnd) }}</span>
          </div>
          <div class="flex justify-between text-sky-300">
            <span class="font-sans text-slate-400">Deposit (Acc 2200)</span>
            <span>{{ formatVnd(l.securityDepositVnd) }}</span>
          </div>
          <div class="flex justify-between text-emerald-300">
            <span class="font-sans text-slate-400">Advance Credit (Acc 2100)</span>
            <span>{{ formatVnd(l.creditBalanceVnd) }}</span>
          </div>
          <div class="flex justify-between text-slate-400">
            <span class="font-sans">Meters</span>
            <span>{{ l.lastElecMeter }} kWh · {{ l.lastWaterMeter }} m³</span>
          </div>
        </div>

        <p v-if="!l.active && l.creditBalanceVnd > 0" class="text-[11px] text-amber-300">
          Paid after the settlement. This money has to go back to the tenant.
        </p>

        <button
          v-if="isLandlord && l.active"
          type="button"
          :disabled="busy"
          class="w-full inline-flex items-center justify-center gap-1.5 rounded-lg border border-slate-700 py-1.5 text-xs text-slate-200 hover:bg-slate-800 disabled:opacity-50"
          @click="invite(l)"
        >
          <UserPlus class="h-3.5 w-3.5" /> Invite the tenant
        </button>
        <button
          v-if="isLandlord && l.active"
          type="button"
          class="w-full inline-flex items-center justify-center gap-1.5 rounded-lg border border-amber-500/40 bg-amber-500/10 py-1.5 text-xs font-semibold text-amber-200 hover:bg-amber-500/20"
          @click="settlingLease = l"
        >
          <DoorOpen class="h-3.5 w-3.5" /> Move-Out Deposit Settlement
        </button>
      </div>
    </div>

    <!-- Settlement Preview Modal Card -->
    <div
      v-if="settlingLease && settlementPreview"
      data-testid="deposit-settlement-panel"
      class="rounded-xl border border-amber-500/40 bg-slate-950 p-5 space-y-4"
    >
      <div class="flex items-center justify-between">
        <div class="flex items-center gap-2 text-sm font-semibold text-amber-200">
          <ShieldCheck class="h-4 w-4" />
          Move-Out Security Deposit Settlement — {{ settlingLease.unitCode }} ({{ settlingLease.tenantName }})
        </div>
        <button type="button" class="text-xs text-slate-400 hover:text-white" @click="settlingLease = null">
          Cancel
        </button>
      </div>

      <div class="grid grid-cols-1 md:grid-cols-2 gap-3 text-xs">
        <div>
          <label class="block text-slate-400 mb-1">Damage / Cleaning Deduction (VND)</label>
          <input
            v-model.number="damageFeeVnd"
            type="number"
            min="0"
            step="50000"
            class="w-full rounded-lg border border-slate-700 bg-slate-900 px-3 py-2 font-mono text-white"
          />
        </div>
        <div>
          <label class="block text-slate-400 mb-1">Inspection Note</label>
          <input
            v-model="settleNote"
            type="text"
            class="w-full rounded-lg border border-slate-700 bg-slate-900 px-3 py-2 text-white"
          />
        </div>
      </div>

      <div class="grid grid-cols-2 md:grid-cols-4 gap-3 rounded-lg border border-slate-800 bg-slate-900/60 p-3 font-mono text-xs">
        <div>
          <div class="text-[10px] text-slate-400">Available Pool (2200+2100)</div>
          <div class="text-sky-300 font-bold">{{ formatVnd(settlementPreview.pool) }}</div>
        </div>
        <div>
          <div class="text-[10px] text-slate-400">Unpaid Invoices (1200)</div>
          <div class="text-amber-300 font-bold">-{{ formatVnd(settlementPreview.openAr) }}</div>
        </div>
        <div>
          <div class="text-[10px] text-slate-400">Damage Deduction (4300)</div>
          <div class="text-rose-300 font-bold">-{{ formatVnd(settlementPreview.damage) }}</div>
        </div>
        <div>
          <div class="text-[10px] text-slate-400">Net Cash Refund (1100)</div>
          <div data-testid="settlement-refund-preview" class="text-emerald-300 font-extrabold">
            {{ formatVnd(settlementPreview.refund) }}
          </div>
        </div>
      </div>

      <button
        type="button"
        :disabled="busy"
        class="rounded-lg bg-amber-500 px-4 py-2 text-xs font-bold text-slate-950 hover:bg-amber-400 disabled:opacity-50"
        @click="confirmSettlement"
      >
        Confirm Settlement &amp; Post Balanced Journal Entry
      </button>
    </div>

    <!-- Onboard New Lease (Landlord) -->
    <form
      v-if="isLandlord"
      class="rounded-xl border border-slate-800 bg-slate-900/60 p-5 space-y-3"
      @submit.prevent="submitNewLease"
    >
      <div class="flex items-center gap-2 text-sm font-semibold text-white">
        <PlusCircle class="h-4 w-4 text-emerald-400" />
        Onboard New Apartment Lease (Posts DR 1100 / CR 2200 Deposit)
      </div>
      <div class="grid grid-cols-2 md:grid-cols-4 gap-3 text-xs">
        <div>
          <label class="block text-slate-400 mb-1">Unit Code</label>
          <input v-model="unitCode" required class="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 font-mono text-white" />
        </div>
        <div>
          <label class="block text-slate-400 mb-1">Tenant Name</label>
          <input v-model="tenantName" required placeholder="Tran Minh Duc" class="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 text-white" />
        </div>
        <div>
          <label class="block text-slate-400 mb-1">Monthly Rent (VND)</label>
          <input v-model.number="monthlyRentVnd" type="number" class="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 font-mono text-white" />
        </div>
        <div>
          <label class="block text-slate-400 mb-1">Security Deposit (2200)</label>
          <input v-model.number="securityDepositVnd" type="number" class="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 font-mono text-white" />
        </div>
      </div>
      <button
        type="submit"
        :disabled="busy"
        class="rounded-lg bg-emerald-500 px-4 py-2 text-xs font-bold text-slate-950 hover:bg-emerald-400 disabled:opacity-50"
      >
        Create Lease &amp; Record Security Deposit
      </button>
    </form>
  </div>
</template>

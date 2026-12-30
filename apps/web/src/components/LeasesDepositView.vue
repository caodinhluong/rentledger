<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue';
import { DoorOpen, Pencil, PlusCircle, ShieldCheck, Undo2, UserPlus } from 'lucide-vue-next';
import { api, canRole, formatVnd, type ElectricityQuota, type InvoiceItem, type LeaseChange, type LeaseItem, type NewLease, type UserRole } from '../api';

const props = defineProps<{
  buildingId: string;
  leases: LeaseItem[];
  invoices: InvoiceItem[];
  userRole?: UserRole;
}>();

const emit = defineEmits<{ updated: [] }>();

const isLandlord = computed(() => canRole(props.userRole, 'LANDLORD'));

// New Lease state
const INPUT = 'w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 text-white';
const leaseFields = [
  { key: 'unitCode', label: 'Unit Code', type: 'text', maxlength: 20 },
  { key: 'tenantName', label: 'Tenant Name', type: 'text', maxlength: 120 },
  { key: 'tenantPhone', label: 'Tenant Phone (optional)', type: 'tel', maxlength: 30, optional: true },
  { key: 'occupants', label: 'People in the unit', type: 'number', min: 1, max: 50 },
  { key: 'electricityQuota', label: 'Electricity quota', type: 'quota' },
  { key: 'monthlyRentVnd', label: 'Monthly Rent (VND)', type: 'number', min: 1 },
  { key: 'securityDepositVnd', label: 'Security Deposit (2200)', type: 'number', min: 0 },
  { key: 'initialElecMeter', label: 'Electricity meter now (kWh)', type: 'number', min: 0 },
  { key: 'initialWaterMeter', label: 'Water meter now (m³)', type: 'number', min: 0 },
] as const;
const quotas: Array<{ value: ElectricityQuota; label: string }> = [
  { value: 'HOUSEHOLD', label: 'A family: one household' },
  { value: 'PER_PERSON', label: 'People who share: ¼ household each' },
  { value: 'UNDECLARED', label: 'Not registered: all at the 101 - 200 kWh price' },
];
type LeaseForm = Record<(typeof leaseFields)[number]['key'], string | number>;
/** Empty, so that nothing goes into a contract that nobody typed. */
const emptyLease = () => Object.fromEntries(leaseFields.map((f) => [f.key, ''])) as LeaseForm;
const newLease = ref(emptyLease());

// Change of a lease
const changeFields = [
  ...leaseFields.filter((f) => ['tenantName', 'tenantPhone', 'occupants', 'electricityQuota', 'monthlyRentVnd', 'securityDepositVnd'].includes(f.key)),
  { key: 'lastElecMeter', label: 'Electricity meter at the last bill (kWh)', type: 'number', min: 0 },
  { key: 'lastWaterMeter', label: 'Water meter at the last bill (m³)', type: 'number', min: 0 },
] as Array<{ key: Exclude<keyof LeaseChange, 'version' | 'reason'>; label: string; type: string; min?: number; max?: number; maxlength?: number; optional?: boolean }>;
/** As it was when the form was opened. A later change is refused by its version. */
const changing = ref<LeaseItem | null>(null);
const change = ref<LeaseChange>({} as LeaseChange);
const needsReason = computed(() =>
  (['securityDepositVnd', 'lastElecMeter', 'lastWaterMeter'] as const).some((key) => change.value[key] !== changing.value?.[key]),
);

function startChange(lease: LeaseItem) {
  const { tenantName, tenantPhone, occupants, electricityQuota, monthlyRentVnd, securityDepositVnd, lastElecMeter, lastWaterMeter, version } = lease;
  change.value = { tenantName, tenantPhone: tenantPhone ?? '', occupants, electricityQuota, monthlyRentVnd, securityDepositVnd, lastElecMeter, lastWaterMeter, version, reason: '' };
  changing.value = lease;
}

async function confirmChange() {
  if (!changing.value) return;
  busy.value = true;
  error.value = '';
  notice.value = '';
  try {
    const { lease } = await api.updateLease(changing.value.id, change.value);
    notice.value = `Changed ${lease.unitCode}. Rent, people and electricity quota count from the next invoice on.`;
    changing.value = null;
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'The lease was not changed';
  } finally {
    busy.value = false;
  }
  // Also after a refusal: the lease on the page may be an old one
  emit('updated');
}

// Move-out settlement state
const settlingId = ref('');
const settlingLease = computed(() => props.leases.find((l) => l.id === settlingId.value));
/** Empty until somebody has looked at the unit. There is no way back after a settlement. */
const damageFeeVnd = ref<number | ''>('');
const settleNote = ref('');

// Credit that goes back to the tenant
const repaying = ref<LeaseItem | null>(null);
const repayVnd = ref<number | ''>('');
const repayNote = ref('');

const busy = ref(false);
const notice = ref('');
const error = ref('');

/** The cards can fill several screens, so what just opened or was answered comes into view. */
const root = ref<HTMLElement | null>(null);
watch([() => changing.value?.id, settlingId, notice, error], async ([change, settling, done, failed], before) => {
  const now = [change && 'lease-change-form', settling && 'deposit-settlement-panel', done && 'lease-notice', failed && 'lease-error'];
  const shown = now.filter((name, i) => name && [change, settling, done, failed][i] !== before[i]).pop();
  await nextTick();
  if (shown) root.value?.querySelector(`[data-testid="${shown}"]`)?.scrollIntoView?.({ block: 'center' });
});

function openArForLease(leaseId: string): number {
  return props.invoices
    .filter((i) => i.leaseId === leaseId && (i.status === 'UNPAID' || i.status === 'PARTIALLY_PAID'))
    .reduce((acc, i) => acc + i.amountDueVnd, 0);
}

const settlementPreview = computed(() => {
  if (!settlingLease.value) return null;
  const pool = settlingLease.value.securityDepositVnd + settlingLease.value.creditBalanceVnd;
  const openAr = openArForLease(settlingLease.value.id);
  const damage = Math.max(0, damageFeeVnd.value || 0);
  const claims = openAr + damage;
  return {
    pool,
    openAr,
    damage,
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
  busy.value = true;
  error.value = '';
  notice.value = '';
  try {
    const res = await api.createLease({
      buildingId: props.buildingId,
      ...(newLease.value as NewLease),
    });
    notice.value = `Created lease ${res.lease.unitCode} & posted Account 2200 Security Deposit (${formatVnd(res.lease.securityDepositVnd)}).`;
    newLease.value = emptyLease();
    emit('updated');
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'Failed to create lease';
  } finally {
    busy.value = false;
  }
}

async function confirmSettlement() {
  if (!settlingLease.value || damageFeeVnd.value === '') return;
  busy.value = true;
  error.value = '';
  notice.value = '';
  try {
    const res = await api.settleDeposit(settlingLease.value.id, damageFeeVnd.value, settleNote.value);
    notice.value = `Settled ${res.unitCode}: Deposit released ${formatVnd(res.depositReleasedVnd)}, AR deducted ${formatVnd(res.unpaidArDeductedVnd)}, Cash refund ${formatVnd(res.cashRefundedToTenantVnd)}.`;
    settlingId.value = '';
    emit('updated');
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'Deposit settlement failed';
  } finally {
    busy.value = false;
  }
}

function startSettlement(lease: LeaseItem) {
  damageFeeVnd.value = '';
  settleNote.value = '';
  settlingId.value = lease.id;
}

function startRepayment(lease: LeaseItem) {
  repayVnd.value = lease.creditBalanceVnd;
  repayNote.value = '';
  repaying.value = lease;
}

async function confirmRepayment() {
  if (!repaying.value || !repayVnd.value) return;
  busy.value = true;
  error.value = '';
  notice.value = '';
  try {
    const res = await api.repayCredit(repaying.value.id, repayVnd.value, repayNote.value);
    notice.value = `Booked ${formatVnd(repayVnd.value)} back to ${res.lease.tenantName} (${res.lease.unitCode}). Credit left: ${formatVnd(res.lease.creditBalanceVnd)}.`;
    repaying.value = null;
    emit('updated');
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'The repayment was not booked';
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <div ref="root" class="space-y-5">
    <div
      v-if="notice"
      data-testid="lease-notice"
      class="rounded-xl border border-emerald-500/40 bg-emerald-950/30 px-4 py-2.5 text-xs text-emerald-200"
    >
      {{ notice }}
    </div>
    <div
      v-if="error"
      data-testid="lease-error"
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
            <span class="font-sans">Electricity quota</span>
            <span class="font-sans">{{ quotas.find((q) => q.value === l.electricityQuota)?.label }}</span>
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
          class="w-full inline-flex items-center justify-center gap-1.5 rounded-lg border border-slate-700 py-1.5 text-xs text-slate-200 hover:bg-slate-800"
          @click="startChange(l)"
        >
          <Pencil class="h-3.5 w-3.5" /> Change the lease
        </button>
        <button
          v-if="isLandlord && l.active"
          type="button"
          class="w-full inline-flex items-center justify-center gap-1.5 rounded-lg border border-amber-500/40 bg-amber-500/10 py-1.5 text-xs font-semibold text-amber-200 hover:bg-amber-500/20"
          @click="startSettlement(l)"
        >
          <DoorOpen class="h-3.5 w-3.5" /> Move-Out Deposit Settlement
        </button>
        <button
          v-if="isLandlord && l.creditBalanceVnd > 0 && repaying?.id !== l.id"
          type="button"
          class="w-full inline-flex items-center justify-center gap-1.5 rounded-lg border border-sky-500/40 bg-sky-500/10 py-1.5 text-xs font-semibold text-sky-200 hover:bg-sky-500/20"
          @click="startRepayment(l)"
        >
          <Undo2 class="h-3.5 w-3.5" /> Pay the credit back
        </button>
        <form
          v-if="repaying?.id === l.id"
          data-testid="repay-form"
          class="space-y-2 rounded-lg border border-sky-500/40 bg-slate-950 p-3 text-xs"
          @submit.prevent="confirmRepayment"
        >
          <label class="block space-y-1 text-slate-400">
            <span>Amount that you paid back (VND)</span>
            <input v-model.number="repayVnd" required type="number" min="1" :max="l.creditBalanceVnd" :class="[INPUT, 'font-mono']" />
          </label>
          <label class="block space-y-1 text-slate-400">
            <span>Note (optional)</span>
            <input v-model="repayNote" maxlength="500" :class="INPUT" />
          </label>
          <p class="text-slate-500">This only books the payment (DR 2100 / CR 1100). Send the money yourself.</p>
          <div class="flex gap-3">
            <button type="submit" :disabled="busy" class="rounded-lg bg-sky-500 px-3 py-1.5 font-bold text-slate-950 hover:bg-sky-400 disabled:opacity-50">
              Book the repayment
            </button>
            <button type="button" class="text-slate-400 hover:text-white" @click="repaying = null">Cancel</button>
          </div>
        </form>
      </div>
    </div>

    <form
      v-if="changing"
      data-testid="lease-change-form"
      class="rounded-xl border border-slate-700 bg-slate-950 p-5 space-y-3 text-xs"
      @submit.prevent="confirmChange"
    >
      <h3 class="text-sm font-semibold text-white">Change the lease of {{ changing.unitCode }} ({{ changing.tenantName }})</h3>
      <p class="text-slate-400">
        Rent, people and electricity quota count from the next invoice on. Invoices that are out stay as they are. Another deposit is booked as money received or paid
        back (1100 / 2200). Change a meter to correct the first reading, or to enter where a new meter starts. If a wrong reading is on a bill, void the bill
        instead: that takes the meters back.
      </p>
      <div class="grid grid-cols-2 md:grid-cols-4 gap-3">
        <label v-for="f in changeFields" :key="f.key" class="block space-y-1 text-slate-400">
          <span>{{ f.label }}</span>
          <input v-if="f.type === 'number'" v-model.number="change[f.key]" required type="number" :min="f.min" :max="f.max" :class="[INPUT, 'font-mono']" />
          <select v-else-if="f.type === 'quota'" v-model="change.electricityQuota" required :class="INPUT">
            <option value="" disabled>Please choose</option>
            <option v-for="q in quotas" :key="q.value" :value="q.value">{{ q.label }}</option>
          </select>
          <input v-else v-model.trim="change[f.key]" :required="!f.optional" :type="f.type" :maxlength="f.maxlength" :class="INPUT" />
        </label>
        <label v-if="needsReason" class="col-span-2 block space-y-1 text-amber-200">
          <span>Why the deposit or a meter changes</span>
          <input v-model.trim="change.reason" required maxlength="500" :class="INPUT" />
        </label>
      </div>
      <div class="flex gap-3">
        <button type="submit" :disabled="busy" class="rounded-lg bg-emerald-500 px-4 py-2 font-bold text-slate-950 hover:bg-emerald-400 disabled:opacity-50">
          Save the lease
        </button>
        <button type="button" class="text-slate-400 hover:text-white" @click="changing = null">Cancel</button>
      </div>
    </form>

    <!-- Settlement Preview Modal Card -->
    <form
      v-if="settlingLease && settlementPreview"
      data-testid="deposit-settlement-panel"
      class="rounded-xl border border-amber-500/40 bg-slate-950 p-5 space-y-4"
      @submit.prevent="confirmSettlement"
    >
      <div class="flex items-center justify-between">
        <div class="flex items-center gap-2 text-sm font-semibold text-amber-200">
          <ShieldCheck class="h-4 w-4" />
          Move-Out Security Deposit Settlement — {{ settlingLease.unitCode }} ({{ settlingLease.tenantName }})
        </div>
        <button type="button" class="text-xs text-slate-400 hover:text-white" @click="settlingId = ''">
          Cancel
        </button>
      </div>

      <div class="grid grid-cols-1 md:grid-cols-2 gap-3 text-xs">
        <div>
          <label for="damage-fee" class="block text-slate-400 mb-1">Damage / Cleaning Deduction (VND, 0 if there is none)</label>
          <input
            id="damage-fee"
            v-model.number="damageFeeVnd"
            type="number"
            required
            min="0"
            class="w-full rounded-lg border border-slate-700 bg-slate-900 px-3 py-2 font-mono text-white"
          />
        </div>
        <div>
          <label for="settle-note" class="block text-slate-400 mb-1">Inspection Note</label>
          <input
            id="settle-note"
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
        type="submit"
        :disabled="busy"
        class="rounded-lg bg-amber-500 px-4 py-2 text-xs font-bold text-slate-950 hover:bg-amber-400 disabled:opacity-50"
      >
        Confirm Settlement &amp; Post Balanced Journal Entry
      </button>
    </form>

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
        <label v-for="f in leaseFields" :key="f.key" class="block space-y-1 text-slate-400">
          <span>{{ f.label }}</span>
          <input
            v-if="f.type === 'number'"
            v-model.number="newLease[f.key]"
            required
            type="number"
            :min="f.min"
            :max="'max' in f ? f.max : undefined"
            :class="[INPUT, 'font-mono']"
          />
          <select v-else-if="f.type === 'quota'" v-model="newLease.electricityQuota" required :class="INPUT">
            <option value="" disabled>Please choose</option>
            <option v-for="q in quotas" :key="q.value" :value="q.value">{{ q.label }}</option>
          </select>
          <input v-else v-model.trim="newLease[f.key]" :required="!('optional' in f)" :type="f.type" :maxlength="f.maxlength" :class="INPUT" />
        </label>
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

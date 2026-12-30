<script setup lang="ts">
import { computed, ref } from 'vue';
import { AlertCircle, CheckCircle2, Link2, Undo2 } from 'lucide-vue-next';
import { api, canRole, formatVnd, type BankWebhookItem, type InvoiceItem, type MatchSuggestion, type UserRole } from '../api';

const props = defineProps<{
  unmatched: BankWebhookItem[];
  invoices: InvoiceItem[];
  suggestions?: Record<string, MatchSuggestion[]>;
  userRole?: UserRole;
}>();

const emit = defineEmits<{ matched: [] }>();

const selectedTarget = ref<Record<string, string>>({});
const busyId = ref<string | null>(null);
const notice = ref('');
const error = ref('');

const openInvoices = computed(() =>
  props.invoices.filter((i) => i.status === 'UNPAID' || i.status === 'PARTIALLY_PAID'),
);

const SIGNS = { CODE: 'reference code', PHONE: 'phone', NAME: 'name', UNIT: 'room', AMOUNT: 'same amount' };

const suggested = (eventId: string) => props.suggestions?.[eventId] ?? [];
/** Suggestions can be from a building that is not open here. */
const elsewhere = (eventId: string) => suggested(eventId).filter((s) => !openInvoices.value.some((i) => i.id === s.invoiceId));

/** Nothing until somebody has chosen, and nothing any more when that invoice is paid. */
function getChosenInvoiceId(eventId: string): string {
  const chosen = selectedTarget.value[eventId];
  const open = [...openInvoices.value.map((i) => i.id), ...suggested(eventId).map((s) => s.invoiceId)];
  return open.find((id) => id === chosen) ?? '';
}

async function handleMatch(eventId: string) {
  const invoiceId = getChosenInvoiceId(eventId);
  if (!invoiceId) return;
  busyId.value = eventId;
  error.value = '';
  notice.value = '';
  try {
    const res = await api.manualMatchWebhook(eventId, invoiceId);
    notice.value = `Manually reconciled ${res.externalTxId} -> ${res.extractedRefCode} (applied ${formatVnd(res.appliedToInvoiceVnd)}${res.surplusPaidVnd > 0 ? `, other open invoices ${formatVnd(res.surplusPaidVnd)}` : ''}, credit ${formatVnd(res.overpaymentCreditedVnd - res.surplusPaidVnd)}).`;
    emit('matched');
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'Manual match failed';
  } finally {
    busyId.value = null;
  }
}

/** The transfer that is about to be taken out, and why. */
const returning = ref('');
const reason = ref('');

function startReturn(eventId: string) {
  returning.value = eventId;
  reason.value = '';
}

async function handleReturn(ev: BankWebhookItem) {
  busyId.value = ev.id;
  error.value = '';
  notice.value = '';
  try {
    await api.returnTransfer(ev.id, reason.value);
    notice.value = `Took ${ev.externalTxId} (${formatVnd(ev.amountVnd)}) out of the ledger: ${reason.value}`;
    returning.value = '';
    emit('matched');
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'That did not work';
  } finally {
    busyId.value = null;
  }
}
</script>

<template>
  <div class="space-y-4">
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div>
        <h3 class="text-sm font-semibold text-white">
          Unmatched Bank Transfers — Manual Reconciliation Queue
        </h3>
        <p class="text-xs text-slate-400">
          When tenants omit the canonical RL... memo code, the money waits on account 2190 until somebody matches it.
        </p>
      </div>
      <span class="rounded-full border border-amber-500/40 bg-amber-500/15 px-3 py-1 font-mono text-xs font-bold text-amber-200">
        {{ unmatched.length }} pending
      </span>
    </div>

    <div
      v-if="notice"
      data-testid="manual-match-notice"
      class="flex items-center gap-2 rounded-xl border border-emerald-500/40 bg-emerald-950/30 px-4 py-2.5 text-xs text-emerald-200"
    >
      <CheckCircle2 class="h-4 w-4 shrink-0 text-emerald-400" />
      <span>{{ notice }}</span>
    </div>

    <div
      v-if="error"
      role="alert"
      class="flex items-center gap-2 rounded-xl border border-rose-500/40 bg-rose-950/40 px-4 py-2.5 text-xs text-rose-200"
    >
      <AlertCircle class="h-4 w-4 shrink-0 text-rose-400" />
      <span>{{ error }}</span>
    </div>

    <div
      v-if="unmatched.length === 0"
      class="rounded-xl border border-slate-800 bg-slate-900/60 p-10 text-center text-sm text-slate-400"
    >
      All bank transfers are reconciled! Zero unmatched items in queue.
    </div>

    <div v-else class="space-y-3">
      <div
        v-for="ev in unmatched"
        :key="ev.id"
        data-testid="unmatched-event-row"
        class="rounded-xl border border-amber-500/25 bg-slate-900/60 p-4 flex flex-wrap items-center justify-between gap-4"
      >
        <div class="space-y-1 min-w-[240px]">
          <div class="flex items-center gap-2">
            <span class="rounded bg-amber-500/20 px-2 py-0.5 font-mono text-[10px] font-bold text-amber-300">
              {{ ev.bankCode }}
            </span>
            <span class="font-mono text-xs font-bold text-white">{{ ev.externalTxId }}</span>
            <span class="font-mono text-sm font-extrabold text-emerald-400">
              {{ formatVnd(ev.amountVnd) }}
            </span>
          </div>
          <div class="font-mono text-[11px] text-slate-300">{{ ev.rawMemo }}</div>
          <div class="text-[10px] text-slate-500">
            Received: {{ new Date(ev.receivedAt).toLocaleString() }}
          </div>
          <p v-if="ev.accountNo && !ev.buildingId" data-testid="unknown-account" class="max-w-md text-[11px] text-amber-200">
            It arrived at account {{ ev.accountNo }}, which belonged to none of your buildings then. Look for it on your bank statement before you match it.
          </p>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <select
            :aria-label="`Select invoice for ${ev.externalTxId}`"
            :value="getChosenInvoiceId(ev.id)"
            class="rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 text-xs text-white"
            @change="selectedTarget[ev.id] = ($event.target as HTMLSelectElement).value"
          >
            <option value="" disabled>Choose the invoice</option>
            <option v-for="s in elsewhere(ev.id)" :key="s.invoiceId" :value="s.invoiceId">
              {{ s.buildingName }}: {{ s.unitCode }} — {{ s.referenceCode }} (Due {{ formatVnd(s.amountDueVnd) }})
            </option>
            <option v-for="inv in openInvoices" :key="inv.id" :value="inv.id">
              {{ inv.unitCode }} — {{ inv.referenceCode }} (Due {{ formatVnd(inv.amountDueVnd) }})
            </option>
          </select>
          <button
            type="button"
            :disabled="busyId === ev.id || !getChosenInvoiceId(ev.id)"
            class="inline-flex items-center gap-1.5 rounded-lg bg-emerald-500 px-3.5 py-1.5 text-xs font-bold text-slate-950 hover:bg-emerald-400 disabled:opacity-40"
            @click="handleMatch(ev.id)"
          >
            <Link2 class="h-3.5 w-3.5" /> Match &amp; Post Journal
          </button>
          <button
            v-if="canRole(userRole, 'LANDLORD') && returning !== ev.id"
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 px-3 py-1.5 text-xs text-slate-300 hover:bg-slate-800"
            @click="startReturn(ev.id)"
          >
            <Undo2 class="h-3.5 w-3.5" /> Not for an invoice
          </button>
        </div>
        <div v-if="suggested(ev.id).length" data-testid="suggestions" class="flex w-full flex-wrap items-center gap-2 text-xs text-slate-400">
          Maybe for
          <button
            v-for="s in suggested(ev.id)"
            :key="s.invoiceId"
            type="button"
            :aria-pressed="getChosenInvoiceId(ev.id) === s.invoiceId"
            class="rounded-lg border px-3 py-1.5 text-left hover:bg-slate-800"
            :class="getChosenInvoiceId(ev.id) === s.invoiceId ? 'border-emerald-400 text-emerald-200' : 'border-slate-700 text-slate-200'"
            @click="selectedTarget[ev.id] = s.invoiceId"
          >
            <template v-if="elsewhere(ev.id).includes(s)">{{ s.buildingName }}: </template>{{ s.unitCode }} {{ s.tenantName }}, {{ s.referenceCode }}, {{ formatVnd(s.amountDueVnd) }}
            <span class="text-slate-400">({{ s.signs.map((sign) => SIGNS[sign]).join(', ') }})</span>
          </button>
        </div>
        <form
          v-if="returning === ev.id"
          data-testid="return-form"
          class="w-full space-y-2 border-t border-slate-800 pt-3 text-xs"
          @submit.prevent="handleReturn(ev)"
        >
          <p class="text-slate-400">
            For money that went back to the sender, or that has nothing to do with the rent. This only books it (DR 2190 / CR 1100) and cannot be undone.
          </p>
          <div class="flex flex-wrap items-center gap-2">
            <input
              v-model.trim="reason"
              required
              maxlength="500"
              aria-label="Why it is taken out"
              placeholder="Why, for example: sent back on 5 January"
              class="min-w-[240px] flex-1 rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 text-white"
            />
            <button type="submit" :disabled="busyId === ev.id" class="rounded-lg bg-amber-500 px-3 py-1.5 font-bold text-slate-950 hover:bg-amber-400 disabled:opacity-50">
              Take it out of the ledger
            </button>
            <button type="button" class="text-slate-400 hover:text-white" @click="returning = ''">Cancel</button>
          </div>
        </form>
      </div>
    </div>
  </div>
</template>

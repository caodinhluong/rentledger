<script setup lang="ts">
import { computed, ref } from 'vue';
import { AlertCircle, CheckCircle2, Link2 } from 'lucide-vue-next';
import { api, formatVnd, type BankWebhookItem, type InvoiceItem } from '../api';

const props = defineProps<{
  unmatched: BankWebhookItem[];
  invoices: InvoiceItem[];
}>();

const emit = defineEmits<{ matched: [] }>();

const selectedTarget = ref<Record<string, string>>({});
const busyId = ref<string | null>(null);
const notice = ref('');
const error = ref('');

const openInvoices = computed(() =>
  props.invoices.filter((i) => i.status === 'UNPAID' || i.status === 'PARTIALLY_PAID'),
);

function getChosenInvoiceId(eventId: string): string {
  return selectedTarget.value[eventId] || openInvoices.value[0]?.id || '';
}

async function handleMatch(eventId: string) {
  const invoiceId = getChosenInvoiceId(eventId);
  if (!invoiceId) return;
  busyId.value = eventId;
  error.value = '';
  notice.value = '';
  try {
    const res = await api.manualMatchWebhook(eventId, invoiceId);
    notice.value = `Manually reconciled ${res.externalTxId} -> ${res.extractedRefCode} (applied ${formatVnd(res.appliedToInvoiceVnd)}, credit ${formatVnd(res.overpaymentCreditedVnd)}).`;
    emit('matched');
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'Manual match failed';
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
          When tenants omit the canonical RL... memo code, accountants match transfers manually under PESSIMISTIC_WRITE locks.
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
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <select
            :aria-label="`Select invoice for ${ev.externalTxId}`"
            :value="getChosenInvoiceId(ev.id)"
            class="rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 text-xs text-white"
            @change="selectedTarget[ev.id] = ($event.target as HTMLSelectElement).value"
          >
            <option v-for="inv in openInvoices" :key="inv.id" :value="inv.id">
              {{ inv.unitCode }} — {{ inv.referenceCode }} (Due {{ formatVnd(inv.amountDueVnd) }})
            </option>
          </select>
          <button
            type="button"
            :disabled="busyId === ev.id || openInvoices.length === 0"
            class="inline-flex items-center gap-1.5 rounded-lg bg-emerald-500 px-3.5 py-1.5 text-xs font-bold text-slate-950 hover:bg-emerald-400 disabled:opacity-40"
            @click="handleMatch(ev.id)"
          >
            <Link2 class="h-3.5 w-3.5" /> Match &amp; Post Journal
          </button>
        </div>
      </div>
    </div>
  </div>
</template>

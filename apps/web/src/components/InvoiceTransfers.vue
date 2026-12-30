<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { Undo2 } from 'lucide-vue-next';
import { api, canRole, formatVnd, type BankWebhookItem, type InvoiceItem, type SurplusItem, type UserRole } from '../api';

/** The bank transfers that paid an invoice. A landlord can take one back that was meant for something else. */
const props = defineProps<{ invoice: InvoiceItem; userRole: UserRole }>();
const emit = defineEmits<{ undone: [notice: string] }>();

const transfers = ref<BankWebhookItem[]>([]);
const surplus = ref<SurplusItem[]>([]);
const passedOn = (transferId: string) => surplus.value.filter((s) => s.transferId === transferId && s.matchedInvoiceId === props.invoice.id);
const received = computed(() => surplus.value.filter((s) => s.paidInvoiceId === props.invoice.id));
const becameCredit = (ev: BankWebhookItem) => ev.overpaymentVnd - passedOn(ev.id).reduce((sum, s) => sum + s.amountVnd, 0);
const undoing = ref('');
const reason = ref('');
const busy = ref(false);
const error = ref('');

watch(
  () => [props.invoice.id, props.invoice.paidAmountVnd],
  async ([id], before) => {
    error.value = '';
    if (id !== before?.[0]) {
      transfers.value = [];
      surplus.value = [];
      undoing.value = '';
    }
    try {
      const res = await api.transfersOfInvoice(props.invoice.id);
      if (id === props.invoice.id) {
        transfers.value = res.events;
        surplus.value = res.surplus;
      }
    } catch (err) {
      error.value = err instanceof Error ? err.message : 'The transfers could not be loaded';
    }
  },
  { immediate: true },
);

function start(id: string) {
  undoing.value = id;
  reason.value = '';
}

async function undo(ev: BankWebhookItem) {
  busy.value = true;
  error.value = '';
  try {
    await api.undoMatch(ev.id, reason.value);
    undoing.value = '';
    transfers.value = transfers.value.filter((t) => t.id !== ev.id);
    emit('undone', `${ev.externalTxId} (${formatVnd(ev.amountVnd)}) waits in the Reconciliation Queue again.`);
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'That did not work';
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <div v-if="transfers.length > 0 || received.length > 0 || error" data-testid="invoice-transfers" class="space-y-2 border-t border-slate-800 pt-3 text-xs">
    <div class="font-semibold text-slate-200">Bank transfers on this invoice</div>
    <p v-if="error" role="alert" class="text-rose-300">{{ error }}</p>
    <div v-for="s in received" :key="s.transferId" class="rounded-lg border border-slate-800 bg-slate-950 px-3 py-2">
      <span class="font-mono text-slate-300">{{ s.externalTxId }}</span>
      <span class="ml-2 font-mono text-emerald-300">{{ formatVnd(s.amountVnd) }}</span>
      <span class="ml-2 text-sky-300">left over from {{ s.matchedReference }}</span>
    </div>
    <div v-for="ev in transfers" :key="ev.id" class="space-y-2 rounded-lg border border-slate-800 bg-slate-950 px-3 py-2">
      <div class="flex flex-wrap items-center justify-between gap-2">
        <div class="min-w-0">
          <span class="font-mono text-slate-300">{{ ev.externalTxId }}</span>
          <span class="ml-2 font-mono text-emerald-300">{{ formatVnd(ev.amountVnd) }}</span>
          <span v-for="s in passedOn(ev.id)" :key="s.paidInvoiceId" class="ml-2 text-sky-300">{{ formatVnd(s.amountVnd) }} paid {{ s.paidReference }}</span>
          <span v-if="becameCredit(ev) > 0" class="ml-2 text-sky-300">{{ formatVnd(becameCredit(ev)) }} became credit</span>
          <div class="break-words text-[11px] text-slate-500">{{ ev.rawMemo }}</div>
        </div>
        <button
          v-if="canRole(userRole, 'LANDLORD') && undoing !== ev.id"
          type="button"
          class="inline-flex shrink-0 items-center gap-1 rounded-lg border border-slate-700 px-2.5 py-1 text-slate-300 hover:bg-slate-800"
          @click="start(ev.id)"
        >
          <Undo2 class="h-3 w-3" /> Not for this invoice
        </button>
      </div>
      <form v-if="undoing === ev.id" data-testid="undo-form" class="flex flex-wrap items-center gap-2" @submit.prevent="undo(ev)">
        <input
          v-model.trim="reason"
          required
          maxlength="500"
          aria-label="Why it is not for this invoice"
          placeholder="Why, for example: this was P203"
          class="min-w-[180px] flex-1 rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 text-white"
        />
        <button type="submit" :disabled="busy" class="rounded-lg bg-amber-500 px-3 py-1.5 font-bold text-slate-950 hover:bg-amber-400 disabled:opacity-50">
          Put it back in the queue
        </button>
        <button type="button" class="text-slate-400 hover:text-white" @click="undoing = ''">Cancel</button>
        <p class="w-full text-slate-400">The money stays in the books as unidentified (Account 2190). If it is not on your bank statement, take it out in the queue afterwards.</p>
      </form>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import { formatVnd, type InvoiceItem, type TierBreakdown } from '../api';

/** How the electricity of an invoice adds up, down to the last đồng. */
const props = defineProps<{ invoice: InvoiceItem }>();

const tiers = computed<TierBreakdown[]>(() => {
  try {
    return JSON.parse(props.invoice.elecBreakdownJson) as TierBreakdown[];
  } catch {
    return [];
  }
});
const decisions = computed(() => [...new Set(tiers.value.map((t) => t.decision).filter(Boolean))].join(', '));
/** Bills from before 2.6 went to the nearest 1,000 đồng. */
const rounding = computed(() => props.invoice.elecAmountVnd - props.invoice.elecVatVnd - tiers.value.reduce((sum, t) => sum + t.subtotalVnd, 0));
</script>

<template>
  <div data-testid="electricity-breakdown" class="overflow-x-auto rounded-xl border border-slate-800 bg-slate-900/60">
    <div class="border-b border-slate-800 px-4 py-2.5 text-xs font-semibold text-slate-300">
      Electricity: {{ invoice.elecKwh }} kWh<span v-if="decisions" class="font-normal text-slate-400"> · state prices of {{ decisions }}</span>
    </div>
    <table class="w-full whitespace-nowrap text-left text-xs">
      <thead class="bg-slate-950/60 font-mono text-[10px] uppercase text-slate-500">
        <tr>
          <th class="px-3 py-2">Tier</th>
          <th class="px-1.5 py-2">Range</th>
          <th class="px-1.5 py-2 text-right">kWh</th>
          <th class="px-1.5 py-2 text-right">Rate</th>
          <th class="px-3 py-2 text-right">Subtotal</th>
        </tr>
      </thead>
      <tbody class="divide-y divide-slate-800/70 font-mono">
        <tr v-for="(t, i) in tiers" :key="i">
          <td class="px-3 py-1.5 text-slate-400">Bậc {{ t.tier }}</td>
          <td class="px-1.5 py-1.5 text-slate-300">{{ t.rangeLabel }}</td>
          <td class="px-1.5 py-1.5 text-right">{{ t.kwhUsed }}</td>
          <td class="px-1.5 py-1.5 text-right text-slate-400">{{ formatVnd(t.unitPriceVnd) }}</td>
          <td class="px-3 py-1.5 text-right text-emerald-300">{{ formatVnd(t.subtotalVnd) }}</td>
        </tr>
        <tr v-if="invoice.elecVatPercent !== null">
          <td colspan="4" class="px-3 py-1.5 font-sans text-slate-400">VAT {{ invoice.elecVatPercent }}%</td>
          <td class="px-3 py-1.5 text-right text-emerald-300">{{ formatVnd(invoice.elecVatVnd) }}</td>
        </tr>
        <tr v-if="rounding !== 0">
          <td colspan="4" class="px-3 py-1.5 font-sans text-slate-400">Rounding</td>
          <td class="px-3 py-1.5 text-right text-emerald-300">{{ formatVnd(rounding) }}</td>
        </tr>
      </tbody>
      <tfoot class="border-t border-slate-700 font-mono font-semibold text-white">
        <tr>
          <td colspan="4" class="px-3 py-2 font-sans">Electricity on the invoice</td>
          <td class="px-3 py-2 text-right">{{ formatVnd(invoice.elecAmountVnd) }}</td>
        </tr>
      </tfoot>
    </table>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { api, type NewBuilding, type UserRole } from '../api';

/** What to do for a tenant without an active lease, or for a house that is not set up. */
defineProps<{ role: UserRole }>();
const emit = defineEmits<{ done: [] }>();

const INPUT = 'w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-white';
const BUTTON = 'rounded-lg bg-emerald-500 px-4 py-2 text-xs font-bold text-slate-950 hover:bg-emerald-400 disabled:opacity-50';

const code = ref('');
const building = ref<NewBuilding>({
  name: '',
  address: '',
  bankBin: '',
  bankName: '',
  bankAccountNo: '',
  bankAccountName: '',
  waterPriceVnd: 0,
  serviceFeePerPersonVnd: 0,
});
const texts = [
  { key: 'name', label: 'Name of the building' },
  { key: 'address', label: 'Address' },
  { key: 'bankName', label: 'Bank' },
  { key: 'bankBin', label: 'Bank number (BIN, 6 digits)', pattern: '[0-9]{6}' },
  { key: 'bankAccountNo', label: 'Account that tenants pay to', pattern: '[A-Za-z0-9]{4,19}' },
  { key: 'bankAccountName', label: 'Account holder' },
] as const;
const prices = [
  { key: 'waterPriceVnd', label: 'Water per m³ (VND)' },
  { key: 'serviceFeePerPersonVnd', label: 'Service per person and month (VND)' },
] as const;

const busy = ref(false);
const error = ref('');

async function run(work: () => Promise<unknown>) {
  busy.value = true;
  error.value = '';
  try {
    await work();
    emit('done');
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'That did not work';
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <section class="max-w-2xl space-y-4 rounded-xl border border-slate-800 bg-slate-900/60 p-6 text-xs">
    <p v-if="error" role="alert" class="rounded-lg border border-rose-500/40 bg-rose-950/40 px-3 py-2 text-rose-200">{{ error }}</p>

    <form v-if="role === 'TENANT'" class="space-y-3" @submit.prevent="run(() => api.redeem(code))">
      <h2 class="text-sm font-semibold text-white">Your account has no active lease</h2>
      <p class="text-slate-400">Ask your landlord for an invitation code.</p>
      <label class="block space-y-1 text-slate-400">
        <span>Invitation code</span>
        <input v-model="code" required autocomplete="off" placeholder="XXXX-XXXX-XXXX-XXXX" :class="[INPUT, 'font-mono']" />
      </label>
      <button type="submit" :disabled="busy" :class="BUTTON">Open my lease</button>
    </form>

    <form v-else-if="role === 'LANDLORD'" class="space-y-3" @submit.prevent="run(() => api.createBuilding(building))">
      <h2 class="text-sm font-semibold text-white">Set up your building</h2>
      <p class="text-amber-200">
        Check the bank number and the account twice: the QR code on every invoice sends money there, and this page cannot change them later.
      </p>
      <div class="grid grid-cols-1 gap-3 md:grid-cols-2">
        <label v-for="f in texts" :key="f.key" class="block space-y-1 text-slate-400">
          <span>{{ f.label }}</span>
          <input v-model.trim="building[f.key]" required :pattern="'pattern' in f ? f.pattern : undefined" :class="INPUT" />
        </label>
        <label v-for="f in prices" :key="f.key" class="block space-y-1 text-slate-400">
          <span>{{ f.label }}</span>
          <input v-model.number="building[f.key]" required type="number" min="0" :class="[INPUT, 'font-mono']" />
        </label>
      </div>
      <button type="submit" :disabled="busy" :class="BUTTON">Create the building</button>
    </form>

    <p v-else class="text-slate-300">There is no building yet. The landlord has to set it up first.</p>
  </section>
</template>

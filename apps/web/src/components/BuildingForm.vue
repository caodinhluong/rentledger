<script setup lang="ts">
import { ref } from 'vue';
import { api, type BuildingItem, type BuildingPayload } from '../api';

/** Creates a building, or changes the one that is given. */
const props = defineProps<{ building?: BuildingItem }>();
const emit = defineEmits<{ saved: [building: BuildingItem] }>();

const INPUT = 'w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-white';

const texts = [
  { key: 'name', label: 'Name of the building' },
  { key: 'address', label: 'Address' },
  { key: 'bankName', label: 'Bank' },
  { key: 'bankBin', label: 'Bank number (BIN, 6 digits)', pattern: '[0-9]{6}' },
  { key: 'bankAccountNo', label: 'Account that tenants pay to', pattern: '[A-Za-z0-9]{4,19}' },
  { key: 'bankAccountName', label: 'Account holder' },
] as const;
const numbers = [
  { key: 'waterPriceVnd', label: 'Water per m³ (VND)', max: 1_000_000 },
  { key: 'serviceFeePerPersonVnd', label: 'Service per person and month (VND)', max: 100_000_000 },
  { key: 'paymentTermDays', label: 'Days to pay before a late fee', max: 60 },
] as const;

/** An empty number field gives ''. The form does not go out like that, because every field is required. */
const form = ref<Record<keyof BuildingPayload, string | number>>({
  name: props.building?.name ?? '',
  address: props.building?.address ?? '',
  bankBin: props.building?.bankBin ?? '',
  bankName: props.building?.bankName ?? '',
  bankAccountNo: props.building?.bankAccountNo ?? '',
  bankAccountName: props.building?.bankAccountName ?? '',
  waterPriceVnd: props.building?.waterPriceVnd ?? '',
  serviceFeePerPersonVnd: props.building?.serviceFeePerPersonVnd ?? '',
  paymentTermDays: props.building?.paymentTermDays ?? '',
});

/** Of the values in the form, which may be older than the ones in `building`. */
let version = props.building?.version ?? 0;

const busy = ref(false);
const error = ref('');
const notice = ref('');

async function save() {
  busy.value = true;
  error.value = '';
  notice.value = '';
  try {
    const payload = form.value as BuildingPayload;
    const res = props.building ? await api.updateBuilding(props.building.id, { ...payload, version }) : await api.createBuilding(payload);
    version = res.building.version;
    notice.value = `Saved. Tenants pay to ${res.building.bankName} ${res.building.bankAccountNo}.`;
    emit('saved', res.building);
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'That did not work';
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <form class="space-y-3 text-xs" @submit.prevent="save">
    <h2 class="text-sm font-semibold text-white">{{ building ? 'Building and bank account' : 'Set up your building' }}</h2>
    <p class="text-amber-200">
      Check the bank number and the account twice: the QR code on every invoice sends money there.
      <template v-if="building">
        A new account also changes the code on every open invoice. A tenant who saved an older picture of it still pays to the old account.
        New prices and days to pay count from the next invoice on.
      </template>
    </p>
    <p v-if="error" role="alert" class="rounded-lg border border-rose-500/40 bg-rose-950/40 px-3 py-2 text-rose-200">{{ error }}</p>
    <p v-if="notice" data-testid="building-notice" class="rounded-lg border border-emerald-500/40 bg-emerald-950/30 px-3 py-2 text-emerald-200">
      {{ notice }}
    </p>
    <div class="grid grid-cols-1 gap-3 md:grid-cols-2">
      <label v-for="f in texts" :key="f.key" class="block space-y-1 text-slate-400">
        <span>{{ f.label }}</span>
        <input v-model.trim="form[f.key]" required :pattern="'pattern' in f ? f.pattern : undefined" :class="INPUT" />
      </label>
      <label v-for="f in numbers" :key="f.key" class="block space-y-1 text-slate-400">
        <span>{{ f.label }}</span>
        <input v-model.number="form[f.key]" required type="number" min="0" :max="f.max" :class="[INPUT, 'font-mono']" />
      </label>
    </div>
    <button
      type="submit"
      :disabled="busy"
      class="rounded-lg bg-emerald-500 px-4 py-2 text-xs font-bold text-slate-950 hover:bg-emerald-400 disabled:opacity-50"
    >
      {{ building ? 'Save the building' : 'Create the building' }}
    </button>
  </form>
</template>

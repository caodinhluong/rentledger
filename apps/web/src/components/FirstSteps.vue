<script setup lang="ts">
import { ref } from 'vue';
import { api, type UserRole } from '../api';
import BuildingForm from './BuildingForm.vue';

/** What to do for a tenant without an active lease, or for a house that is not set up. */
defineProps<{ role: UserRole }>();
const emit = defineEmits<{ done: [] }>();

const INPUT = 'w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-white';
const BUTTON = 'rounded-lg bg-emerald-500 px-4 py-2 text-xs font-bold text-slate-950 hover:bg-emerald-400 disabled:opacity-50';

const code = ref('');
const busy = ref(false);
const error = ref('');

async function redeem() {
  busy.value = true;
  error.value = '';
  try {
    await api.redeem(code.value);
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

    <form v-if="role === 'TENANT'" class="space-y-3" @submit.prevent="redeem">
      <h2 class="text-sm font-semibold text-white">Your account has no active lease</h2>
      <p class="text-slate-400">Ask your landlord for an invitation code.</p>
      <label class="block space-y-1 text-slate-400">
        <span>Invitation code</span>
        <input v-model="code" required autocomplete="off" placeholder="XXXX-XXXX-XXXX-XXXX" :class="[INPUT, 'font-mono']" />
      </label>
      <button type="submit" :disabled="busy" :class="BUTTON">Open my lease</button>
    </form>

    <BuildingForm v-else-if="role === 'LANDLORD'" @saved="emit('done')" />

    <p v-else class="text-slate-300">There is no building yet. The landlord has to set it up first.</p>
  </section>
</template>

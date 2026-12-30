<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { API_BASE, api, type SepayConnection, type SepayKey } from '../api';

const connection = ref<SepayConnection | null>(null);
/** The key is only in the answer that made it. Another tab may have made a newer one since. */
const fresh = ref<SepayKey | null>(null);
const secretKey = computed(() => (fresh.value?.id === connection.value?.id ? fresh.value?.secretKey : undefined));
const loaded = ref(false);
/** The change that waits for a second click, because the bank stops reporting until SePay knows the new key. */
const asking = ref<'' | 'renew' | 'end'>('');
const busy = ref(false);
const error = ref('');

const address = (id: string) => `${API_BASE}/v1/webhooks/sepay/${id}`;
const isLocal = /^https?:\/\/(localhost|127\.|10\.|192\.168\.|\[::1\])/.test(API_BASE);

async function run(work: () => Promise<unknown>) {
  busy.value = true;
  error.value = '';
  try {
    await work();
    connection.value = (await api.sepayConnection()).connection;
    loaded.value = true;
    asking.value = '';
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'That did not work';
  } finally {
    busy.value = false;
  }
}

const refresh = () => run(async () => undefined);
const connect = () =>
  run(async () => {
    const made = await api.connectSepay();
    fresh.value = made;
    // Before the next request can fail: the new key must not stand next to the old address
    connection.value = { id: made.id, createdAt: new Date().toISOString(), lastMessageAt: null };
  });
const disconnect = () =>
  run(async () => {
    await api.disconnectSepay();
    fresh.value = null;
  });

onMounted(refresh);
</script>

<template>
  <div data-testid="sepay" class="space-y-3 rounded-xl border border-slate-800 bg-slate-900/60 p-5">
    <div>
      <h3 class="text-sm font-semibold text-white">Bank transfers through SePay</h3>
      <p class="mt-0.5 text-slate-400">
        SePay (sepay.vn) reads the incoming transfers of your bank account and reports them here, so that invoices are paid by themselves.
      </p>
    </div>
    <p v-if="error" role="alert" class="rounded-lg border border-rose-500/40 bg-rose-950/40 px-3 py-2 text-rose-200">{{ error }}</p>

    <template v-if="connection">
      <div class="text-slate-300">
        <span v-if="connection.lastMessageAt" class="text-emerald-300">Last message from SePay: {{ new Date(connection.lastMessageAt).toLocaleString() }}</span>
        <span v-else class="text-amber-200">No message from SePay yet. Its “Test send” (⋮ menu of the webhook) shows up here. With the id 0 it books nothing.</span>
        <button type="button" :disabled="busy" class="ml-2 text-sky-300 hover:text-white disabled:opacity-50" @click="refresh">Check again</button>
      </div>
      <dl class="space-y-2">
        <div>
          <dt class="text-slate-400">URL</dt>
          <dd class="select-all break-all font-mono text-white">{{ address(connection.id) }}</dd>
        </div>
        <div v-if="secretKey" data-testid="sepay-key" class="rounded-lg border border-sky-500/40 bg-sky-950/30 px-3 py-2">
          <dt class="text-sky-200">Secret Key, shown only now</dt>
          <dd class="select-all break-all font-mono text-white">{{ secretKey }}</dd>
        </div>
      </dl>
      <p v-if="isLocal" class="text-amber-200">This is an address of your own network. SePay only reaches a public one.</p>
      <ol v-if="secretKey || !connection.lastMessageAt" class="list-decimal space-y-1 pl-4 text-slate-400">
        <li>At SePay, add a webhook with this URL, for money in (“Có tiền vào”), as JSON.</li>
        <li>Turn on “Tự động gửi lại khi server trả lỗi”, or a transfer gets lost while this server is down.</li>
        <li>Choose every bank account that your buildings have, and no other. The numbers have to be the ones under “Building”.</li>
        <li>As security choose HMAC-SHA256 and enter the Secret Key.</li>
      </ol>
      <div class="flex flex-wrap items-center gap-2">
        <template v-if="!asking">
          <button type="button" class="rounded-lg border border-slate-700 px-3 py-1.5 text-slate-300 hover:bg-slate-800" @click="asking = 'renew'">New key</button>
          <button type="button" class="rounded-lg border border-slate-700 px-3 py-1.5 text-slate-300 hover:bg-slate-800" @click="asking = 'end'">Disconnect</button>
        </template>
        <template v-else>
          <span class="text-amber-200">{{ asking === 'renew' ? 'The URL and the key of now stop working at once.' : 'Transfers through SePay will not arrive here any more.' }}</span>
          <button type="button" :disabled="busy" class="rounded-lg bg-rose-500 px-3 py-1.5 font-bold text-white hover:bg-rose-400 disabled:opacity-50" @click="asking === 'renew' ? connect() : disconnect()">
            {{ asking === 'renew' ? 'Yes, make a new one' : 'Yes, disconnect' }}
          </button>
          <button type="button" class="text-slate-400 hover:text-white" @click="asking = ''">Cancel</button>
        </template>
      </div>
    </template>
    <button v-else-if="loaded" type="button" :disabled="busy" class="rounded-lg bg-emerald-500 px-4 py-2 font-bold text-slate-950 hover:bg-emerald-400 disabled:opacity-50" @click="connect">
      Connect SePay
    </button>
  </div>
</template>

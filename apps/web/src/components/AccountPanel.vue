<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { api, canRole, tokenStore, type AccountItem, type AuthUser, type ResetCode } from '../api';

const props = defineProps<{ user: AuthUser }>();
const emit = defineEmits<{ signedOut: [] }>();

const INPUT = 'w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-white';
const currentPassword = ref('');
const newPassword = ref('');
const accounts = ref<AccountItem[]>([]);
/** The account that is about to be closed. */
const closing = ref('');
const resetCode = ref<ResetCode | null>(null);
const busy = ref(false);
const notice = ref('');
const error = ref('');

const isLandlord = canRole(props.user.role, 'LANDLORD');

async function run(work: () => Promise<string>) {
  busy.value = true;
  notice.value = '';
  error.value = '';
  resetCode.value = null;
  try {
    notice.value = await work();
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'That did not work';
  } finally {
    busy.value = false;
  }
}

const loadAccounts = async () => (accounts.value = (await api.accounts()).accounts);

onMounted(() => {
  if (isLandlord) void run(async () => (await loadAccounts(), ''));
});

const changePassword = () =>
  run(async () => {
    const res = await api.changePassword(currentPassword.value, newPassword.value);
    if (tokenStore.getUser() !== props.user.id) {
      // Signed out while this was on its way: nobody may find a session here
      await api.logout(res.refreshToken);
      return '';
    }
    tokenStore.set(res);
    currentPassword.value = newPassword.value = '';
    return 'Your password is changed. Every other device is signed out.';
  });

const signOutEverywhere = () =>
  run(async () => {
    await api.logoutEverywhere();
    emit('signedOut');
    return '';
  });

const createResetCode = (account: AccountItem) =>
  run(async () => {
    resetCode.value = await api.createResetCode(account.id);
    return '';
  });

const setAccess = (account: AccountItem, open: boolean) =>
  run(async () => {
    await api.setAccess(account.id, open);
    closing.value = '';
    await loadAccounts();
    return open ? `${account.email} can sign in again.` : `${account.email} is signed out and cannot sign in any more.`;
  });
</script>

<template>
  <div class="space-y-5 text-xs">
    <p v-if="notice" data-testid="account-notice" role="status" class="rounded-xl border border-emerald-500/40 bg-emerald-950/30 px-4 py-2.5 text-emerald-200">{{ notice }}</p>
    <p v-if="error" role="alert" class="rounded-xl border border-rose-500/40 bg-rose-950/40 px-4 py-2.5 text-rose-200">{{ error }}</p>

    <div v-if="resetCode" data-testid="reset-code" class="rounded-xl border border-sky-500/40 bg-sky-950/30 px-4 py-3 text-sky-100">
      Reset code for {{ resetCode.email }}:
      <strong class="select-all font-mono text-sm text-white">{{ resetCode.code }}</strong>
      <div class="mt-1 text-sky-200/80">
        Shown only now. It works once, until {{ new Date(resetCode.expiresAt).toLocaleString() }}, under “Forgot the password?” on the sign-in page.
        Give it only to this person: whoever has it gets into the account.
      </div>
    </div>

    <div class="grid grid-cols-1 lg:grid-cols-2 gap-5">
      <form class="space-y-3 rounded-xl border border-slate-800 bg-slate-900/60 p-5" data-testid="password-form" @submit.prevent="changePassword">
        <h3 class="text-sm font-semibold text-white">Change your password</h3>
        <input type="text" :value="user.email" autocomplete="username" readonly hidden />
        <div>
          <label for="current-password" class="mb-1 block text-slate-400">Current password</label>
          <input id="current-password" v-model="currentPassword" type="password" required autocomplete="current-password" :class="INPUT" />
        </div>
        <div>
          <label for="new-password" class="mb-1 block text-slate-400">New password (8 characters or more)</label>
          <input id="new-password" v-model="newPassword" type="password" required minlength="8" maxlength="200" autocomplete="new-password" :class="INPUT" />
        </div>
        <button type="submit" :disabled="busy" class="rounded-lg bg-emerald-500 px-4 py-2 font-bold text-slate-950 hover:bg-emerald-400 disabled:opacity-50">
          Change the password
        </button>
      </form>

      <div class="h-fit space-y-3 rounded-xl border border-slate-800 bg-slate-900/60 p-5">
        <h3 class="text-sm font-semibold text-white">Lost a phone, or signed in on a computer that is not yours?</h3>
        <p class="text-slate-400">This ends every session of {{ user.email }}, also the one here.</p>
        <button type="button" :disabled="busy" class="rounded-lg border border-slate-700 px-4 py-2 text-slate-200 hover:bg-slate-800 disabled:opacity-50" @click="signOutEverywhere">
          Sign out on every device
        </button>
      </div>
    </div>

    <div v-if="isLandlord" class="overflow-hidden rounded-xl border border-slate-800 bg-slate-900/60">
      <div class="border-b border-slate-800 px-5 py-3">
        <h3 class="text-sm font-semibold text-white">People with an account</h3>
        <p class="mt-0.5 text-slate-400">Closing an account signs the person out at once. Their records stay.</p>
      </div>
      <ul class="divide-y divide-slate-800/70">
        <li v-for="a in accounts" :key="a.id" data-testid="account-row" class="flex flex-wrap items-center justify-between gap-2 px-5 py-3">
          <div class="min-w-0">
            <div class="font-medium" :class="a.open ? 'text-slate-100' : 'text-slate-500'">{{ a.name }}</div>
            <div class="break-all text-slate-400">{{ a.email }} · {{ a.role }}{{ a.unitCode ? ` · ${a.unitCode}` : '' }}{{ a.open ? '' : ' · closed' }}</div>
          </div>
          <span v-if="a.demo" class="text-slate-500">demo account</span>
          <div v-else-if="a.id !== user.id" class="flex items-center gap-2">
            <button v-if="!a.open" type="button" :disabled="busy" class="rounded-lg border border-slate-700 px-3 py-1.5 text-slate-300 hover:bg-slate-800 disabled:opacity-50" @click="setAccess(a, true)">
              Let them in again
            </button>
            <template v-else-if="closing !== a.id">
              <button v-if="a.role !== 'LANDLORD'" type="button" :disabled="busy" class="rounded-lg border border-slate-700 px-3 py-1.5 text-slate-300 hover:bg-slate-800 disabled:opacity-50" @click="createResetCode(a)">
                Forgot the password
              </button>
              <button type="button" class="rounded-lg border border-slate-700 px-3 py-1.5 text-slate-300 hover:bg-slate-800" @click="closing = a.id">
                Close
              </button>
            </template>
            <template v-else>
              <button type="button" :disabled="busy" class="rounded-lg bg-rose-500 px-3 py-1.5 font-bold text-white hover:bg-rose-400 disabled:opacity-50" @click="setAccess(a, false)">
                Yes, close it
              </button>
              <button type="button" class="text-slate-400 hover:text-white" @click="closing = ''">Cancel</button>
            </template>
          </div>
        </li>
      </ul>
    </div>
  </div>
</template>

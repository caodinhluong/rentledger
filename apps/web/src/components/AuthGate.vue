<script setup lang="ts">
import { ref, watch } from 'vue';
import { KeyRound, Landmark, ShieldCheck, UserPlus } from 'lucide-vue-next';
import { api, tokenStore, type AuthUser } from '../api';

defineProps<{ demo: boolean; notice?: string }>();
const emit = defineEmits<{ authenticated: [user: AuthUser] }>();

const mode = ref<'login' | 'register' | 'reset'>('login');
const name = ref('');
const email = ref('');
const password = ref('');
const inviteCode = ref('');
const resetCode = ref('');
const busy = ref(false);
const error = ref('');

// A wrong guess must not become the new password
watch(mode, () => (password.value = error.value = ''));

const demoAccounts = [
  {
    label: 'Landlord Demo',
    email: 'landlord@rentledger.dev',
    badge: 'FULL FINTECH OPS',
    desc: 'Leases, Security Deposits (2200), Void Reversals, Batch Billing & Audit Trail',
    cls: 'border-emerald-500/40 bg-emerald-500/10 hover:bg-emerald-500/20 text-emerald-200',
  },
  {
    label: 'Accountant Demo',
    email: 'accountant@rentledger.dev',
    badge: 'BILLING & GL',
    desc: 'Issue EVN Bills, Apply Credit (2100), Manual-Match Unmatched Queue & Export CSV',
    cls: 'border-sky-500/40 bg-sky-500/10 hover:bg-sky-500/20 text-sky-200',
  },
  {
    label: 'Tenant Demo (P302)',
    email: 'tenant@rentledger.dev',
    badge: 'UNIT ISOLATED',
    desc: 'Read-only personal portal: views ONLY Unit P302 invoices & dynamic VietQR',
    cls: 'border-amber-500/40 bg-amber-500/10 hover:bg-amber-500/20 text-amber-200',
  },
];

async function loginDemo(demoEmail: string) {
  busy.value = true;
  error.value = '';
  try {
    const res = await api.login(demoEmail, 'rentledger123');
    tokenStore.set(res);
    emit('authenticated', res.user);
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'Demo login failed';
  } finally {
    busy.value = false;
  }
}

async function handleSubmit() {
  busy.value = true;
  error.value = '';
  try {
    const res =
      mode.value === 'login'
        ? await api.login(email.value, password.value)
        : mode.value === 'reset'
          ? await api.resetPassword(resetCode.value, password.value)
          : await api.register(name.value, email.value, password.value, inviteCode.value);
    tokenStore.set(res);
    emit('authenticated', res.user);
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'Authentication failed';
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <div class="min-h-screen bg-[#070b13] text-slate-100 flex items-center justify-center p-5">
    <div class="w-full max-w-4xl grid grid-cols-1 md:grid-cols-2 gap-6 items-stretch">
      <!-- Left: FinTech Brand & 1-Click Demo RBAC -->
      <div class="rounded-2xl border border-slate-800 bg-slate-900/60 p-6 flex flex-col justify-between space-y-5">
        <div class="space-y-3">
          <div class="flex items-center gap-2.5">
            <div class="flex h-9 w-9 items-center justify-center rounded-xl border border-emerald-500/40 bg-emerald-500/15 text-emerald-400">
              <Landmark class="h-5 w-5" />
            </div>
            <div>
              <div class="flex items-center gap-2">
                <span class="text-lg font-bold text-white">RentLedger</span>
                <span class="rounded bg-emerald-500/15 border border-emerald-500/30 px-1.5 py-0.5 font-mono text-[10px] font-bold text-emerald-300">
                  v2.6
                </span>
              </div>
              <p class="text-[11px] text-slate-400">
                Java 21 · Spring Boot 3.4 · Double-Entry Ledger · EMVCo VietQR
              </p>
            </div>
          </div>
          <p class="text-xs text-slate-400 leading-relaxed">
            8-account immutable double-entry ledger (`1100` Cash · `1200` AR · `2100` Advance Credit · `2190` Unidentified ·
            `2200` Security Deposit · `4100/4200/4300` Revenue), progressive electricity prices of the state with VAT, and idempotent bank reconciliation.
          </p>
        </div>

        <div v-if="demo" class="space-y-2.5">
          <div class="flex items-center gap-1.5 text-[11px] font-semibold uppercase tracking-wider text-slate-400">
            <ShieldCheck class="h-3.5 w-3.5 text-emerald-400" />
            1-Click Demo RBAC Sign-In
          </div>
          <button
            v-for="acc in demoAccounts"
            :key="acc.email"
            type="button"
            :disabled="busy"
            class="w-full rounded-xl border px-3.5 py-2.5 text-left transition disabled:opacity-50"
            :class="acc.cls"
            @click="loginDemo(acc.email)"
          >
            <div class="flex items-center justify-between">
              <span class="text-xs font-bold">{{ acc.label }}</span>
              <span class="rounded bg-black/30 px-1.5 py-0.5 font-mono text-[10px]">
                {{ acc.badge }}
              </span>
            </div>
            <div class="mt-0.5 text-[11px] opacity-80">{{ acc.desc }}</div>
          </button>
        </div>
      </div>

      <!-- Right: Credentials Sign-In / Register -->
      <div class="rounded-2xl border border-slate-800 bg-slate-950 p-6 flex flex-col justify-center space-y-4">
        <div class="flex gap-2">
          <button
            type="button"
            class="flex-1 inline-flex items-center justify-center gap-1.5 rounded-lg py-2 text-xs font-semibold"
            :class="mode === 'login' ? 'bg-slate-800 text-white' : 'text-slate-400 hover:text-slate-200'"
            @click="mode = 'login'"
          >
            <KeyRound class="h-3.5 w-3.5" /> Sign In
          </button>
          <button
            type="button"
            class="flex-1 inline-flex items-center justify-center gap-1.5 rounded-lg py-2 text-xs font-semibold"
            :class="mode === 'register' ? 'bg-slate-800 text-white' : 'text-slate-400 hover:text-slate-200'"
            @click="mode = 'register'"
          >
            <UserPlus class="h-3.5 w-3.5" /> Register with a code
          </button>
        </div>

        <div v-if="notice && !error" role="status" data-testid="sign-in-notice" class="rounded-lg border border-amber-500/40 bg-amber-950/30 px-3 py-2 text-xs text-amber-200">
          {{ notice }}
        </div>
        <div
          v-if="error"
          role="alert"
          class="rounded-lg border border-rose-500/40 bg-rose-950/40 px-3 py-2 text-xs text-rose-200"
        >
          {{ error }}
        </div>

        <form class="space-y-3" @submit.prevent="handleSubmit">
          <div v-if="mode === 'register'">
            <label class="block text-[11px] text-slate-400 mb-1">Full Name</label>
            <input
              v-model="name"
              type="text"
              required
              placeholder="Nguyen Van A"
              class="w-full rounded-lg border border-slate-700 bg-slate-900 px-3 py-2 text-xs text-white"
            />
          </div>
          <template v-if="mode === 'reset'">
            <p class="text-xs text-slate-400">Ask your landlord for a reset code. It works once, for 24 hours.</p>
            <div>
              <label for="reset-code" class="block text-[11px] text-slate-400 mb-1">Reset code</label>
              <input
                id="reset-code"
                v-model="resetCode"
                type="text"
                required
                maxlength="40"
                autocomplete="off"
                placeholder="XXXX-XXXX-XXXX-XXXX"
                class="w-full rounded-lg border border-slate-700 bg-slate-900 px-3 py-2 font-mono text-xs text-white"
              />
            </div>
          </template>
          <div v-else>
            <label class="block text-[11px] text-slate-400 mb-1">Email</label>
            <input
              v-model="email"
              type="email"
              required
              class="w-full rounded-lg border border-slate-700 bg-slate-900 px-3 py-2 text-xs text-white"
            />
          </div>
          <div>
            <label for="password" class="block text-[11px] text-slate-400 mb-1">{{ mode === 'reset' ? 'New password (8 characters or more)' : 'Password' }}</label>
            <input
              id="password"
              v-model="password"
              type="password"
              required
              :minlength="mode === 'login' ? undefined : 8"
              :autocomplete="mode === 'login' ? 'current-password' : 'new-password'"
              class="w-full rounded-lg border border-slate-700 bg-slate-900 px-3 py-2 text-xs text-white"
            />
          </div>
          <div v-if="mode === 'register'">
            <label for="invite-code" class="block text-[11px] text-slate-400 mb-1">Invitation code from your landlord</label>
            <input
              id="invite-code"
              v-model="inviteCode"
              type="text"
              required
              autocomplete="off"
              placeholder="XXXX-XXXX-XXXX-XXXX"
              class="w-full rounded-lg border border-slate-700 bg-slate-900 px-3 py-2 font-mono text-xs text-white"
            />
          </div>
          <button
            type="submit"
            :disabled="busy"
            class="w-full rounded-lg bg-emerald-500 py-2.5 text-xs font-bold text-slate-950 hover:bg-emerald-400 disabled:opacity-50"
          >
            {{ mode === 'login' ? 'Sign In to RentLedger' : mode === 'reset' ? 'Set the new password' : 'Create Account' }}
          </button>
          <button v-if="mode === 'login'" type="button" class="text-xs text-slate-400 underline hover:text-white" @click="mode = 'reset'">
            Forgot the password?
          </button>
        </form>
      </div>
    </div>
  </div>
</template>

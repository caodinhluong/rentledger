import { defineStore } from 'pinia';
import { ref, computed } from 'vue';
import {
  api,
  canRole,
  onSessionEnd,
  tokenStore,
  type AuditLogItem,
  type AuthUser,
  type BuildingItem,
  type BuildingOverview,
  type InvoiceItem,
  type ReconciliationResult,
} from '../api';

export const useRentStore = defineStore('rentledger', () => {
  const user = ref<AuthUser | null>(null);
  const authChecked = ref(false);
  /** Why the sign-in page is shown, when nobody asked for it. */
  const signInNotice = ref('');
  /** Demo accounts and simulated transfers exist. */
  const demo = ref(false);
  const buildings = ref<BuildingItem[]>([]);
  const activeBuildingId = ref<string>('');
  const overview = ref<BuildingOverview | null>(null);
  const auditLogs = ref<AuditLogItem[]>([]);
  const selectedInvoiceId = ref<string>('');
  const lastTxId = ref<string>('');
  const lastRecon = ref<ReconciliationResult | null>(null);
  const loading = ref(false);
  const error = ref<string | null>(null);

  const selectedInvoice = computed<InvoiceItem | null>(() => {
    if (!overview.value) return null;
    return (
      overview.value.invoices.find((i) => i.id === selectedInvoiceId.value) ||
      overview.value.invoices[0] ||
      null
    );
  });

  async function checkSession() {
    demo.value = await api.health().then((h) => h.demo, () => false);
    const tok = tokenStore.getAccess();
    if (!tok) {
      authChecked.value = true;
      return;
    }
    try {
      const res = await api.me();
      user.value = res.user;
      await bootstrap();
    } catch (err) {
      // Without an answer the tokens may still be good
      if (tokenStore.getAccess()) {
        signInNotice.value = `RentLedger does not answer (${err instanceof Error ? err.message : 'unknown error'}). Reload the page in a moment.`;
      }
      user.value = null;
    } finally {
      authChecked.value = true;
    }
  }

  async function setAuthenticated(u: AuthUser) {
    user.value = u;
    signInNotice.value = '';
    selectedInvoiceId.value = '';
    lastRecon.value = null;
    await bootstrap();
  }

  const tokensAreMine = () => tokenStore.getUser() === user.value?.id;

  function logout() {
    const refreshToken = tokensAreMine() ? tokenStore.getRefresh() : null;
    // This window is signed out in any case. Without an answer the session ends by itself after a week
    if (refreshToken) void api.logout(refreshToken).catch(() => {});
    leave();
  }

  onSessionEnd(() => {
    if (user.value) signInNotice.value = 'Your session has ended. Please sign in again.';
    leave();
  });

  // Somebody signed out or in in another tab. This one follows, so that nobody works with the rights of another person
  window.addEventListener('storage', () => {
    if (!user.value || tokensAreMine()) return;
    leave();
    void checkSession();
  });

  function leave() {
    if (tokensAreMine()) tokenStore.clear();
    user.value = null;
    buildings.value = [];
    activeBuildingId.value = '';
    overview.value = null;
    auditLogs.value = [];
    selectedInvoiceId.value = '';
    lastRecon.value = null;
    lastTxId.value = '';
  }

  async function bootstrap() {
    if (!user.value) return;
    loading.value = true;
    error.value = null;
    try {
      const res = await api.listBuildings();
      buildings.value = res.buildings;
      if (!res.buildings.some((b) => b.id === activeBuildingId.value)) {
        activeBuildingId.value = res.buildings[0]?.id ?? '';
      }
      if (activeBuildingId.value) {
        await refreshOverview();
      }
    } catch (err) {
      error.value = err instanceof Error ? err.message : 'Unable to reach RentLedger Java API';
    } finally {
      loading.value = false;
    }
  }

  async function refreshOverview() {
    if (!activeBuildingId.value || !user.value) return;
    overview.value = await api.getOverview(activeBuildingId.value);
    if (
      overview.value.invoices.length > 0 &&
      !overview.value.invoices.some((i) => i.id === selectedInvoiceId.value)
    ) {
      const firstUnpaid = overview.value.invoices.find(
        (i) => i.status === 'UNPAID' || i.status === 'PARTIALLY_PAID',
      );
      selectedInvoiceId.value = (firstUnpaid || overview.value.invoices[0]!).id;
    }
    if (canRole(user.value.role, 'ACCOUNTANT')) {
      try {
        const res = await api.listAuditLogs();
        auditLogs.value = res.logs;
      } catch {
        auditLogs.value = [];
      }
    } else {
      auditLogs.value = [];
    }
  }

  async function simulatePayment(mode: 'exact' | 'partial' | 'overpay' | 'unmatched' | 'replay') {
    const inv = selectedInvoice.value;
    if (!inv && mode !== 'unmatched') return;

    const txId =
      mode === 'replay' && lastTxId.value
        ? lastTxId.value
        : `FT${Date.now().toString().slice(-8)}${Math.floor(Math.random() * 90 + 10)}`;

    let amount = inv ? inv.amountDueVnd : 1_000_000;
    let memo = inv
      ? `MBVCB.${inv.tenantName.toUpperCase()} CK TIEN PHONG ${inv.referenceCode}`
      : 'CK TIEN PHONG';

    if (mode === 'partial' && inv) {
      amount = Math.max(100_000, Math.round(inv.amountDueVnd / 2 / 1000) * 1000);
    } else if (mode === 'overpay' && inv) {
      amount = inv.amountDueVnd + 300_000;
    } else if (mode === 'unmatched') {
      amount = 1_500_000;
      memo = 'VCB KHACH CHUYEN TIEN PHONG QUEN GHI MA HOA DON';
    } else if (mode === 'replay' && inv) {
      amount = Math.max(500_000, inv.totalAmountVnd);
    }

    const res = await api.simulateWebhook({
      externalTxId: txId,
      bankCode: mode === 'unmatched' ? 'VCB' : 'MB',
      amountVnd: amount,
      memo,
    });

    lastTxId.value = txId;
    lastRecon.value = res;
    await refreshOverview();
  }

  return {
    user,
    authChecked,
    signInNotice,
    demo,
    buildings,
    activeBuildingId,
    overview,
    auditLogs,
    selectedInvoiceId,
    selectedInvoice,
    lastTxId,
    lastRecon,
    loading,
    error,
    checkSession,
    setAuthenticated,
    logout,
    leave,
    bootstrap,
    refreshOverview,
    simulatePayment,
  };
});

import { defineStore } from 'pinia';
import { ref, computed } from 'vue';
import {
  api,
  type BuildingItem,
  type BuildingOverview,
  type InvoiceItem,
  type ReconciliationResult,
} from '../api';

export const useRentStore = defineStore('rentledger', () => {
  const buildings = ref<BuildingItem[]>([]);
  const activeBuildingId = ref<string>('');
  const overview = ref<BuildingOverview | null>(null);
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

  async function bootstrap() {
    loading.value = true;
    error.value = null;
    try {
      const res = await api.listBuildings();
      buildings.value = res.buildings;
      if (res.buildings.length > 0 && !activeBuildingId.value) {
        activeBuildingId.value = res.buildings[0]!.id;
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
    if (!activeBuildingId.value) return;
    overview.value = await api.getOverview(activeBuildingId.value);
    if (!selectedInvoiceId.value && overview.value.invoices.length > 0) {
      const firstUnpaid = overview.value.invoices.find((i) => i.status !== 'PAID');
      selectedInvoiceId.value = (firstUnpaid || overview.value.invoices[0]!).id;
    }
  }

  async function simulatePayment(mode: 'exact' | 'partial' | 'overpay' | 'replay') {
    const inv = selectedInvoice.value;
    if (!inv) return;

    const txId =
      mode === 'replay' && lastTxId.value
        ? lastTxId.value
        : `FT${Date.now().toString().slice(-8)}${Math.floor(Math.random() * 90 + 10)}`;

    let amount = inv.amountDueVnd;
    if (mode === 'partial') {
      amount = Math.max(100_000, Math.round((inv.amountDueVnd / 2) / 1000) * 1000);
    } else if (mode === 'overpay') {
      amount = inv.amountDueVnd + 300_000;
    } else if (mode === 'replay') {
      amount = Math.max(500_000, inv.totalAmountVnd);
    }

    const res = await api.simulateWebhook({
      externalTxId: txId,
      bankCode: 'MB',
      amountVnd: amount,
      memo: `MBVCB.${inv.tenantName.toUpperCase()} CK TIEN PHONG ${inv.referenceCode}`,
    });

    lastTxId.value = txId;
    lastRecon.value = res;
    await refreshOverview();
  }

  return {
    buildings,
    activeBuildingId,
    overview,
    selectedInvoiceId,
    selectedInvoice,
    lastTxId,
    lastRecon,
    loading,
    error,
    bootstrap,
    refreshOverview,
    simulatePayment,
  };
});

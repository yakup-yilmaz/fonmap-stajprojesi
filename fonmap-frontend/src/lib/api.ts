/** FONMAP Spring Boot REST API istemcisi. */

import {
  Fund,
  AssetClass,
  ConfidenceLevel,
  EstimateResult,
  EstimateDetail,
  BacktestReport,
  RollingWindowSummary,
  DailyBacktestRow,
  PendingAlias,
  UploadReportResponse,
  FundReportHistory,
  PdfPreviewResponse,
  BatchBacktestResult,
  DeleteFundResponse,
  RestoreFundResponse,
} from '@/types/fonmap';

const API_BASE_URL =
  process.env.NEXT_PUBLIC_API_URL || 'http://localhost:8080/api/v1';

interface RawLiveFundCard {
  fundCode: string;
  fundTitle: string;
  manager?: string | null;
  estimatedReturn?: number | null;
  officialPrice?: number | null;
  currentPrice?: number | null;
  estimatedPrice?: number | null;
  coverageRatio?: number | null;
  confidenceLevel?: ConfidenceLevel | null;
  calculatedAt?: string | null;
  snapshotDate?: string | null;
  totalNetAssetValue?: number | null;
  stockRatio?: number | null;
  viopCashRatio?: number | null;
}

interface RawContributorItem {
  ticker: string;
  title?: string | null;
  assetClass?: string | null;
  effectiveWeight?: number | null;
  assetReturn?: number | null;
  weightedContribution?: number | null;
  isShort?: boolean | null;
}

interface RawFundEstimateDetail extends RawLiveFundCard {
  leaders?: RawContributorItem[] | null;
  laggards?: RawContributorItem[] | null;
  allHoldings?: RawContributorItem[] | null;
}

interface RawRollingWindowSummary {
  windowLabel?: string;
  daysCount?: number;
  meanAbsoluteError?: number;
  rootMeanSquaredError?: number;
  directionalAccuracy?: number;
  successRate?: number;
}

interface RawBacktestDailyRecord {
  date: string;
  previousTefasPrice?: number | null;
  actualTefasPrice?: number | null;
  estimatedTefasPrice?: number | null;
  estimatedReturn?: number | null;
  predictedReturn?: number | null;
  actualReturn?: number | null;
  errorDiff?: number | null;
  absoluteError?: number | null;
  directionMatched?: boolean | null;
  toleranceStatus?: string | null;
  snapshotTransitionDay?: boolean | null;
  transitionRemark?: string | null;
}

interface RawBacktestReport {
  status?: 'SUCCESS' | 'INSUFFICIENT_HISTORY' | 'NO_DATA';
  message?: string | null;
  minDaysRequired?: number;
  fundCode?: string;
  fundTitle?: string;
  fundCategory?: string;
  category?: string;
  startDate?: string;
  endDate?: string;
  totalDays?: number;
  totalDaysTested?: number;
  availableSnapshotCount?: number;
  earliestTestableDate?: string | null;
  latestTestableDate?: string | null;
  snapshotTransitionLogs?: string[];
  chainStatus?: 'VALID' | 'MISSING_LATEST_SNAPSHOT' | 'INTERMEDIATE_GAP_DETECTED';
  requiresNewerSnapshot?: boolean;
  integrityWarningMessage?: string | null;
  safeSimulationEndDate?: string | null;
  oneWeekSummary?: RawRollingWindowSummary | null;
  oneMonthSummary?: RawRollingWindowSummary | null;
  twoMonthsSummary?: RawRollingWindowSummary | null;
  mae?: number | null;
  meanAbsoluteError?: number | null;
  rmse?: number | null;
  rootMeanSquaredError?: number | null;
  directionalAccuracy?: number | null;
  overallSuccessRate?: number | null;
  successRate?: number | null;
  certifiedDaysCount?: number;
  missingDaysCount?: number;
  perfectDaysCount?: number;
  acceptableDaysCount?: number;
  anomalyDaysCount?: number;
  dailyComparisons?: DailyBacktestRow[];
  dailyRecords?: RawBacktestDailyRecord[];
}

interface RawPendingAlias {
  id: number;
  rawName: string;
  mappedTicker?: string | null;
  matchedTicker?: string | null;
  mappedTitle?: string | null;
  matchedTitle?: string | null;
  confidence?: number | null;
  matchConfidence?: number | null;
  createdAt?: string | null;
}

const VALID_ASSET_CLASSES: ReadonlySet<string> = new Set([
  'EQUITY',
  'VIOP',
  'FX',
  'COMMODITY',
  'BOND',
  'DEPOSIT',
  'FUND',
]);

function normalizeAssetClass(raw?: string | null): AssetClass {
  const upper = (raw || 'EQUITY').trim().toUpperCase();
  return VALID_ASSET_CLASSES.has(upper) ? (upper as AssetClass) : 'EQUITY';
}

/** Backend LocalDateTime veya saat dizgisini 'HH:mm:ss' (TSİ) biçimine çevirir. */
export function formatCalculationTime(timeStr?: string | null): string {
  if (!timeStr || !timeStr.trim()) {
    return '—';
  }

  const trimmed = timeStr.trim();

  if (trimmed.includes('T')) {
    try {
      const hasOffset = /[zZ]$|[+-]\d{2}:?\d{2}$/.test(trimmed);
      if (hasOffset) {
        const parsed = new Date(trimmed);
        if (!Number.isNaN(parsed.getTime())) {
          return parsed.toLocaleTimeString('tr-TR', {
            timeZone: 'Europe/Istanbul',
            hour: '2-digit',
            minute: '2-digit',
            second: '2-digit',
          });
        }
      }
      const timePart = trimmed.split('T')[1];
      if (timePart) {
        return timePart.split('.')[0].slice(0, 8);
      }
    } catch {
      // fallback
    }
  }

  if (trimmed.includes(':')) {
    return trimmed.split('.')[0].slice(0, 8);
  }

  return trimmed;
}

async function extractApiErrorMessage(res: Response, fallback: string): Promise<string> {
  try {
    const text = await res.text();
    if (!text) return fallback;
    try {
      const parsed = JSON.parse(text) as { message?: unknown; error?: unknown };
      if (parsed && typeof parsed.message === 'string' && parsed.message.trim()) {
        return parsed.message;
      }
      if (parsed && typeof parsed.error === 'string' && parsed.error.trim()) {
        return parsed.error;
      }
    } catch {
      // düz metin yanıtı
    }
    return text;
  } catch {
    return fallback;
  }
}

export async function fetchActiveFunds(): Promise<Fund[]> {
  try {
    const res = await fetch(`${API_BASE_URL}/funds`, {
      cache: 'no-store',
    });
    if (!res.ok) throw new Error(await extractApiErrorMessage(res, `HTTP ${res.status}: Fon listesi alınamadı`));
    const raw: Array<Omit<Fund, 'isActive'> & { isActive?: boolean }> = await res.json();
    return raw.map((f) => ({
      ...f,
      isActive: f.isActive ?? true,
    }));
  } catch (error) {
    console.warn('[API] Backend fon listesine ulaşılamadı:', error);
    throw error;
  }
}

export const OFFICIAL_MANAGERS: Record<string, string> = {
  TTE: 'İş Portföy Yönetimi A.Ş.',
  KHA: 'Pardus Portföy Yönetimi A.Ş.',
  ICZ: 'Ak Portföy Yönetimi A.Ş.',
};

/** BIST Pay Piyasası seans kontrolü (Europe/Istanbul: hafta içi 09:55 - 18:10). */
export function isMarketOpen(now: Date = new Date()): boolean {
  try {
    const formatter = new Intl.DateTimeFormat('en-US', {
      timeZone: 'Europe/Istanbul',
      weekday: 'short',
      hour: 'numeric',
      minute: 'numeric',
      hour12: false,
    });
    const parts = formatter.formatToParts(now);
    const weekday = parts.find((p) => p.type === 'weekday')?.value;
    const hour = parseInt(parts.find((p) => p.type === 'hour')?.value || '0', 10);
    const minute = parseInt(parts.find((p) => p.type === 'minute')?.value || '0', 10);

    if (weekday === 'Sat' || weekday === 'Sun') return false;

    const totalMinutes = hour * 60 + minute;
    const openMinutes = 9 * 60 + 55;   // 09:55
    const closeMinutes = 18 * 60 + 10; // 18:10

    return totalMinutes >= openMinutes && totalMinutes < closeMinutes;
  } catch {
    const day = now.getDay();
    if (day === 0 || day === 6) return false;
    const totalMinutes = now.getHours() * 60 + now.getMinutes();
    return totalMinutes >= 595 && totalMinutes < 1090;
  }
}

// Sayfa geçişlerinde anlık render için bellek önbelleği
let cachedLiveEstimates: EstimateResult[] = [];

export function clearCachedLiveEstimates(): void {
  cachedLiveEstimates = [];
}

export function getCachedEstimate(fundCode: string): EstimateResult | undefined {
  const code = fundCode.trim().toUpperCase();
  return cachedLiveEstimates.find((e) => e.fundCode.toUpperCase() === code);
}

export function getAllCachedEstimates(): EstimateResult[] {
  return cachedLiveEstimates;
}

export async function fetchLatestEstimates(
  force: boolean = false
): Promise<EstimateResult[]> {
  try {
    const url = force
      ? `${API_BASE_URL}/estimates/latest?force=true`
      : `${API_BASE_URL}/estimates/latest`;
    const res = await fetch(url, {
      cache: 'no-store',
    });
    if (!res.ok) throw new Error(await extractApiErrorMessage(res, `HTTP ${res.status}: Tahminler alınamadı`));
    const liveCards: RawLiveFundCard[] = await res.json();

    const mapped: EstimateResult[] = (Array.isArray(liveCards) ? liveCards : []).map((card) => {
      const code = (card.fundCode || '').toUpperCase();

      return {
        fundCode: card.fundCode,
        fundTitle: card.fundTitle,
        manager: card.manager || OFFICIAL_MANAGERS[code] || '—',
        estimatedReturn: Number(card.estimatedReturn ?? 0),
        currentPrice: card.officialPrice ?? card.currentPrice ?? null,
        estimatedPrice: card.estimatedPrice ?? null,
        coverageRatio: Number(card.coverageRatio ?? 0),
        confidenceLevel: card.confidenceLevel || 'LOW',
        calculatedAt: formatCalculationTime(card.calculatedAt),
        snapshotDate: card.snapshotDate || null,
        totalNetAssetValue: card.totalNetAssetValue ?? null,
        stockRatio: card.stockRatio ?? null,
        viopCashRatio: card.viopCashRatio ?? null,
        details: [],
      };
    });

    cachedLiveEstimates = mapped;
    return mapped;
  } catch (error) {
    console.warn('[API] Backend tahmin servisine ulaşılamadı:', error);
    throw error;
  }
}

export async function fetchFundEstimate(
  fundCode: string
): Promise<EstimateResult | null> {
  const cleanCode = fundCode.trim().toUpperCase();
  try {
    const res = await fetch(
      `${API_BASE_URL}/estimates/${cleanCode}`,
      { cache: 'no-store' }
    );
    if (!res.ok) throw new Error(`HTTP ${res.status}: Fon tahmini bulunamadı`);
    const data: RawFundEstimateDetail = await res.json();

    const mapContributor = (item: RawContributorItem): EstimateDetail => ({
      instrumentTicker: item.ticker,
      instrumentTitle: item.title || item.ticker,
      assetClass: normalizeAssetClass(item.assetClass),
      effectiveWeight: Number(item.effectiveWeight ?? 0),
      assetReturn: Number(item.assetReturn ?? 0),
      weightedContribution: Number(item.weightedContribution ?? 0),
      isShort: Boolean(item.isShort),
    });

    let allDetails: EstimateDetail[];
    if (Array.isArray(data.allHoldings) && data.allHoldings.length > 0) {
      allDetails = data.allHoldings.map(mapContributor);
    } else {
      const seen = new Set<string>();
      allDetails = [...(data.leaders || []), ...(data.laggards || [])]
        .map(mapContributor)
        .filter((d) => {
          const key = `${d.instrumentTicker}|${d.assetClass}|${Boolean(d.isShort)}`;
          if (seen.has(key)) return false;
          seen.add(key);
          return true;
        });
    }

    return {
      fundCode: data.fundCode,
      fundTitle: data.fundTitle,
      manager: data.manager || OFFICIAL_MANAGERS[cleanCode] || '—',
      estimatedReturn: Number(data.estimatedReturn ?? 0),
      currentPrice: data.currentPrice ?? data.officialPrice ?? null,
      estimatedPrice: data.estimatedPrice ?? null,
      coverageRatio: Number(data.coverageRatio ?? 0),
      confidenceLevel: data.confidenceLevel || 'LOW',
      calculatedAt: formatCalculationTime(data.calculatedAt),
      snapshotDate: data.snapshotDate || null,
      totalNetAssetValue: data.totalNetAssetValue ?? null,
      stockRatio: data.stockRatio ?? null,
      viopCashRatio: data.viopCashRatio ?? null,
      details: allDetails,
    };
  } catch (error) {
    console.warn(`[API] '${cleanCode}' tahmini alınamadı:`, error);
    return null;
  }
}

function mapRollingWindow(raw?: RawRollingWindowSummary | null): RollingWindowSummary | null {
  if (!raw) return null;
  const dirRaw = Number(raw.directionalAccuracy ?? 0);
  const succRaw = Number(raw.successRate ?? 0);
  return {
    windowLabel: raw.windowLabel || '',
    daysCount: Number(raw.daysCount ?? 0),
    meanAbsoluteError: Number(raw.meanAbsoluteError ?? 0),
    rootMeanSquaredError: Number(raw.rootMeanSquaredError ?? 0),
    directionalAccuracy: dirRaw <= 1 ? dirRaw * 100 : dirRaw,
    successRate: succRaw <= 1 ? succRaw * 100 : succRaw,
  };
}

function mapRawBacktestReport(raw: RawBacktestReport, code: string): BacktestReport {
  return {
    status: raw.status,
    message: raw.message ?? null,
    minDaysRequired: raw.minDaysRequired,
    fundCode: raw.fundCode || code,
    fundTitle: raw.fundTitle || `${code} Yatırım Fonu`,
    category: raw.fundCategory || raw.category || 'HİSSE SENEDİ YOĞUN',
    startDate: raw.startDate || '',
    endDate: raw.endDate || '',
    totalDays: raw.totalDays ?? raw.totalDaysTested ?? (raw.dailyRecords?.length || 0),
    availableSnapshotCount: raw.availableSnapshotCount ?? 0,
    earliestTestableDate: raw.earliestTestableDate || null,
    latestTestableDate: raw.latestTestableDate || null,
    snapshotTransitionLogs: raw.snapshotTransitionLogs || [],
    chainStatus: raw.chainStatus || 'VALID',
    requiresNewerSnapshot: Boolean(raw.requiresNewerSnapshot),
    integrityWarningMessage: raw.integrityWarningMessage || null,
    safeSimulationEndDate: raw.safeSimulationEndDate || null,
    oneWeekSummary: mapRollingWindow(raw.oneWeekSummary),
    oneMonthSummary: mapRollingWindow(raw.oneMonthSummary),
    twoMonthsSummary: mapRollingWindow(raw.twoMonthsSummary),
    mae: raw.mae ?? (raw.meanAbsoluteError != null ? Number(raw.meanAbsoluteError) : 0),
    rmse: raw.rmse ?? (raw.rootMeanSquaredError != null ? Number(raw.rootMeanSquaredError) : 0),
    directionalAccuracy: raw.directionalAccuracy != null
      ? (Number(raw.directionalAccuracy) <= 1 ? Number(raw.directionalAccuracy) * 100 : Number(raw.directionalAccuracy))
      : 0,
    overallSuccessRate: raw.overallSuccessRate != null
      ? Number(raw.overallSuccessRate)
      : (raw.successRate != null ? Number(raw.successRate) * 100 : 0),
    certifiedDaysCount: raw.certifiedDaysCount ?? (raw.dailyRecords?.length || 0),
    missingDaysCount: raw.missingDaysCount ?? 0,
    perfectDaysCount: raw.perfectDaysCount ?? 0,
    acceptableDaysCount: raw.acceptableDaysCount ?? 0,
    anomalyDaysCount: raw.anomalyDaysCount ?? 0,
    dailyComparisons: raw.dailyComparisons || (raw.dailyRecords || []).map((r) => ({
      date: r.date,
      previousTefasPrice: r.previousTefasPrice != null ? Number(r.previousTefasPrice) : null,
      actualTefasPrice: r.actualTefasPrice != null ? Number(r.actualTefasPrice) : null,
      estimatedTefasPrice: r.estimatedTefasPrice != null ? Number(r.estimatedTefasPrice) : null,
      predictedReturn: Number(r.estimatedReturn ?? r.predictedReturn ?? 0),
      actualReturn: r.actualReturn != null ? Number(r.actualReturn) : null,
      errorDiff: r.errorDiff != null ? Number(r.errorDiff) : null,
      absoluteError: r.absoluteError != null ? Number(r.absoluteError) : null,
      directionMatched: r.directionMatched != null ? Boolean(r.directionMatched) : null,
      status: r.actualReturn != null ? 'CONFIRMED' : 'MISSING',
      isPerfect: r.toleranceStatus?.includes('KUSURSUZ') ?? false,
      isAcceptable: r.toleranceStatus?.includes('TOLERANS') ?? false,
      snapshotTransitionDay: Boolean(r.snapshotTransitionDay),
      transitionRemark: r.transitionRemark ?? undefined,
    })),
  };
}

export async function fetchBacktestReport(
  fundCode: string,
  startDate?: string,
  endDate?: string
): Promise<BacktestReport | null> {
  const code = fundCode.trim().toUpperCase();
  if (!code) return null;

  try {
    let url = `${API_BASE_URL}/funds/${code}/backtest`;
    const params = new URLSearchParams();
    if (startDate) params.append('startDate', startDate);
    if (endDate) params.append('endDate', endDate);
    if (params.toString()) url += `?${params.toString()}`;

    const res = await fetch(url, { cache: 'no-store' });
    if (!res.ok) throw new Error(`HTTP ${res.status}: Backtest raporu alınamadı`);
    const raw: RawBacktestReport = await res.json();

    if (!raw || (!raw.dailyRecords && !raw.dailyComparisons) || (raw.dailyRecords && raw.dailyRecords.length === 0)) {
      return null;
    }

    return mapRawBacktestReport(raw, code);
  } catch (error) {
    console.warn(`[API] '${code}' backtest raporu alınamadı:`, error);
    return null;
  }
}

export async function triggerBacktestRun(
  fundCode: string,
  startDate?: string,
  endDate?: string,
  force: boolean = true
): Promise<BacktestReport | null> {
  const code = fundCode.trim().toUpperCase();
  if (!code) {
    throw new Error('Simülasyon için geçerli bir fon seçilmelidir.');
  }

  const body: { startDate?: string; endDate?: string } = {};
  if (startDate) body.startDate = startDate;
  if (endDate) body.endDate = endDate;

  const res = await fetch(`${API_BASE_URL}/admin/backtest/${code}/run?force=${force}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
  if (!res.ok) {
    throw new Error(await extractApiErrorMessage(res, `HTTP ${res.status}: Backtest çalıştırılamadı`));
  }
  const raw: RawBacktestReport = await res.json();
  return mapRawBacktestReport(raw, code);
}

export async function triggerRunAllBacktests(force: boolean = true): Promise<BatchBacktestResult> {
  const res = await fetch(`${API_BASE_URL}/admin/backtest/run-all?force=${force}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
  });
  if (!res.ok) {
    throw new Error(await extractApiErrorMessage(res, `HTTP ${res.status}: Toplu backtest simülasyonu çalıştırılamadı`));
  }
  return await res.json();
}

export async function triggerAutoDiscovery(
  fundCode: string
): Promise<UploadReportResponse> {
  const res = await fetch(
    `${API_BASE_URL}/admin/funds/${fundCode.trim().toUpperCase()}/discover-report`,
    {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
    }
  );
  if (!res.ok) {
    throw new Error(await extractApiErrorMessage(res, 'KAP otomatik keşfi başarısız oldu.'));
  }
  clearCachedLiveEstimates();
  return await res.json();
}

export async function fetchPendingAliases(): Promise<PendingAlias[]> {
  try {
    const res = await fetch(`${API_BASE_URL}/admin/aliases/pending`, {
      cache: 'no-store',
    });
    if (!res.ok) return [];
    const raw: RawPendingAlias[] = await res.json();
    return (Array.isArray(raw) ? raw : []).map((item) => ({
      id: item.id,
      rawName: item.rawName,
      mappedTicker: item.mappedTicker ?? item.matchedTicker ?? null,
      mappedTitle: item.mappedTitle ?? item.matchedTitle ?? null,
      confidence: item.confidence ?? item.matchConfidence ?? null,
      createdAt: item.createdAt || '',
    }));
  } catch (error) {
    console.warn('[API] Pending alias listesi alınamadı:', error);
    return [];
  }
}

export async function approveAlias(id: number): Promise<string> {
  const res = await fetch(`${API_BASE_URL}/admin/aliases/${id}/approve`, {
    method: 'POST',
  });
  if (!res.ok) {
    throw new Error(await extractApiErrorMessage(res, 'Alias onaylanamadı.'));
  }
  return await res.text();
}

export async function uploadPdfReport(
  fundCode: string,
  file: File
): Promise<UploadReportResponse> {
  const formData = new FormData();
  formData.append('file', file);

  const res = await fetch(
    `${API_BASE_URL}/admin/funds/${fundCode.trim().toUpperCase()}/upload-report`,
    {
      method: 'POST',
      body: formData,
    }
  );
  if (!res.ok) {
    throw new Error(await extractApiErrorMessage(res, 'PDF yükleme başarısız oldu.'));
  }
  clearCachedLiveEstimates();
  return await res.json();
}

export interface CreateFundResult extends Fund {
  reportDiscovered?: boolean;
  message?: string;
}

export async function createFund(data: {
  code: string;
  title?: string;
  manager?: string;
  annualFeeRatio: number;
  displayOrder?: number;
  autoDiscover?: boolean;
}): Promise<CreateFundResult> {
  const res = await fetch(`${API_BASE_URL}/admin/funds`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      ...data,
      autoDiscover: data.autoDiscover !== undefined ? data.autoDiscover : true,
    }),
  });
  if (!res.ok) {
    throw new Error(await extractApiErrorMessage(res, 'Fon oluşturulamadı.'));
  }
  clearCachedLiveEstimates();
  return await res.json();
}

export async function fetchFundReportHistory(fundCode: string): Promise<FundReportHistory> {
  const cleanCode = fundCode.trim().toUpperCase();
  const res = await fetch(`${API_BASE_URL}/admin/funds/${cleanCode}/reports`, {
    cache: 'no-store',
  });
  if (!res.ok) {
    throw new Error(await extractApiErrorMessage(res, `Rapor geçmişi alınamadı: HTTP ${res.status}`));
  }
  return await res.json();
}

export async function loadDiskReportFile(
  fundCode: string,
  fileName: string
): Promise<UploadReportResponse> {
  const cleanCode = fundCode.trim().toUpperCase();
  const res = await fetch(
    `${API_BASE_URL}/admin/funds/${cleanCode}/load-disk-file?fileName=${encodeURIComponent(fileName)}`,
    {
      method: 'POST',
    }
  );
  if (!res.ok) {
    throw new Error(await extractApiErrorMessage(res, 'Disk dosyası yüklenemedi.'));
  }
  clearCachedLiveEstimates();
  return await res.json();
}

/** Veritabanına yazmadan KAP raporunu dry-run önizler. */
export async function previewKapReport(fundCode: string): Promise<PdfPreviewResponse> {
  const cleanCode = fundCode.trim().toUpperCase();
  const res = await fetch(`${API_BASE_URL}/admin/funds/${cleanCode}/preview-kap`, {
    method: 'POST',
  });
  if (!res.ok) {
    throw new Error(await extractApiErrorMessage(res, 'KAP raporu önizlenemedi.'));
  }
  return await res.json();
}

/** Veritabanına yazmadan yerel PDF raporunu dry-run önizler. */
export async function previewPdfReport(fundCode: string, file: File): Promise<PdfPreviewResponse> {
  const cleanCode = fundCode.trim().toUpperCase();
  const formData = new FormData();
  formData.append('file', file);

  const res = await fetch(`${API_BASE_URL}/admin/funds/${cleanCode}/preview-pdf`, {
    method: 'POST',
    body: formData,
  });
  if (!res.ok) {
    throw new Error(await extractApiErrorMessage(res, 'PDF raporu önizlenemedi.'));
  }
  return await res.json();
}

export async function sniffTefasProfile(
  fundCode: string,
  signal?: AbortSignal
): Promise<{
  fundCode: string;
  title: string;
  manager: string;
  category: string;
  latestPrice: number | null;
  annualFeeRatio: number | null;
  foundInTefas: boolean;
}> {
  const clean = fundCode.trim().toUpperCase();
  const res = await fetch(`${API_BASE_URL}/admin/funds/lookup/${clean}`, {
    cache: 'no-store',
    signal,
  });
  if (!res.ok) {
    throw new Error(await extractApiErrorMessage(res, 'TEFAS künyesi alınamadı.'));
  }
  const raw = await res.json();
  return {
    fundCode: raw.fundCode ?? clean,
    title: raw.title ?? '',
    manager: raw.manager ?? '',
    category: raw.category ?? '',
    latestPrice: raw.latestPrice != null ? Number(raw.latestPrice) : null,
    annualFeeRatio: raw.defaultFeeRatio != null ? Number(raw.defaultFeeRatio) : (raw.annualFeeRatio != null ? Number(raw.annualFeeRatio) : null),
    foundInTefas: Boolean(raw.found ?? raw.foundInTefas ?? false),
  };
}

export async function fetchAdminFunds(includeDeleted: boolean = true): Promise<Fund[]> {
  const res = await fetch(`${API_BASE_URL}/admin/funds?includeDeleted=${includeDeleted}`, {
    cache: 'no-store',
  });
  if (!res.ok) {
    throw new Error(await extractApiErrorMessage(res, 'Admin fon listesi alınamadı.'));
  }
  return await res.json();
}

export async function deleteFund(
  fundCode: string,
  mode: 'soft' | 'hard'
): Promise<DeleteFundResponse> {
  const cleanCode = fundCode.trim().toUpperCase();
  const res = await fetch(`${API_BASE_URL}/admin/funds/${cleanCode}?mode=${mode}`, {
    method: 'DELETE',
  });
  if (!res.ok) {
    throw new Error(await extractApiErrorMessage(res, 'Fon silme/arşivleme işlemi başarısız oldu.'));
  }
  clearCachedLiveEstimates();
  return await res.json();
}

export async function restoreFund(fundCode: string): Promise<RestoreFundResponse> {
  const cleanCode = fundCode.trim().toUpperCase();
  const res = await fetch(`${API_BASE_URL}/admin/funds/${cleanCode}/restore`, {
    method: 'POST',
  });
  if (!res.ok) {
    throw new Error(await extractApiErrorMessage(res, 'Fon geri yükleme başarısız oldu.'));
  }
  clearCachedLiveEstimates();
  return await res.json();
}

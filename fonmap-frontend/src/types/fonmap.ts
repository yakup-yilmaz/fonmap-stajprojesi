/** FONMAP backend REST API DTO'ları ile uyumlu TypeScript veri sözleşmeleri. */

export type ConfidenceLevel = 'HIGH' | 'MEDIUM' | 'LOW';

export type AssetClass =
  | 'EQUITY'
  | 'VIOP'
  | 'FX'
  | 'COMMODITY'
  | 'BOND'
  | 'DEPOSIT'
  | 'FUND';

export interface Fund {
  id: string;
  code: string;
  title: string;
  manager: string;
  annualFeeRatio: number;
  isActive: boolean;
  displayOrder: number;
  latestSnapshotDate?: string;
  latestStockRatio?: number;
  latestTotalNetAssetValue?: number;
  reportDate?: string;
  reportDownloadedAt?: string;
  reportSource?: string;
  reportSha256?: string;
  reportStatus?: string; // PARSED, DOWNLOADED, FAILED
  deletedAt?: string | null;
  deletedBy?: string | null;
  createdAt?: string;
  updatedAt?: string;
}

export interface DeleteFundResponse {
  success: boolean;
  fundCode: string;
  mode: 'soft' | 'hard';
  deletedAt?: string | null;
  message: string;
}

export interface RestoreFundResponse {
  success: boolean;
  fundCode: string;
  message: string;
}

export interface EstimateDetail {
  instrumentTicker: string;
  instrumentTitle: string;
  assetClass: AssetClass;
  effectiveWeight: number; // Örn: 0.1735 (%17.35)
  assetReturn: number; // Örn: 0.0200 (%2.00)
  weightedContribution: number; // Örn: 0.00347 (%0.35)
  isShort?: boolean;
}

export interface EstimateResult {
  fundCode: string;
  fundTitle: string;
  manager: string;
  estimatedReturn: number; // Örn: 0.0161 (%1.61)
  coverageRatio: number; // Örn: 0.9850 (%98.50)
  confidenceLevel: ConfidenceLevel;
  calculatedAt: string;
  snapshotDate?: string | null;
  totalNetAssetValue?: number | null;
  stockRatio?: number | null;
  viopCashRatio?: number | null;
  currentPrice?: number | null;
  estimatedPrice?: number | null;
  details?: EstimateDetail[];
}

export interface DailyBacktestRow {
  date: string;
  previousTefasPrice?: number | null;
  actualTefasPrice?: number | null;
  estimatedTefasPrice?: number | null;
  predictedReturn: number;
  actualReturn: number | null;
  errorDiff: number | null;
  absoluteError: number | null;
  directionMatched: boolean | null;
  isPerfect?: boolean;
  isAcceptable?: boolean;
  status?: string;
  snapshotTransitionDay?: boolean;
  transitionRemark?: string;
}

export interface RollingWindowSummary {
  windowLabel: string;
  daysCount: number;
  meanAbsoluteError: number;
  rootMeanSquaredError: number;
  directionalAccuracy: number;
  successRate: number;
}

export interface BacktestReport {
  status?: 'SUCCESS' | 'INSUFFICIENT_HISTORY' | 'NO_DATA';
  message?: string | null;
  minDaysRequired?: number;
  availableSnapshotCount?: number;
  earliestTestableDate?: string | null;
  latestTestableDate?: string | null;
  snapshotTransitionLogs?: string[];
  chainStatus?: 'VALID' | 'MISSING_LATEST_SNAPSHOT' | 'INTERMEDIATE_GAP_DETECTED';
  requiresNewerSnapshot?: boolean;
  integrityWarningMessage?: string | null;
  safeSimulationEndDate?: string | null;
  oneWeekSummary?: RollingWindowSummary | null;
  oneMonthSummary?: RollingWindowSummary | null;
  twoMonthsSummary?: RollingWindowSummary | null;

  fundCode: string;
  fundTitle: string;
  category: string;
  startDate: string;
  endDate: string;
  totalDays: number;
  certifiedDaysCount?: number;
  missingDaysCount?: number;
  mae: number;
  rmse: number;
  directionalAccuracy: number;
  overallSuccessRate?: number;
  perfectDaysCount?: number;
  acceptableDaysCount?: number;
  anomalyDaysCount?: number;
  dailyComparisons: DailyBacktestRow[];
}

export interface PendingAlias {
  id: number;
  rawName: string;
  mappedTicker: string | null;
  mappedTitle: string | null;
  confidence: number | null;
  createdAt: string;
}

export interface UploadReportResponse {
  snapshotId: string;
  fundCode: string;
  snapshotDate: string;
  totalNetAssetValue: number;
  stockRatio: number;
  viopCashRatio: number;
  isSuspicious: boolean;
  message: string;
  alreadyImported?: boolean;
}

export interface FundReportItem {
  snapshotId: string;
  reportId?: string;
  fileName: string;
  reportDate: string;
  downloadedAt?: string;
  source?: string;
  sha256Hash?: string;
  totalNetAssetValue: number;
  stockRatio: number;
  viopCashRatio: number;
  status: string;
  isActive: boolean;
}

export interface DiskReportFile {
  fileName: string;
  sizeInBytes: number;
  sizeInKb: number;
  modifiedDate: string;
  isCurrentlyLoaded: boolean;
}

export interface FundReportHistory {
  fundCode: string;
  fundTitle: string;
  activeReport: FundReportItem | null;
  previousReports: FundReportItem[];
  availableDiskFiles: DiskReportFile[];
}

export interface ParsedHoldingPreview {
  symbol?: string;
  ticker?: string;
  name?: string;
  securityName?: string;
  weight?: number;
  weightPercentage?: number;
  assetClass?: AssetClass;
  isShort?: boolean;
  nominalShares?: number;
  nominalAmount?: number;
  marketValue?: number;
  totalValue?: number;
}

export interface PdfPreviewResponse {
  fundCode: string;
  fundTitle?: string;
  reportDate: string | null;
  parserUsed?: string;
  detectedParserStrategy?: string;
  totalHoldingsCount?: number;
  totalItemsCount?: number;
  sanityCheckPassed: boolean;
  sanityCheckMessage?: string;
  totalWeight?: number;
  totalPortfolioWeight?: number;
  stockRatioDeclared?: number;
  viopCashRatioDeclared?: number;
  equityWeight?: number;
  viopWeight?: number;
  depositRepoWeight?: number;
  bondWeight?: number;
  otherWeight?: number;
  cashCollateralRatio?: number;
  assetBreakdown?: {
    equity?: { count: number; weightPercentage: number; description?: string };
    viop?: { count: number; weightPercentage: number; description?: string };
    depositAndRepo?: { count: number; weightPercentage: number; description?: string };
    bond?: { count: number; weightPercentage: number; description?: string };
    other?: { count: number; weightPercentage: number; description?: string };
  };
  holdings: ParsedHoldingPreview[];
}

export interface FundBacktestSummary {
  fundCode: string;
  fundTitle: string;
  status: string;
  totalDaysTested: number;
  meanAbsoluteError?: number;
  successRate?: number;
  chainStatus?: string;
  errorMessage?: string;
}

export interface BatchBacktestResult {
  totalFunds: number;
  successfulFunds: number;
  failedFunds: number;
  executionTimeMs: number;
  results: FundBacktestSummary[];
}

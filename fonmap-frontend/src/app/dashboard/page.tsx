'use client';

import React, { useState, useEffect, useCallback, useRef } from 'react';
import Link from 'next/link';
import {
  Search,
  RefreshCw,
  ShieldCheck,
  Clock,
  Lock,
  Sparkles,
} from 'lucide-react';
import FundCard from '@/components/FundCard';
import FundQuickModal from '@/components/FundQuickModal';
import { fetchLatestEstimates, isMarketOpen } from '@/lib/api';
import { EstimateResult } from '@/types/fonmap';

interface RefreshFeedbackState {
  message: string;
  isError: boolean;
}

function formatIstanbulTime(date: Date = new Date()): string {
  return date.toLocaleTimeString('tr-TR', {
    timeZone: 'Europe/Istanbul',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  });
}

export default function DashboardPage() {
  const [estimates, setEstimates] = useState<EstimateResult[]>([]);
  const [loading, setLoading] = useState<boolean>(true);
  const [loadError, setLoadError] = useState<boolean>(false);
  const [selectedFund, setSelectedFund] = useState<EstimateResult | null>(null);
  const [searchQuery, setSearchQuery] = useState<string>('');
  const [selectedCategory, setSelectedCategory] = useState<string>('ALL');

  // SSR hydration-safe nötr başlangıç değerleri
  const [countdown, setCountdown] = useState<number>(60);
  const [lastUpdated, setLastUpdated] = useState<string>('--:--:--');
  const [refreshFeedback, setRefreshFeedback] = useState<RefreshFeedbackState | null>(null);
  const [isMarketActive, setIsMarketActive] = useState<boolean>(false);

  const isMountedRef = useRef<boolean>(true);
  const isLoadingRef = useRef<boolean>(false);
  const countdownRef = useRef<number>(60);
  const feedbackTimeoutRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  const clearFeedbackTimer = useCallback(() => {
    if (feedbackTimeoutRef.current) {
      clearTimeout(feedbackTimeoutRef.current);
      feedbackTimeoutRef.current = null;
    }
  }, []);

  const scheduleFeedbackClear = useCallback(
    (delayMs: number) => {
      clearFeedbackTimer();
      feedbackTimeoutRef.current = setTimeout(() => {
        if (isMountedRef.current) {
          setRefreshFeedback(null);
        }
        feedbackTimeoutRef.current = null;
      }, delayMs);
    },
    [clearFeedbackTimer]
  );

  const loadData = useCallback(
    async (force: boolean = false) => {
      isLoadingRef.current = true;
      clearFeedbackTimer();
      try {
        setLoading(true);
        if (force) {
          setRefreshFeedback({
            message: 'Piyasa verileri sorgulanıyor...',
            isError: false,
          });
        }
        const data = await fetchLatestEstimates(force);
        if (!isMountedRef.current) return;

        setLoadError(false);
        setEstimates(Array.isArray(data) ? data : []);

        // Yalnızca başarılı ağ yanıtında güncelleme zaman damgası TSİ ile tazelenir
        const nowStr = formatIstanbulTime();
        setLastUpdated(nowStr);
        if (force) {
          setRefreshFeedback({
            message: `✓ Güncellendi (${nowStr})`,
            isError: false,
          });
          scheduleFeedbackClear(3000);
        } else {
          setRefreshFeedback(null);
        }
      } catch (err) {
        console.warn('Veri yüklenemedi:', err);
        if (!isMountedRef.current) return;
        // Hata durumunda lastUpdated güncellenmez; veri bayatlığı kullanıcıdan gizlenmez
        setLoadError(true);
        setRefreshFeedback({
          message: '⚠️ Veri sunucudan alınamadı, canlı akış kesildi',
          isError: true,
        });
        if (force) {
          scheduleFeedbackClear(5000);
        }
      } finally {
        isLoadingRef.current = false;
        countdownRef.current = 60;
        if (isMountedRef.current) {
          setLoading(false);
          setCountdown(60);
        }
      }
    },
    [clearFeedbackTimer, scheduleFeedbackClear]
  );

  // Yaşam döngüsü temizliği (StrictMode uyumlu)
  useEffect(() => {
    isMountedRef.current = true;
    return () => {
      isMountedRef.current = false;
      clearFeedbackTimer();
    };
  }, [clearFeedbackTimer]);

  // İlk yüklemeyi StrictMode ve React 19 effect kuralıyla uyumlu zamanla
  useEffect(() => {
    const initFetch = setTimeout(() => {
      void loadData();
    }, 0);
    return () => clearTimeout(initFetch);
  }, [loadData]);

  // Seans açıkken (09:55-18:10 TSİ) 60 saniyede bir yeniler; kapandığında durur
  useEffect(() => {
    const syncMarketStatus = () => {
      setIsMarketActive(isMarketOpen());
    };
    const initMarketTimer = setTimeout(syncMarketStatus, 0);

    const interval = setInterval(() => {
      const openNow = isMarketOpen();
      setIsMarketActive(openNow);

      if (openNow && !isLoadingRef.current) {
        if (countdownRef.current <= 1) {
          countdownRef.current = 60;
          setCountdown(60);
          void loadData();
        } else {
          countdownRef.current -= 1;
          setCountdown(countdownRef.current);
        }
      }
    }, 1000);

    return () => {
      clearTimeout(initMarketTimer);
      clearInterval(interval);
    };
  }, [loadData]);

  const isEquity = (f: EstimateResult) =>
    f.fundCode === 'THF' ||
    f.fundCode === 'KHA' ||
    f.fundCode === 'TI2' ||
    f.fundCode === 'KH1' ||
    (f.fundTitle || '').toLowerCase().includes('hisse');

  const isTech = (f: EstimateResult) =>
    f.fundCode === 'TTE' ||
    f.fundCode === 'ICZ' ||
    (f.fundTitle || '').toLowerCase().includes('teknoloji');

  const filteredEstimates = estimates.filter((fund) => {
    const query = searchQuery.toLowerCase();
    const matchesSearch =
      fund.fundCode.toLowerCase().includes(query) ||
      (fund.fundTitle || '').toLowerCase().includes(query) ||
      (fund.manager || '').toLowerCase().includes(query);

    if (!matchesSearch) return false;

    if (selectedCategory === 'EQUITY') {
      return isEquity(fund);
    }
    if (selectedCategory === 'TECH') {
      return isTech(fund);
    }
    if (selectedCategory === 'FREE') {
      return !isEquity(fund) && !isTech(fund);
    }

    return true;
  });

  const totalCount = estimates.length;
  const equityCount = estimates.filter(isEquity).length;
  const techCount = estimates.filter(isTech).length;
  const freeCount = estimates.filter((f) => !isEquity(f) && !isTech(f)).length;

  return (
    <div className="mx-auto max-w-7xl px-4 py-8 sm:px-6 lg:px-8">
      <div className="flex flex-col md:flex-row md:items-center justify-between gap-4 mb-8">
        <div>
          <div className="flex items-center gap-2 mb-1.5">
            <span className="flex h-2.5 w-2.5 rounded-full bg-emerald-500 animate-ping" />
            <span className="text-xs font-bold uppercase tracking-wider text-emerald-400">
              Canlı Seans Masası (Canlı BIST Takibi)
            </span>
          </div>
          <h1 className="text-2xl sm:text-3xl font-black text-white tracking-tight">
            Yatırım Fonları Gün İçi İzleme Izgarası
          </h1>
          <p className="text-xs text-slate-400 mt-1">
            Resmi KAP dağılımları ve seans içi anlık hisse hareketleriyle üretilen
            canlı tahminler
          </p>
        </div>

        <div className="flex items-center gap-3 self-start md:self-auto">
          <div className="flex items-center gap-2.5 rounded-xl border border-slate-700/80 bg-slate-900/90 px-4 py-2.5 shadow-lg backdrop-blur-md">
            <div className="relative flex h-8 w-8 items-center justify-center">
              {isMarketActive ? (
                <Clock className="h-5 w-5 text-emerald-400" />
              ) : (
                <Lock className="h-5 w-5 text-amber-400" />
              )}
            </div>
            <div>
              <div className="flex items-center gap-1.5">
                {isMarketActive ? (
                  <>
                    <span className="h-2 w-2 rounded-full bg-emerald-400 animate-pulse" />
                    <span className="text-[10px] font-semibold uppercase tracking-wider text-slate-300">
                      Otonom Yenileme
                    </span>
                    <span className="font-mono text-xs font-extrabold text-emerald-400">
                      {countdown}s
                    </span>
                  </>
                ) : (
                  <>
                    <span className="h-2 w-2 rounded-full bg-amber-400" />
                    <span className="text-[10px] font-semibold uppercase tracking-wider text-amber-400">
                      Seans Kapalı (TSİ)
                    </span>
                    <span className="font-mono text-[10px] text-slate-400">
                      (Donduruldu)
                    </span>
                  </>
                )}
              </div>
              <div className="flex items-center gap-2">
                <p className="font-mono text-[10px] text-slate-400">
                  {isMarketActive
                    ? `Son Güncelleme: ${lastUpdated}`
                    : `18:10 Seans Kapanışı • Son Veri: ${lastUpdated}`}
                </p>
                {refreshFeedback && (
                  <span
                    className={`font-mono text-[10px] font-semibold px-1.5 py-0.5 rounded border ${
                      refreshFeedback.isError
                        ? 'border-rose-500/30 bg-rose-500/10 text-rose-300'
                        : 'border-emerald-500/20 bg-emerald-500/10 text-emerald-400'
                    }`}
                  >
                    {refreshFeedback.message}
                  </span>
                )}
              </div>
            </div>

            <button
              onClick={() => loadData(true)}
              disabled={loading}
              title={isMarketActive ? 'Şimdi Yenile (Piyasayı Canlı Sorgula)' : 'Kapanış Verilerini Yeniden Doğrula'}
              className="ml-2 flex items-center gap-1.5 rounded-lg border border-slate-700/80 bg-slate-800/90 px-2.5 py-1.5 text-xs font-semibold text-slate-200 hover:bg-slate-700 hover:text-white transition-all active:scale-95 disabled:opacity-50"
            >
              <RefreshCw className={`h-3.5 w-3.5 ${loading ? 'animate-spin text-emerald-400' : 'text-slate-400'}`} />
              <span className="hidden sm:inline">Şimdi Yenile</span>
            </button>
          </div>
        </div>
      </div>

      <div className="mb-8 flex flex-col sm:flex-row items-center justify-between gap-4 rounded-2xl border border-slate-800 bg-slate-900/40 p-3 backdrop-blur-md">
        <div className="relative w-full sm:w-80">
          <Search className="absolute left-3.5 top-2.5 h-4 w-4 text-slate-400" />
          <input
            type="text"
            placeholder="Fon kodu veya unvan ara (Örn: TTE, KHA, ICZ)..."
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            className="w-full rounded-xl border border-slate-700 bg-slate-950 py-2 pl-9 pr-3 text-xs text-white placeholder-slate-500 focus:border-emerald-500 focus:outline-none"
          />
        </div>

        <div className="flex items-center gap-1.5 w-full sm:w-auto overflow-x-auto pb-1 sm:pb-0">
          <button
            onClick={() => setSelectedCategory('ALL')}
            className={`rounded-xl px-3.5 py-1.5 text-xs font-semibold transition-all shrink-0 ${selectedCategory === 'ALL'
                ? 'bg-emerald-500 text-slate-950 shadow-md shadow-emerald-500/20'
                : 'text-slate-400 hover:bg-slate-800 hover:text-white'
              }`}
          >
            Tüm Fonlar ({totalCount})
          </button>
          <button
            onClick={() => setSelectedCategory('EQUITY')}
            className={`rounded-xl px-3.5 py-1.5 text-xs font-semibold transition-all shrink-0 ${selectedCategory === 'EQUITY'
                ? 'bg-emerald-500 text-slate-950 shadow-md shadow-emerald-500/20'
                : 'text-slate-400 hover:bg-slate-800 hover:text-white'
              }`}
          >
            Hisse Senedi Yoğun ({equityCount})
          </button>
          <button
            onClick={() => setSelectedCategory('TECH')}
            className={`rounded-xl px-3.5 py-1.5 text-xs font-semibold transition-all shrink-0 ${selectedCategory === 'TECH'
                ? 'bg-emerald-500 text-slate-950 shadow-md shadow-emerald-500/20'
                : 'text-slate-400 hover:bg-slate-800 hover:text-white'
              }`}
          >
            BIST Teknoloji ({techCount})
          </button>
          <button
            onClick={() => setSelectedCategory('FREE')}
            className={`rounded-xl px-3.5 py-1.5 text-xs font-semibold transition-all shrink-0 ${selectedCategory === 'FREE'
                ? 'bg-emerald-500 text-slate-950 shadow-md shadow-emerald-500/20'
                : 'text-slate-400 hover:bg-slate-800 hover:text-white'
              }`}
          >
            Serbest & Algoritmik ({freeCount})
          </button>
        </div>
      </div>

      {loadError && estimates.length > 0 && (
        <div className="mb-6 flex flex-col sm:flex-row sm:items-center justify-between gap-3 rounded-xl border border-rose-500/30 bg-rose-500/10 px-4 py-3 text-xs text-rose-300">
          <span>
            ⚠️ Sunucu ile canlı bağlantı kurulamadı. Ekrandaki veriler son başarılı güncellemeye ({lastUpdated}) aittir.
          </span>
          <button
            onClick={() => loadData(true)}
            disabled={loading}
            className="self-start sm:self-auto shrink-0 rounded-lg border border-rose-500/40 bg-rose-500/15 px-3 py-1 font-semibold text-rose-200 hover:bg-rose-500/25 transition-colors disabled:opacity-50"
          >
            Tekrar Dene
          </button>
        </div>
      )}

      {loading && estimates.length === 0 ? (
        <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-6">
          {[1, 2, 3, 4, 5, 6].map((i) => (
            <div
              key={i}
              className="rounded-2xl border border-slate-800 bg-slate-900/60 p-5 shadow-lg backdrop-blur-md animate-pulse space-y-4"
            >
              <div className="flex items-start justify-between">
                <div className="flex items-center gap-3">
                  <div className="h-10 w-10 rounded-xl bg-slate-800" />
                  <div className="space-y-1.5">
                    <div className="h-4 w-32 rounded bg-slate-800" />
                    <div className="h-3 w-20 rounded bg-slate-800/60" />
                  </div>
                </div>
                <div className="h-5 w-24 rounded-full bg-slate-800" />
              </div>

              <div className="rounded-xl border border-slate-800 bg-slate-950/60 p-4 flex justify-between items-center">
                <div className="space-y-1.5">
                  <div className="h-3 w-16 rounded bg-slate-800" />
                  <div className="h-6 w-24 rounded bg-slate-800" />
                </div>
                <div className="space-y-1.5 text-right">
                  <div className="h-3 w-20 rounded bg-slate-800" />
                  <div className="h-4 w-16 rounded bg-slate-800 ml-auto" />
                </div>
              </div>

              <div className="space-y-2">
                <div className="h-3 w-full rounded bg-slate-800" />
                <div className="h-2 w-full rounded-full bg-slate-800" />
              </div>
            </div>
          ))}
        </div>
      ) : filteredEstimates.length > 0 ? (
        <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-6">
          {filteredEstimates.map((estimate) => (
            <FundCard
              key={estimate.fundCode}
              estimate={estimate}
              onQuickView={(f) => setSelectedFund(f)}
            />
          ))}
        </div>
      ) : estimates.length === 0 && !loadError ? (
        <div className="rounded-2xl border border-dashed border-emerald-500/30 bg-gradient-to-b from-slate-900/60 to-slate-950/80 p-12 text-center max-w-2xl mx-auto shadow-2xl backdrop-blur-xl">
          <div className="inline-flex p-4 rounded-2xl bg-emerald-500/10 border border-emerald-500/20 text-emerald-400 mb-4 shadow-lg shadow-emerald-500/10">
            <Sparkles className="h-8 w-8" />
          </div>
          <h3 className="text-xl font-bold text-white mb-2">
            FONMAP Canlı Takip Masasına Hoş Geldiniz
          </h3>
          <p className="text-sm text-slate-300 leading-relaxed mb-6">
            Sistem tamamen dinamik olup harici yapay/mock veri içermez. Yönetim Portalı
            üzerinden TEFAS ve KAP&apos;tan dilediğiniz fonun portföy dağılım raporunu anında
            canlı olarak sisteme bağlayabilirsiniz.
          </p>
          <div className="mb-6">
            <Link
              href="/admin"
              className="inline-flex items-center gap-2 rounded-xl bg-gradient-to-r from-emerald-500 to-teal-600 px-5 py-2.5 text-xs font-bold text-slate-950 shadow-lg shadow-emerald-500/20 transition-all hover:from-emerald-400 hover:to-teal-500"
            >
              <ShieldCheck className="h-4 w-4" />
              <span>Yönetim Portalından Fon Ekle</span>
            </Link>
          </div>
          <div className="flex flex-wrap items-center justify-center gap-2">
            <span className="text-xs text-slate-400 font-medium">Hemen ekleyebileceğiniz popüler fonlar:</span>
            <span className="px-2.5 py-1 rounded-lg bg-slate-800 border border-slate-700 text-xs font-mono text-emerald-300">TTE</span>
            <span className="px-2.5 py-1 rounded-lg bg-slate-800 border border-slate-700 text-xs font-mono text-teal-300">BDY</span>
            <span className="px-2.5 py-1 rounded-lg bg-slate-800 border border-slate-700 text-xs font-mono text-indigo-300">TI2</span>
            <span className="px-2.5 py-1 rounded-lg bg-slate-800 border border-slate-700 text-xs font-mono text-purple-300">ICZ</span>
          </div>
        </div>
      ) : loadError && estimates.length === 0 ? (
        <div className="rounded-2xl border border-rose-500/30 bg-rose-500/10 p-12 text-center text-rose-300">
          <p className="text-sm font-semibold">
            Sunucuya ulaşılamadı. Canlı fon tahminleri şu anda alınamıyor.
          </p>
          <p className="text-xs text-rose-300/80 mt-1">
            Bağlantınızı kontrol edip yeniden sorgulamayı deneyebilirsiniz.
          </p>
          <button
            onClick={() => loadData(true)}
            disabled={loading}
            className="mt-4 rounded-xl border border-rose-500/40 bg-rose-500/20 px-4 py-2 text-xs font-semibold text-rose-100 hover:bg-rose-500/30 transition-colors disabled:opacity-50"
          >
            Tekrar Dene
          </button>
        </div>
      ) : (
        <div className="rounded-2xl border border-slate-800 bg-slate-900/30 p-12 text-center">
          <p className="text-sm font-semibold text-slate-300">
            Aramanıza uygun fon bulunamadı.
          </p>
          <p className="text-xs text-slate-500 mt-1">
            Lütfen arama teriminizi değiştirin veya filtreyi sıfırlayın.
          </p>
          <button
            onClick={() => {
              setSearchQuery('');
              setSelectedCategory('ALL');
            }}
            className="mt-4 rounded-xl bg-slate-800 px-4 py-2 text-xs font-semibold text-white hover:bg-slate-700"
          >
            Filtreleri Temizle
          </button>
        </div>
      )}

      <FundQuickModal
        estimate={selectedFund}
        onClose={() => setSelectedFund(null)}
      />
    </div>
  );
}

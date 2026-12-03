'use client';

import React, { useState } from 'react';
import { X, Archive, Trash2, AlertTriangle, Loader2 } from 'lucide-react';
import { Fund } from '@/types/fonmap';

interface DeleteFundModalProps {
  isOpen: boolean;
  fund: Fund | null;
  initialMode?: 'soft' | 'hard';
  onClose: () => void;
  onConfirm: (fundCode: string, mode: 'soft' | 'hard') => Promise<void>;
  isDeleting: boolean;
  error?: string | null;
}

export default function DeleteFundModal(props: DeleteFundModalProps) {
  if (!props.isOpen || !props.fund) return null;
  return (
    <DeleteFundModalContent
      key={`${props.fund.code}-${props.initialMode ?? 'soft'}`}
      fund={props.fund}
      initialMode={props.initialMode ?? 'soft'}
      onClose={props.onClose}
      onConfirm={props.onConfirm}
      isDeleting={props.isDeleting}
      error={props.error}
    />
  );
}

function DeleteFundModalContent({
  fund,
  initialMode,
  onClose,
  onConfirm,
  isDeleting,
  error,
}: {
  fund: Fund;
  initialMode: 'soft' | 'hard';
  onClose: () => void;
  onConfirm: (fundCode: string, mode: 'soft' | 'hard') => Promise<void>;
  isDeleting: boolean;
  error?: string | null;
}) {
  const isAlreadyArchived = Boolean(fund.deletedAt) || !fund.isActive;
  const [mode, setMode] = useState<'soft' | 'hard'>(isAlreadyArchived ? 'hard' : initialMode);
  const [confirmCode, setConfirmCode] = useState('');

  const codeMatches = confirmCode.trim().toUpperCase() === fund.code.trim().toUpperCase();
  const canSubmit = !isDeleting && (mode === 'soft' || codeMatches);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!canSubmit) return;
    await onConfirm(fund.code, mode);
  };

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center p-4 bg-black/80 backdrop-blur-md animate-in fade-in duration-200">
      <div className="relative w-full max-w-lg rounded-2xl border border-slate-700 bg-slate-900 p-6 shadow-2xl">
        <button
          type="button"
          onClick={onClose}
          disabled={isDeleting}
          className="absolute right-4 top-4 rounded-xl p-2 text-slate-400 hover:bg-slate-800 hover:text-white transition-colors"
        >
          <X className="h-5 w-5" />
        </button>

        <div className="flex items-center gap-3 mb-5">
          <div className="flex h-11 w-11 items-center justify-center rounded-xl bg-rose-500/15 text-rose-400 border border-rose-500/30">
            {mode === 'hard' ? <Trash2 className="h-5 w-5" /> : <Archive className="h-5 w-5" />}
          </div>
          <div>
            <div className="flex items-center gap-2">
              <h2 className="text-base font-bold text-white tracking-tight">
                Fonu Arşivle veya Kalıcı Sil
              </h2>
              <span className="rounded bg-slate-800 px-2 py-0.5 text-[11px] font-bold text-emerald-400 border border-slate-700 font-mono">
                {fund.code}
              </span>
            </div>
            <p className="text-xs text-slate-400 mt-0.5 truncate max-w-sm">
              {fund.title}
            </p>
          </div>
        </div>

        <form onSubmit={handleSubmit} className="space-y-4">
          {!isAlreadyArchived && (
            <div className="grid grid-cols-1 gap-2.5">
              <button
                type="button"
                onClick={() => setMode('soft')}
                className={`text-left rounded-xl border p-3.5 transition-all ${
                  mode === 'soft'
                    ? 'border-amber-500/60 bg-amber-500/10'
                    : 'border-slate-800 bg-slate-950/60 hover:border-slate-700'
                }`}
              >
                <div className="flex items-center justify-between">
                  <span className="flex items-center gap-2 text-xs font-bold text-amber-300">
                    <Archive className="h-4 w-4" />
                    Arşivle (Soft Delete)
                  </span>
                  <span className="rounded bg-amber-500/15 px-2 py-0.5 text-[10px] font-semibold text-amber-300 border border-amber-500/20">
                    Geri Alınabilir
                  </span>
                </div>
                <p className="mt-1.5 text-[11px] text-slate-400 leading-relaxed">
                  Fonu anlık tahmin panelinden (vitrin) ve otomatik KAP taramalarından çıkarır. Geçmiş raporlar ve mutabakat verileri korunur; istediğiniz zaman Arşivlenen Fonlar bölümünden geri yükleyebilirsiniz.
                </p>
              </button>

              <button
                type="button"
                onClick={() => setMode('hard')}
                className={`text-left rounded-xl border p-3.5 transition-all ${
                  mode === 'hard'
                    ? 'border-rose-500/60 bg-rose-500/10'
                    : 'border-slate-800 bg-slate-950/60 hover:border-slate-700'
                }`}
              >
                <div className="flex items-center justify-between">
                  <span className="flex items-center gap-2 text-xs font-bold text-rose-400">
                    <Trash2 className="h-4 w-4" />
                    Kalıcı Sil (Hard Delete)
                  </span>
                  <span className="rounded bg-rose-500/15 px-2 py-0.5 text-[10px] font-semibold text-rose-300 border border-rose-500/20">
                    Geri Alınamaz
                  </span>
                </div>
                <p className="mt-1.5 text-[11px] text-slate-400 leading-relaxed">
                  Fon kaydını ve fona bağlı tüm KAP raporlarını, snapshot&apos;ları, portföy kalemlerini, günlük tahminleri ve TEFAS mutabakat geçmişini veritabanından kalıcı olarak siler.
                </p>
              </button>
            </div>
          )}

          {isAlreadyArchived && (
            <div className="rounded-xl border border-rose-500/40 bg-rose-500/10 p-3.5 text-xs text-rose-200 space-y-1">
              <div className="flex items-center gap-2 font-bold text-rose-300">
                <AlertTriangle className="h-4 w-4" />
                <span>Arşivlenmiş Fonu Kalıcı Olarak Sil</span>
              </div>
              <p className="text-[11px] text-rose-200/80">
                Bu işlem geri alınamaz. Fona ait tüm KAP raporları, portföy dağılımları ve tahmin geçmişi veritabanından tamamen temizlenecektir.
              </p>
            </div>
          )}

          {mode === 'hard' && (
            <div className="rounded-xl border border-rose-500/30 bg-slate-950 p-3.5 space-y-2">
              <label className="block text-[11px] font-semibold text-slate-300">
                Kalıcı silme işlemini onaylamak için fon kodunu yazın:{' '}
                <span className="font-mono font-bold text-rose-400">{fund.code}</span>
              </label>
              <input
                type="text"
                value={confirmCode}
                onChange={(e) => setConfirmCode(e.target.value)}
                placeholder={fund.code}
                disabled={isDeleting}
                className="w-full rounded-lg border border-slate-700 bg-slate-900 px-3 py-2 text-xs font-mono font-bold text-white uppercase focus:border-rose-500 focus:outline-none"
                autoFocus
              />
            </div>
          )}

          {error && (
            <div className="rounded-xl border border-rose-500/30 bg-rose-500/10 px-3.5 py-2.5 text-xs text-rose-300">
              {error}
            </div>
          )}

          <div className="flex items-center justify-end gap-3 pt-2 border-t border-slate-800">
            <button
              type="button"
              onClick={onClose}
              disabled={isDeleting}
              className="rounded-xl border border-slate-700 bg-slate-800 px-4 py-2 text-xs font-semibold text-slate-300 hover:bg-slate-700 transition-colors"
            >
              Vazgeç
            </button>

            <button
              type="submit"
              disabled={!canSubmit}
              className={`flex items-center gap-2 rounded-xl px-5 py-2 text-xs font-bold text-white transition-all disabled:opacity-50 ${
                mode === 'hard'
                  ? 'bg-rose-600 hover:bg-rose-500 shadow-lg shadow-rose-600/25'
                  : 'bg-amber-600 hover:bg-amber-500 shadow-lg shadow-amber-600/25'
              }`}
            >
              {isDeleting ? (
                <>
                  <Loader2 className="h-4 w-4 animate-spin" />
                  <span>İşleniyor...</span>
                </>
              ) : mode === 'hard' ? (
                <>
                  <Trash2 className="h-4 w-4" />
                  <span>Kalıcı Olarak Sil</span>
                </>
              ) : (
                <>
                  <Archive className="h-4 w-4" />
                  <span>Fonu Arşivle</span>
                </>
              )}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}

'use client';

import React, { useSyncExternalStore } from 'react';
import {
  PieChart,
  Pie,
  Cell,
  ResponsiveContainer,
  Tooltip,
  Legend,
} from 'recharts';

interface AssetAllocationItem {
  name: string;
  value: number; // Yüzde (0 - 100)
  amountTl?: number;
  color: string;
}

interface PortfolioPieChartProps {
  stockRatio?: number | null;
  viopCashRatio?: number | null;
  totalNetAssetValue?: number | null;
}

const COLORS = [
  '#10b981', // Hisse Senedi (Zümrüt Yeşili)
  '#6366f1', // VİOP Nakit Teminat (İndigo)
  '#f59e0b', // Ters Repo / Para Piyasası & Diğer (Amber)
];

function toPercentage(raw: number): number {
  if (!Number.isFinite(raw) || raw <= 0) return 0;
  // Backend 0..1 oran döner (ör. 0.85 -> %85). Güvenlik için >1 gelirse yüzde kabul edilir.
  const pct = raw <= 1 ? raw * 100 : raw;
  return Math.min(100, Math.max(0, pct));
}

export default function PortfolioPieChart({
  stockRatio,
  viopCashRatio,
  totalNetAssetValue,
}: PortfolioPieChartProps) {
  const isMounted = useSyncExternalStore(
    () => () => {},
    () => true,
    () => false
  );

  if (stockRatio == null || totalNetAssetValue == null) {
    return (
      <div className="flex h-72 items-center justify-center rounded-2xl border border-slate-800 bg-slate-900/50 text-xs text-slate-500">
        Portföy dağılım verisi henüz mevcut değil.
      </div>
    );
  }

  const stockPct = toPercentage(Number(stockRatio));
  const viopPct = toPercentage(Number(viopCashRatio ?? 0));
  const safeTnv = Number.isFinite(Number(totalNetAssetValue)) ? Number(totalNetAssetValue) : 0;

  const otherPct = Math.max(0, 100 - (stockPct + viopPct));

  const data: AssetAllocationItem[] = [];
  if (stockPct > 0.05) {
    data.push({
      name: 'BIST Hisse Senetleri',
      value: Number(stockPct.toFixed(2)),
      amountTl: (safeTnv * stockPct) / 100,
      color: COLORS[0],
    });
  }
  if (viopPct > 0.05) {
    data.push({
      name: 'Takasbank VİOP Nakit Teminatı',
      value: Number(viopPct.toFixed(2)),
      amountTl: (safeTnv * viopPct) / 100,
      color: COLORS[1],
    });
  }
  if (otherPct > 0.05) {
    data.push({
      name: 'Ters Repo & Diğer Likit',
      value: Number(otherPct.toFixed(2)),
      amountTl: (safeTnv * otherPct) / 100,
      color: COLORS[2],
    });
  }

  if (data.length === 0) {
    return (
      <div className="flex h-72 items-center justify-center rounded-2xl border border-slate-800 bg-slate-900/50 text-xs text-slate-500">
        Portföy dağılım oranı hesaplanamadı.
      </div>
    );
  }

  if (!isMounted) {
    return (
      <div className="flex h-72 items-center justify-center rounded-2xl border border-slate-800 bg-slate-900/50 text-xs text-slate-500">
        Grafik yükleniyor...
      </div>
    );
  }

  const formatCurrency = (val?: number | null) => {
    if (val == null || !Number.isFinite(val) || val === 0) return '0 ₺';
    if (val >= 1e9) return `${(val / 1e9).toFixed(2)} Milyar ₺`;
    if (val >= 1e6) return `${(val / 1e6).toFixed(2)} Milyon ₺`;
    return `${val.toLocaleString('tr-TR', { maximumFractionDigits: 0 })} ₺`;
  };

  return (
    <div className="rounded-2xl border border-slate-800 bg-slate-900/60 p-5 backdrop-blur-md">
      <div className="flex items-center justify-between mb-4">
        <div>
          <h3 className="text-sm font-bold text-white tracking-tight">
            Portföy Varlık Sınıfı Dağılımı
          </h3>
          <p className="text-xs text-slate-400">
            Resmi KAP Portföy Raporu Üst Dağılımı
          </p>
        </div>
        <div className="text-right">
          <span className="text-[10px] uppercase font-semibold text-slate-400">
            Toplam Portföy (TNV)
          </span>
          <p className="font-mono text-xs font-bold text-emerald-400">
            {formatCurrency(safeTnv)}
          </p>
        </div>
      </div>

      <div className="h-64 w-full">
        <ResponsiveContainer width="100%" height="100%">
          <PieChart>
            <Pie
              data={data}
              cx="50%"
              cy="50%"
              innerRadius={55}
              outerRadius={80}
              paddingAngle={data.length > 1 ? 4 : 0}
              dataKey="value"
            >
              {data.map((entry, index) => (
                <Cell
                  key={`cell-${index}`}
                  fill={entry.color}
                  stroke="#0f172a"
                  strokeWidth={2}
                />
              ))}
            </Pie>
            <Tooltip
              content={({ active, payload }) => {
                if (active && payload && payload.length) {
                  const item = payload[0].payload as AssetAllocationItem;
                  return (
                    <div className="rounded-xl border border-slate-700 bg-slate-950 p-3 shadow-xl">
                      <p className="font-semibold text-xs text-white">
                        {item.name}
                      </p>
                      <p className="font-mono text-sm font-bold text-emerald-400 mt-1">
                        %{item.value.toFixed(2)}
                      </p>
                      {item.amountTl != null && item.amountTl > 0 && (
                        <p className="font-mono text-[11px] text-slate-400 mt-0.5">
                          {formatCurrency(item.amountTl)}
                        </p>
                      )}
                    </div>
                  );
                }
                return null;
              }}
            />
            <Legend
              formatter={(value, entry) => {
                const itemPayload = entry?.payload as AssetAllocationItem | undefined;
                const pct = itemPayload?.value != null ? itemPayload.value.toFixed(2) : '0.00';
                return (
                  <span className="text-xs text-slate-300 font-medium ml-1">
                    {value} (%{pct})
                  </span>
                );
              }}
            />
          </PieChart>
        </ResponsiveContainer>
      </div>
    </div>
  );
}

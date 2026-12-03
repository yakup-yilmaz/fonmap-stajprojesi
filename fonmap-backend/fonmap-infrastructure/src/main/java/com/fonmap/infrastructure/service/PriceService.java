package com.fonmap.infrastructure.service;

import com.fonmap.domain.entity.Instrument;
import com.fonmap.domain.entity.PriceQuote;
import com.fonmap.domain.enums.AssetClass;
import com.fonmap.infrastructure.cache.PriceCacheService;
import com.fonmap.infrastructure.client.PriceProvider;
import com.fonmap.infrastructure.client.dto.MarketPriceDto;
import com.fonmap.infrastructure.client.exception.PriceProviderException;
import com.fonmap.infrastructure.repository.InstrumentRepository;
import com.fonmap.infrastructure.repository.PriceQuoteRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * Canlı piyasa fiyatlarını Redis önbellek, Yahoo Finance, Bigpara, TCMB ve veritabanı yedekleme
 * katmanları üzerinden orkestre ederek temin eden ve zaman serisi olarak kalıcılaştıran fiyat servisi.
 */
@Slf4j
@Service
public class PriceService {

    private static final ZoneId ISTANBUL_ZONE = ZoneId.of("Europe/Istanbul");
    public static final String SOURCE_DB_FALLBACK = "DB_FALLBACK";

    private final ResilientPriceGateway priceGateway;
    private final PriceCacheService priceCacheService;
    private final InstrumentRepository instrumentRepository;
    private final PriceQuoteRepository priceQuoteRepository;
    private final InstrumentClassificationService classificationService;
    private final Clock clock;

    @Autowired
    public PriceService(
            ResilientPriceGateway priceGateway,
            PriceCacheService priceCacheService,
            InstrumentRepository instrumentRepository,
            PriceQuoteRepository priceQuoteRepository,
            InstrumentClassificationService classificationService,
            @Autowired(required = false) Clock clock) {
        this.priceGateway = priceGateway;
        this.priceCacheService = priceCacheService;
        this.instrumentRepository = instrumentRepository;
        this.priceQuoteRepository = priceQuoteRepository;
        this.classificationService = classificationService != null
                ? classificationService
                : new InstrumentClassificationService();
        this.clock = clock != null ? clock : Clock.system(ISTANBUL_ZONE);
    }

    public PriceService(
            PriceProvider yahooFinancePriceProvider,
            PriceProvider bigparaPriceProvider,
            PriceProvider tcmbPriceProvider,
            PriceCacheService priceCacheService,
            InstrumentRepository instrumentRepository,
            PriceQuoteRepository priceQuoteRepository) {
        this(
                new ResilientPriceGateway(yahooFinancePriceProvider, bigparaPriceProvider, tcmbPriceProvider),
                priceCacheService,
                instrumentRepository,
                priceQuoteRepository,
                new InstrumentClassificationService(),
                Clock.system(ISTANBUL_ZONE)
        );
    }

    /**
     * Tekil sembol için Redis -> birincil sağlayıcı (Yahoo/TCMB) -> yedek sağlayıcı (Bigpara/TCMB) -> DB sırasıyla fiyat temin eder.
     */
    public MarketPriceDto getPrice(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            throw new IllegalArgumentException("Fiyat sorgulamak için sembol boş olamaz.");
        }

        String cleanSymbol = priceCacheService.normalizeSymbol(symbol);

        Optional<MarketPriceDto> cached = priceCacheService.getPrice(cleanSymbol);
        if (cached.isPresent()) {
            log.trace("[PriceService] '{}' Redis önbelleğinden teslim edildi.", cleanSymbol);
            return cached.get();
        }

        log.debug("[PriceService] '{}' önbellekte yok, canlı sağlayıcıdan çekiliyor...", cleanSymbol);
        MarketPriceDto livePrice;
        if (classificationService.isMoneyMarketOrRepo(cleanSymbol)) {
            livePrice = fetchDepositWithFallback(cleanSymbol);
        } else if (classificationService.isFx(cleanSymbol)) {
            livePrice = fetchFxWithFallback(cleanSymbol);
        } else {
            livePrice = fetchEquityWithFallback(cleanSymbol);
        }

        if (livePrice != null && !SOURCE_DB_FALLBACK.equals(livePrice.getSource())) {
            cacheAndPersist(cleanSymbol, livePrice);
        }

        return livePrice;
    }

    /**
     * Sembol listesini önce Redis MGET ile topluca sorgular; eksik kalanları varlık sınıfına göre gruplayıp dış sağlayıcılardan tamamlar.
     */
    public Map<String, MarketPriceDto> getPrices(List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return Collections.emptyMap();
        }

        Map<String, MarketPriceDto> resultMap = new HashMap<>(priceCacheService.getPrices(symbols));

        List<String> missingSymbols = symbols.stream()
                .filter(Objects::nonNull)
                .map(priceCacheService::normalizeSymbol)
                .filter(s -> !s.isBlank() && !resultMap.containsKey(s))
                .distinct()
                .toList();

        long uniqueCount = symbols.stream()
                .filter(Objects::nonNull)
                .map(priceCacheService::normalizeSymbol)
                .filter(s -> !s.isBlank())
                .distinct()
                .count();

        log.info("[PriceService] Çoklu fiyat sorgusu: Toplam {} sembol (Tekil: {}). {} Redis HIT, {} eksik.",
                symbols.size(), uniqueCount, resultMap.size(), missingSymbols.size());

        if (missingSymbols.isEmpty()) {
            return resultMap;
        }

        List<String> depositSymbols = new ArrayList<>();
        List<String> fxSymbols = new ArrayList<>();
        List<String> equitySymbols = new ArrayList<>();

        for (String sym : missingSymbols) {
            if (classificationService.isMoneyMarketOrRepo(sym)) {
                depositSymbols.add(sym);
            } else if (classificationService.isFx(sym)) {
                fxSymbols.add(sym);
            } else {
                equitySymbols.add(sym);
            }
        }

        if (!depositSymbols.isEmpty()) {
            fetchDepositBatch(depositSymbols, resultMap);
        }
        if (!fxSymbols.isEmpty()) {
            fetchFxBatch(fxSymbols, resultMap);
        }
        if (!equitySymbols.isEmpty()) {
            fetchEquityBatch(equitySymbols, resultMap);
        }

        return resultMap;
    }

    private MarketPriceDto fetchDepositWithFallback(String symbol) {
        try {
            return priceGateway.fetchFromTcmb(symbol);
        } catch (Exception tcmbEx) {
            log.warn("[FAILOVER] TCMB repo/faiz alınamadı ({}), DB yedeğine düşülüyor: '{}'",
                    tcmbEx.getMessage(), symbol);
            return fallbackToDatabase(symbol, tcmbEx);
        }
    }

    private MarketPriceDto fetchFxWithFallback(String symbol) {
        try {
            return priceGateway.fetchFromYahoo(symbol);
        } catch (Exception yahooEx) {
            log.warn("[FAILOVER] Yahoo FX başarısız ({}), TCMB yedeği devreye giriyor: '{}'",
                    yahooEx.getMessage(), symbol);
            try {
                MarketPriceDto tcmbFx = priceGateway.fetchFromTcmb(symbol);
                return MarketPriceDto.builder()
                        .symbol(symbol)
                        .currentPrice(tcmbFx.getCurrentPrice())
                        .previousClose(tcmbFx.getPreviousClose())
                        .dailyChangeRatio(tcmbFx.getDailyChangeRatio())
                        .quoteTime(tcmbFx.getQuoteTime() != null ? tcmbFx.getQuoteTime() : LocalDateTime.now(clock))
                        .source("TCMB_FX_FALLBACK")
                        .build();
            } catch (Exception tcmbEx) {
                log.error("[CRITICAL] Hem Yahoo hem TCMB FX başarısız, DB yedeğine bakılıyor: '{}'", symbol);
                return fallbackToDatabase(symbol, tcmbEx);
            }
        }
    }

    private MarketPriceDto fetchEquityWithFallback(String symbol) {
        try {
            return priceGateway.fetchFromYahoo(symbol);
        } catch (Exception yahooEx) {
            log.warn("[FAILOVER] Yahoo Finance başarısız ({}), yedek Bigpara devreye giriyor: '{}'",
                    yahooEx.getMessage(), symbol);
            try {
                return priceGateway.fetchFromBigpara(symbol);
            } catch (Exception bigparaEx) {
                log.error("[CRITICAL] Hem Yahoo hem Bigpara başarısız, DB yedeğine bakılıyor: '{}'", symbol);
                return fallbackToDatabase(symbol, bigparaEx);
            }
        }
    }

    private void fetchDepositBatch(List<String> symbols, Map<String, MarketPriceDto> resultMap) {
        Map<String, MarketPriceDto> fetched = new HashMap<>();
        try {
            List<MarketPriceDto> batch = priceGateway.fetchBatchFromTcmb(symbols);
            if (batch != null) {
                for (MarketPriceDto dto : batch) {
                    if (dto != null && dto.getSymbol() != null) {
                        fetched.put(priceCacheService.normalizeSymbol(dto.getSymbol()), dto);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[PriceService] TCMB toplu repo çekimi başarısız: {}", e.getMessage());
        }

        for (String sym : symbols) {
            MarketPriceDto dto = fetched.get(sym);
            if (dto != null) {
                cacheAndPersist(sym, dto);
                resultMap.put(sym, dto);
            } else {
                tryDbFallbackIntoMap(sym, resultMap);
            }
        }
    }

    private void fetchFxBatch(List<String> symbols, Map<String, MarketPriceDto> resultMap) {
        Map<String, MarketPriceDto> fetched = new HashMap<>();
        try {
            List<MarketPriceDto> yahooBatch = priceGateway.fetchBatchFromYahoo(symbols);
            if (yahooBatch != null) {
                for (MarketPriceDto dto : yahooBatch) {
                    if (dto != null && dto.getSymbol() != null) {
                        fetched.put(priceCacheService.normalizeSymbol(dto.getSymbol()), dto);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[PriceService] Yahoo toplu FX çekimi başarısız: {}", e.getMessage());
        }

        List<String> remaining = new ArrayList<>();
        for (String sym : symbols) {
            MarketPriceDto dto = fetched.get(sym);
            if (dto != null) {
                cacheAndPersist(sym, dto);
                resultMap.put(sym, dto);
            } else {
                remaining.add(sym);
            }
        }

        if (remaining.isEmpty()) {
            return;
        }

        Map<String, MarketPriceDto> tcmbByBase = new HashMap<>();
        try {
            List<MarketPriceDto> tcmbBatch = priceGateway.fetchBatchFromTcmb(remaining);
            if (tcmbBatch != null) {
                for (MarketPriceDto dto : tcmbBatch) {
                    if (dto != null && dto.getSymbol() != null) {
                        tcmbByBase.put(extractCurrencyBase(dto.getSymbol()), dto);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[PriceService] TCMB toplu FX yedeği başarısız: {}", e.getMessage());
        }

        for (String sym : remaining) {
            MarketPriceDto raw = tcmbByBase.get(extractCurrencyBase(sym));
            if (raw != null) {
                MarketPriceDto normalized = MarketPriceDto.builder()
                        .symbol(sym)
                        .currentPrice(raw.getCurrentPrice())
                        .previousClose(raw.getPreviousClose())
                        .dailyChangeRatio(raw.getDailyChangeRatio())
                        .quoteTime(raw.getQuoteTime() != null ? raw.getQuoteTime() : LocalDateTime.now(clock))
                        .source("TCMB_FX_FALLBACK")
                        .build();
                cacheAndPersist(sym, normalized);
                resultMap.put(sym, normalized);
            } else {
                tryDbFallbackIntoMap(sym, resultMap);
            }
        }
    }

    private void fetchEquityBatch(List<String> symbols, Map<String, MarketPriceDto> resultMap) {
        Map<String, MarketPriceDto> yahooFetched = new HashMap<>();
        try {
            List<MarketPriceDto> batch = priceGateway.fetchBatchFromYahoo(symbols);
            if (batch != null) {
                for (MarketPriceDto dto : batch) {
                    if (dto != null && dto.getSymbol() != null) {
                        yahooFetched.put(priceCacheService.normalizeSymbol(dto.getSymbol()), dto);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[PriceService] Yahoo toplu hisse çekimi başarısız: {}", e.getMessage());
        }

        List<String> remaining = new ArrayList<>();
        for (String sym : symbols) {
            MarketPriceDto dto = yahooFetched.get(sym);
            if (dto != null) {
                cacheAndPersist(sym, dto);
                resultMap.put(sym, dto);
            } else {
                remaining.add(sym);
            }
        }

        if (remaining.isEmpty()) {
            return;
        }

        Map<String, MarketPriceDto> bigparaFetched = new HashMap<>();
        try {
            List<MarketPriceDto> batch = priceGateway.fetchBatchFromBigpara(remaining);
            if (batch != null) {
                for (MarketPriceDto dto : batch) {
                    if (dto != null && dto.getSymbol() != null) {
                        bigparaFetched.put(priceCacheService.normalizeSymbol(dto.getSymbol()), dto);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[PriceService] Bigpara toplu yedek çekimi başarısız: {}", e.getMessage());
        }

        for (String sym : remaining) {
            MarketPriceDto dto = bigparaFetched.get(sym);
            if (dto != null) {
                cacheAndPersist(sym, dto);
                resultMap.put(sym, dto);
            } else {
                tryDbFallbackIntoMap(sym, resultMap);
            }
        }
    }

    private void tryDbFallbackIntoMap(String sym, Map<String, MarketPriceDto> resultMap) {
        try {
            MarketPriceDto dbDto = fallbackToDatabase(sym, null);
            resultMap.put(sym, dbDto);
        } catch (Exception e) {
            log.error("[PriceService] '{}' fiyatı hiçbir kaynaktan temin edilemedi: {}", sym, e.getMessage());
        }
    }

    private void cacheAndPersist(String requestedSymbol, MarketPriceDto livePrice) {
        Duration ttl = classificationService.isMoneyMarketOrRepo(requestedSymbol)
                ? PriceCacheService.REPO_RATE_TTL
                : PriceCacheService.DEFAULT_PRICE_TTL;
        priceCacheService.putPrice(requestedSymbol, livePrice, ttl);
        persistPriceQuote(requestedSymbol, livePrice);
    }

    public MarketPriceDto fallbackToDatabase(String symbol, Throwable throwable) {
        String cleanSymbol = priceCacheService.normalizeSymbol(symbol);

        List<PriceQuote> latestQuotes = priceQuoteRepository.findLatestByTickerWithInstrument(
                cleanSymbol, PageRequest.of(0, 1));

        if (!latestQuotes.isEmpty()) {
            PriceQuote quote = latestQuotes.get(0);
            log.warn("[DB FALLBACK] '{}' için veritabanındaki son kayıt kurtarıldı -> Fiyat: {}, Tarih: {}",
                    cleanSymbol, quote.getCurrentPrice(), quote.getQuoteTime());

            return MarketPriceDto.builder()
                    .symbol(cleanSymbol)
                    .currentPrice(quote.getCurrentPrice())
                    .previousClose(quote.getPreviousClose())
                    .dailyChangeRatio(quote.getDailyChangeRatio())
                    .source(SOURCE_DB_FALLBACK)
                    .quoteTime(quote.getQuoteTime())
                    .build();
        }

        throw new PriceProviderException("PRICE_SERVICE", cleanSymbol,
                "Tüm dış sağlayıcılar ve veritabanı tükendi, fiyat bulunamadı.");
    }

    private void persistPriceQuote(String requestedSymbol, MarketPriceDto dto) {
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            return;
        }
        try {
            String ticker = priceCacheService.normalizeSymbol(
                    requestedSymbol != null && !requestedSymbol.isBlank() ? requestedSymbol : dto.getSymbol());
            if (ticker.length() > 20) {
                ticker = ticker.substring(0, 20);
            }
            Optional<Instrument> instrumentOpt = instrumentRepository.findByTicker(ticker);

            Instrument instrument;
            if (instrumentOpt.isPresent()) {
                instrument = instrumentOpt.get();
            } else {
                AssetClass assetClass = AssetClass.EQUITY;
                if (classificationService.isFx(ticker)) {
                    assetClass = AssetClass.FX;
                } else if (classificationService.isMoneyMarketOrRepo(ticker)) {
                    assetClass = AssetClass.DEPOSIT;
                } else if (classificationService.isBond(ticker)) {
                    assetClass = AssetClass.BOND;
                } else if (classificationService.isViopDerivative(ticker, null, null)) {
                    assetClass = AssetClass.VIOP;
                } else if (ticker.equals("GC=F") || ticker.equals("ALTIN") || ticker.equals("GOLD") || ticker.equals("XAUUSD")) {
                    assetClass = AssetClass.COMMODITY;
                }

                instrument = Instrument.builder()
                        .ticker(ticker)
                        .title(ticker + " Otomatik Tanımlı Varlık")
                        .assetClass(assetClass)
                        .currency("TRY")
                        .createdAt(LocalDateTime.now(clock))
                        .build();
                instrument = instrumentRepository.save(instrument);
                log.info("[PriceService] Yeni enstrüman veritabanına otomatik eklendi: {}", ticker);
            }

            PriceQuote quote = PriceQuote.builder()
                    .instrument(instrument)
                    .currentPrice(dto.getCurrentPrice())
                    .previousClose(dto.getPreviousClose())
                    .dailyChangeRatio(dto.getDailyChangeRatio())
                    .quoteTime(dto.getQuoteTime() != null ? dto.getQuoteTime() : LocalDateTime.now(clock))
                    .source(dto.getSource())
                    .build();

            priceQuoteRepository.save(quote);
            log.trace("[PriceService] Fiyat veritabanına kaydedildi -> {}: {}", ticker, dto.getCurrentPrice());

        } catch (Exception e) {
            log.warn("[PriceService] Fiyat veritabanına yazılamadı: {}", e.getMessage());
        }
    }

    public boolean isMarketTradingToday() {
        try {
            List<String> benchmarks = List.of("THYAO", "ISCTR", "ASELS", "BIMAS", "KCHOL");
            Map<String, MarketPriceDto> quotes = getPrices(benchmarks);
            int movedStocksCount = 0;

            for (String ticker : benchmarks) {
                MarketPriceDto quote = quotes.get(ticker);
                if (quote != null
                        && !SOURCE_DB_FALLBACK.equals(quote.getSource())
                        && quote.getDailyChangeRatio() != null
                        && quote.getDailyChangeRatio().compareTo(BigDecimal.ZERO) != 0) {
                    movedStocksCount++;
                }
            }

            boolean isOpen = movedStocksCount > 0;
            log.info("[PriceService] Dinamik Borsa Canlılık Testi: Açık mı? -> {} (Hareket eden: {}/{})",
                    isOpen, movedStocksCount, benchmarks.size());
            return isOpen;
        } catch (Exception e) {
            log.warn("[PriceService] Piyasa canlılık testi hatası, tedbiren açık kabul ediliyor: {}", e.getMessage());
            return true;
        }
    }

    private String extractCurrencyBase(String symbol) {
        String s = priceCacheService.normalizeSymbol(symbol);
        if (s.contains("/")) {
            String[] parts = s.split("/");
            s = parts.length > 0 ? parts[0].trim() : "";
        }
        if (s.endsWith("TRY") && s.length() > 3) {
            s = s.substring(0, s.length() - 3);
        }
        return s;
    }
}

# FONMAP — BIST Seans İçi Canlı Yatırım Fonu Getiri & Portföy Analitiği Platformu

![Java 21](https://img.shields.io/badge/Java-21-orange.svg?style=flat-square&logo=openjdk)
![Spring Boot 3.3](https://img.shields.io/badge/Spring%20Boot-3.3.4-brightgreen.svg?style=flat-square&logo=springboot)
![Next.js 16](https://img.shields.io/badge/Next.js-16.3-black.svg?style=flat-square&logo=nextdotjs)
![React 19](https://img.shields.io/badge/React-19-61DAFB.svg?style=flat-square&logo=react)
![TypeScript](https://img.shields.io/badge/TypeScript-5.x-blue.svg?style=flat-square&logo=typescript)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-blue.svg?style=flat-square&logo=postgresql)
![Redis](https://img.shields.io/badge/Redis-7-red.svg?style=flat-square&logo=redis)
![Apache PDFBox](https://img.shields.io/badge/PDFBox-3.0-red.svg?style=flat-square)
![Tailwind CSS](https://img.shields.io/badge/Tailwind-CSS-38B2AC.svg?style=flat-square&logo=tailwind-css)

> **"Yatırım fonlarında 18 saatlik seans belirsizliğine son verin."**  
> **FONMAP**; Kamuyu Aydınlatma Platformu'nda (KAP) yayımlanan aylık portföy dağılım raporlarını (PDF) otonom olarak keşfedip **Content Sniffing & Strategy Pattern** ile ayrıştıran, sabah seans öncesi **Ağırlık Kaymasını (Weight Drift)** kalibre edip mühürleyen ve Borsa İstanbul (BIST) seans saatleri boyunca fonların anlık net getirisini ve tahmini birim pay fiyatını hesaplayan uçtan uca fon analitiği platformudur.

> [!NOTE]
> **Sıfır Sentetik Veri & Temiz Başlangıç:**  
> Sistem `docker compose up --build` ile ayağa kaldırıldığında veritabanı şeması Flyway (`V1`–`V12`) ile otomatik kurulur ve **hiçbir yapay/sahte fon verisi olmadan temiz bir vitrinle** başlar. Yönetim panelinden (`/admin`) istediğiniz fon kodunu (ör. `TTE`, `KHA`, `ICZ`) girdiğinizde künye bilgileri TEFAS'tan otomatik tamamlanır ve son KAP portföy dağılım raporu tek tıkla (veya manuel PDF yükleme ile) canlı sisteme bağlanır.

---

## İçindekiler
1. [Projenin Amacı ve Çözülen Problem](#1-projenin-amacı-ve-çözülen-problem)
2. [Sistem Mimarisi ve Veri Akışı](#2-sistem-mimarisi-ve-veri-akışı)
3. [Akıllı KAP PDF Ayrıştırma Motoru & Content Sniffing](#3-akıllı-kap-pdf-ayrıştırma-motoru--content-sniffing)
4. [Finansal Hesaplama Modeli, Varsayımlar ve Proxy Yaklaşımları](#4-finansal-hesaplama-modeli-varsayımlar-ve-proxy-yaklaşımları)
5. [Dinamik Ağırlık Kayması (Weight Drift) ve Seans Yaşam Döngüsü](#5-dinamik-ağırlık-kayması-weight-drift-ve-seans-yaşam-döngüsü)
6. [Açılış ve Geri Yükleme Telafi Motoru (Catch-Up Engine)](#6-açılış-ve-geri-yükleme-telafi-motoru-catch-up-engine)
7. [Çok Katmanlı Fiyat Sağlayıcı Zinciri & Resilience4j Failover](#7-çok-katmanlı-fiyat-sağlayıcı-zinciri--resilience4j-failover)
8. [Güvenlik Mimarisi & Demo Profili Notu](#8-güvenlik-mimarisi--demo-profili-notu)
9. [Veritabanı Şeması ve Katmanlar Arası DTO Akışı](#9-veritabanı-şeması-ve-katmanlar-arası-dto-akışı)
10. [Geriye Dönük Doğrulama (Backtest) ve Gece TEFAS Mutabakatı](#10-geriye-dönük-doğrulama-backtest-ve-gece-tefas-mutabakatı)
11. [Önerilen Demo Fonları (TTE, KHA, ICZ)](#11-önerilen-demo-fonları-tte-kha-icz)
12. [Kurulum, Testler ve CI/CD](#12-kurulum-testler-ve-cicd)
13. [REST API Uç Noktaları](#13-rest-api-uç-noktaları)

---

## 1. Projenin Amacı ve Çözülen Problem

Türkiye fon piyasasında (TEFAS) yatırım fonlarının resmi birim pay fiyatları **günde yalnızca 1 kez**, borsa kapandıktan sonra gece saat **23:00 civarında** ilan edilir.

* **18 Saatlik Kör Uçuş:** Borsa İstanbul seansı (10:00 – 18:10) boyunca hisse senedi yoğun fonların (HSYF), teknoloji ve serbest fonların piyasa değeri sürekli değişmesine rağmen yatırımcılar gün içinde fonlarının anlık performansını göremez.
* **FONMAP Çözümü:**
  1. **Aylık KAP Dağılımını Okur:** Ayda 1 yayımlanan resmi portföy dağılım raporunu (PDF) KAP'tan indirir veya manuel yüklemeyle alır; hisse, VİOP, repo ve tahvil pozisyonlarını ayrıştırır.
  2. **Ağırlık Kaymasını (Weight Drift) Düzeltir:** Rapor tarihinden bugüne hisselerin farklı prim yapmasıyla değişen gerçek sepet ağırlıklarını her sabah seans öncesi (09:50) günceller ve `daily_holding_drifts` tablosuna mühürler.
  3. **Canlı Seans Fiyatlaması Yapar:** BIST canlı fiyatlarıyla her dakika fonun net getirisini ve tahmini birim pay fiyatını hesaplar.
  4. **Gece TEFAS Mutabakatı & Backtest:** Gece TEFAS resmi kapanışı açıklandığında model tahminiyle kıyaslar; MAE, RMSE ve yönsel doğruluk karnesi üretir.

---

## 2. Sistem Mimarisi ve Veri Akışı

```mermaid
flowchart TD
    A["Admin Yeni Fon Ekler (Örn: TTE)"] --> B[("funds")]
    B --> C["KapClient KAP'ı Tarar ve PDF İndirir"]
    C --> D[("fund_reports (SHA-256)")]
    D --> E["PdfParserFactory (Content Sniffing + Fallback)"]
    E --> F[("fund_snapshots")]
    F --> G[("holdings")]
    G --> H{"Kanonik Enstrüman Eşleme"}
    H --> I[("instruments")]
    H --> J[("instrument_aliases")]
    K["ResilientPriceGateway + PriceService"] --> L[("price_quotes / Redis")]
    L --> M["ReturnCalculationService"]
    G --> M
    M --> N[("estimate_runs")]
    N --> O[("estimate_details")]
    P["Gece 23:00 TEFAS Resmi Fiyatı"] --> Q[("reconciliation_results")]
```

### Katmanlı Mimari (4 Modüllü Maven Backend + Next.js Frontend)
* **`fonmap-domain`:** JPA varlıkları (`Fund`, `FundReport`, `FundSnapshot`, `Holding`, `DailyHoldingDrift`, `EstimateRun`, `ReconciliationResult`, `AuditLog` vb.) ve enumlar (`AssetClass`, `ConfidenceLevel`, `ReportStatus`, `UserRole`).
* **`fonmap-infrastructure`:** Dış dünya adaptörleri (Apache PDFBox ayrıştırıcıları, `BigparaPriceProvider`, `YahooFinancePriceProvider`, `YahooFinanceHistoricalPriceProvider`, `TcmbPriceProvider`, `TefasClient`, `KapClient`, `ResilientPriceGateway`, PostgreSQL JPA repoları, Flyway migration'ları ve Redis L2 önbellek).
* **`fonmap-application`:** Çekirdek iş mantığı (`ReturnCalculationService`, `WeightDriftService`, `BacktestService`, `BacktestCacheService`, `PdfImportService`, `ReconciliationService`, `StartupCatchupService`, `FundManagementService` ve `AFTER_COMMIT` olay dinleyicileri).
* **`fonmap-api`:** Domain bazlı ayrıştırılmış REST controller'lar (`FundController`, `EstimateController`, `AuthController`, `AdminFundController`, `AdminReportController`, `AdminBacktestController`, `AdminReconciliationController`, `AdminAliasController`), Spring Security JWT filtre zinciri, zamanlayıcılar ve `GlobalExceptionHandler`.
* **`fonmap-frontend`:** Next.js 16 (App Router), React 19, TypeScript ve Tailwind CSS ile geliştirilmiş koyu tema finans terminali arayüzü.

---

## 3. Akıllı KAP PDF Ayrıştırma Motoru & Content Sniffing

Portföy yönetim şirketlerinin KAP'a yüklediği dağılım raporları tek bir şablonda değildir:
* **SPK Standart Yatay (`SpkLandscapePdfParser`):** Yatay (Landscape) tablo, Türkçe sayı formatı (`74.819.592.001,69`). 399 sayfalık büyük raporlarda (`ICZ` gibi) yalnızca portföy tablosu sayfaları süzülür.
* **İş Portföy (`IsPortfoyPdfParser`):** Uluslararası sayı formatı (`3,867,888,879.64`), 16–22 haneli Takasbank saklama kodları (`80100511...`).
* **Atlas Portföy (`AtlasPdfParser`):** Dikey (Portrait) sayfa düzeni ve kendine özgü sütun sıralaması.
* **Jenerik Dikey (`GenericVerticalPdfParser`):** Standart dışı dikey tablolar için genel güvenlik ağı.

```mermaid
flowchart TD
    PDF["Ham PDF Baytları (byte[])"] --> Extract["PdfDocumentExtractor (Metin + Sayı Formatı + Geometri)"]
    Extract --> Sniff{"Content Sniffing Puan Yarışı"}
    Sniff --> S1["IsPortfoyPdfParser"]
    Sniff --> S2["SpkLandscapePdfParser"]
    Sniff --> S3["AtlasPdfParser"]
    Sniff --> S4["GenericVerticalPdfParser"]

    S1 --> Race["Stratejiler Sniff Skoruna Göre Sıralanır"]
    S2 --> Race
    S3 --> Race
    S4 --> Race
    Race --> Exec["Birincil Strateji Çalıştırılır"]
    Exec --> Quality{"ReportQualityEvaluator & HoldingConsolidator"}
    Quality -->|Geçti| Success["Veritabanına / Önizlemeye Aktarılır"]
    Quality -->|Kaldı| Fallback["Fallback: Sıradaki Aday Strateji Denenir"]
```

* **Konsolidasyon & Netleştirme:** Aynı enstrümana ait parçalı satırlar ile long/short VİOP bacakları [HoldingConsolidator.java](fonmap-backend/fonmap-infrastructure/src/main/java/com/fonmap/infrastructure/parser/util/HoldingConsolidator.java) tarafından işaretli net ağırlıkla birleştirilir.
* **SHA-256 İdempotency:** İçe aktarma öncesi `(fund_id, pdf_sha256)` kontrol edilir; aynı PDF tekrar parse edilmez, yanlışlıkla başka aktif fona yüklenmeye çalışılırsa `409 Conflict` döner.

---

## 4. Finansal Hesaplama Modeli, Varsayımlar ve Proxy Yaklaşımları

### 4.1. Temel Net Getiri Formülü

$$
r_{\text{fon}}(t) = \sum_{i=1}^{N} \left( w_i(t) \times r_i(t) \right) - \text{AnnualFeeRatio} \times \frac{\text{calendarDays}}{365}
$$

* $w_i(t)$: Varlığın sabah 09:50'de mühürlenen güncel ağırlığı (`DailyHoldingDrift`).
* $r_i(t) = \frac{P_{i,t}}{P_{i,0}} - 1$: Varlığın bir önceki borsa kapanışına ($P_{i,0}$) göre anlık getirisi (short pozisyonlarda $-r_i(t)$).
* Yönetim ücreti ve repo/para piyasası neması takvim günü bazında (`/ 365`) hesaplanır; hafta sonu ve resmi tatil araları eksiksiz yansıtılır.

### 4.2. Varlık Bazlı Fiyatlama ve Proxy Modelleri

| Varlık Tipi | Sınıf | Fiyatlama Metodolojisi |
|---|---|---|
| **BIST Pay Senetleri** | `EQUITY` | Canlı/tarihsel kapanış üzerinden doğrudan $r = \frac{P_t}{P_{t-1}} - 1$. |
| **VİOP Vadeli Kontratlar** | `VIOP` | Kendi fiyatı yoksa dayanak spot hisse/endeks getirisi proxy olarak kullanılır; `isShort=true` ise işaret ters çevrilir. |
| **Ters Repo / Takasbank BPP / Nakit Teminat** | `DEPOSIT` | Merkez politika faizi (`fonmap.policy.rate`, varsayılan `%37`) üzerinden $\text{rate} \times \frac{\text{calendarDays}}{365}$ günlük nema işletilir. |
| **Tahvil / Bono / Sukuk** | `BOND` | Canlı tahta verisi olmadığından nötr ($r = 0$, `covered=false`) kabul edilir. |

### 4.3. Kapsama Oranı ve Güven Seviyesi

$$
\text{Kapsama Oranı} = \frac{\sum_{i \in \text{Fiyatlanan}} |w_i|}{\sum_{j \in \text{Tüm Portföy}} |w_j|} \times 100
$$

* **$\ge$ %85** $\rightarrow$ `HIGH` (Yüksek Güven)
* **%70 – %85** $\rightarrow$ `MEDIUM` (Orta Güven)
* **$<$ %70** $\rightarrow$ `LOW` (Düşük Güven)

### 4.4. Finansal Devre Kesici (Outlier Guard)
Net tahmini getiri $|r| > 0.12$ sınırını aşarsa değer **±%10.00**'a klemplenir ve güven seviyesi zorunlu olarak `LOW` işaretlenir.

---

## 5. Dinamik Ağırlık Kayması (Weight Drift) ve Seans Yaşam Döngüsü

KAP raporu ayda bir ($t_0$) yayımlanır. Aradan geçen günlerde hisselerin farklı getiri üretmesiyle portföy ağırlıkları kendiliğinden kayar:

$$
w_i(t) = \frac{w_i(t_0) \times \frac{P_i(t-1)}{P_i(t_0)}}{\text{NAV Çarpanı}}
$$

* VİOP kontratlarında 100x kontrat fiyatı ile 1x spot fiyat arasındaki ölçek farkı `[0.30, 3.00]` kalkanıyla tespit edilerek ağırlık çökmesi engellenir.
* Ağırlıklar her iş günü sabah **09:50**'de `MorningWeightDriftScheduler` tarafından hesaplanıp `daily_holding_drifts` tablosuna mühürlenir; seans içi dakikalık döngü (`10:00–18:11`, yarım gün tatillerde `13:11`) bu dondurulmuş ağırlıkları kullanır.

---

## 6. Açılış ve Geri Yükleme Telafi Motoru (Catch-Up Engine)

Sunucu gece veya sabah kapalı kaldığında kaçırılan zamanlanmış görevler, uygulama ayağa kalktığında `StartupCatchupRunner` (`@Async @EventListener(ApplicationReadyEvent.class)`) tarafından ana iş parçacığını bloklamadan telafi edilir:

```mermaid
flowchart TD
    Start(["ApplicationReadyEvent (@Async)"]) --> S1["1. Eksik KAP Raporları (Son Ay Sonu)"]
    S1 --> S2["2. Çok Günlük TEFAS Mutabakatı (Son 15 Gün)"]
    S2 --> S3["3. Fon Bazlı 09:50 Ağırlık Kayması (DB Kontrolü)"]
    S3 --> S4["4. Bayat Tahminlerin Yenilenmesi (Son Kapanış)"]
    S4 --> Done(["Sistem Güncel ve Hazır"])
```

1. **Eksik KAP Raporu Telafisi:** Bir önceki ay sonu için `PARSED` raporu olmayan aktif fonlar KAP'tan taranır.
2. **Çok Günlük TEFAS Mutabakat Telafisi:** Son doğrulanmış tarihten itibaren en fazla 15 takvim günü geriye gidilerek hafta sonu ve `market_holidays` tam gün tatilleri atlanır; o gün canlı tahmin kaydedilmemişse tarihsel fiyatlardan geriye dönük kurgulanarak TEFAS resmi getirisiyle mühürlenir.
3. **Fon Bazlı Sabah Ağırlık Kayması:** Her fon için `daily_holding_drifts` tablosu kontrol edilir; kısmi hata olursa gün mühürlenmez ve eksik fonlar tekrar denenir.
4. **Bayat Tahmin Yenileme:** Son tahmini bugünden eski olan veya aktif snapshot ile uyuşmayan fonlar son kapanış fiyatlarıyla bir kez yeniden hesaplanır ve önbellekler temizlenir.
5. **Tekil Geri Yükleme Telafisi:** Arşivden (`soft-delete`) geri yüklenen bir fon için `AFTER_COMMIT @Async` olay dinleyicisi sırasıyla KAP, ağırlık kayması, canlı tahmin ve son 15 günlük TEFAS mutabakatını o fon özelinde tamamlar.

---

## 7. Çok Katmanlı Fiyat Sağlayıcı Zinciri & Resilience4j Failover

Canlı fiyat çekimi `PriceService` ve `ResilientPriceGateway` üzerinden sağlayıcı bazlı devre kesici (`yahoo`, `bigpara`, `tcmb`) ile yürütülür:

1. **Redis L2 Önbellek** (`PriceCacheService`) — anlık hit.
2. **Birincil / Yedek Sağlayıcılar (Bigpara ↔ Yahoo Finance, Döviz/Faiz için TCMB):** Her sağlayıcının kendi `@CircuitBreaker` ve `@Retry` konfigürasyonu vardır (`CallNotPermittedException` retry'dan hariçtir, böylece açık devrede boşa tekrar denenmez).
3. **PostgreSQL Son Kapanış (`DB_FALLBACK`):** Tüm harici kaynaklar erişilemez olduğunda kontrollü düşüş sağlar (piyasa açıklık canary kontrolünde hariç tutulur).
4. **Bounded L1 + Redis L2 Önbellekler:** Backtest (`BacktestCacheService`), tarihsel fiyatlar (`YahooFinanceHistoricalPriceProvider`) ve TEFAS (`TefasClient`) bounded LRU + TTL ile bellek sızıntısına karşı korunur; Redis temizliğinde `KEYS` yerine `SCAN` kullanılır.

---

## 8. Güvenlik Mimarisi & Demo Profili Notu

* **JWT & BCrypt Altyapısı:** `SecurityConfig`, `JwtService` (single-parse JWT, fail-closed rol kontrolü) ve `AuthService` (kullanıcı bulunmasa dahi sabit süreli dummy BCrypt ile timing-attack koruması) eksiksiz uygulanmış ve test edilmiştir.
* **SSRF & Yükleme Koruması:** URL'den KAP PDF indirmede yalnızca `https://kap.org.tr` / `https://www.kap.org.tr` adreslerine izin verilir; `Redirect.NEVER` ile her 3xx yönlendirme adımı yeniden doğrulanır, 25 MB akış sınırı ve `%PDF-` magic-byte kontrolü uygulanır.
* **Demo Erişilebilirliği (`permitAll()`):** Yerel inceleme ve demo sırasında giriş engeline takılmadan tüm yönetim paneli işlevlerinin test edilebilmesi için `/api/v1/admin/**` uçları şimdilik `permitAll()` bırakılmıştır; üretim ortamında `SecurityConfig` içinde `.hasRole("ADMIN")` ile kilitlenebilir.

---

## 9. Veritabanı Şeması ve Katmanlar Arası DTO Akışı

Veritabanı şeması **Flyway (`V1`–`V12`)** ile yönetilir. Fon silme işlemleri iki kademelidir: **Soft Delete** (`deleted_at`, `deleted_by` ile arşivleme) ve **Hard Delete** (tüm ilişkili kayıtların kalıcı silinmesi); her aksiyon PostgreSQL `JSONB` `audit_logs` tablosuna işlenir.

```mermaid
flowchart TD
    subgraph DIS_DUNYA["Dış Dünya Kaynakları"]
        A1["KAP Portföy Raporu PDF"]
        A2["Bigpara / Yahoo / TCMB API"]
        A3["TEFAS Resmi REST API"]
    end

    subgraph DTO_KATMANI["DTO Taşıma Katmanı"]
        B1["KapPdfDto (Bayt + SHA-256)"]
        B2["ParsedPortfolioReportDto"]
        B3["MarketPriceDto"]
        B4["FundEstimateDto"]
        B5["TefasFundDto"]
        B6["ReconciliationDto"]
    end

    subgraph ENTITY_KATMANI["PostgreSQL Entity Katmanı"]
        C1[("fund_reports")]
        C2[("fund_snapshots")]
        C3[("holdings / daily_holding_drifts")]
        C4[("price_quotes")]
        C5[("estimate_runs / estimate_details")]
        C6[("reconciliation_results")]
        C7[("audit_logs (JSONB)")]
    end

    A1 -->|KapClient| B1
    B1 -->|PdfParserFactory| B2
    B1 --> C1
    B2 -->|PdfImportService| C2
    B2 --> C3
    A2 -->|PriceService| B3
    B3 --> C4
    C3 -->|ReturnCalculationService| B4
    C4 --> B4
    B4 --> C5
    A3 -->|TefasClient| B5
    B5 -->|ReconciliationService| B6
    C5 --> B6
    B6 --> C6
```

---

## 10. Geriye Dönük Doğrulama (Backtest) ve Gece TEFAS Mutabakatı

* **Point-in-Time Kuralı (Look-Ahead Bias Engeli):** Her test günü $t$ için yalnızca $\text{SnapshotTarihi} < t$ şartını sağlayan en güncel rapor kullanılır.
* **Zincir Bütünlüğü Kalkanı:** Ardışık snapshot'lar arasında 35 günden büyük boşluk varsa `INTERMEDIATE_GAP_DETECTED` uyarısı üretilir; en son rapor 35 günden eskiyse simülasyon güvenli sınır olan `latestSnapshotDate + 1 ay` tarihine kırpılır.
* **Dinamik Tolerans Matrisi & Metrikler:** Fon kategorisine göre (Para Piyasası `%0.05`, Borçlanma `%0.20`, Dengeli `%0.35`, Hisse `%0.50`, Teknoloji/Yüksek Beta `%1.25`) günlük `KUSURSUZ / TOLERANS_İÇİ / ANOMALİ` sınıflandırması, MAE, RMSE, yönsel doğruluk ve `5 / 22 / 44` iş günlük kayan pencere özetleri hesaplanır.

---

## 11. Önerilen Demo Fonları (`TTE`, `KHA`, `ICZ`)

Sistem temiz ve boş vitrinle açıldıktan sonra `/admin` → **Yeni Fon Ekle** üzerinden farklı PDF formatlarını ve finansal karakterleri görmek için aşağıdaki fonları ekleyebilirsiniz:

| Fon Kodu | Kurucu Şirket | Öne Çıkan Özellik |
|---|---|---|
| **`TTE`** | İş Portföy Yönetimi A.Ş. | İngilizce sayı formatı + Takasbank saklama kodlu `IsPortfoyPdfParser` ve yüksek beta teknoloji sepeti |
| **`KHA`** | Pardus Portföy Yönetimi A.Ş. | Standart SPK yatay formatlı yoğun BIST hisse senedi fonu |
| **`ICZ`** | Ak Portföy Yönetimi A.Ş. | Yüzlerce sayfalık KAP PDF'inden yalnızca portföy tablosu sayfalarını hızla süzen ayrıştırma |

---

## 12. Kurulum, Testler ve CI/CD

### Gereksinimler
* Docker & Docker Compose
* *(Yerel geliştirme için)*: JDK 21, Maven 3.9+, Node.js 20+

### Tek Komutla Çalıştırma
```bash
docker compose up --build
```

Opsiyonel Prometheus + Grafana izleme yığını ile:
```bash
docker compose -f docker-compose.yml -f docker-compose.monitoring.yml up --build
```

Servis adresleri:
* **Frontend Web Portalı:** `http://localhost:3000`
* **Admin Yönetim Masası:** `http://localhost:3000/admin`
* **Backend REST API:** `http://localhost:8080`
* **Swagger OpenAPI:** `http://localhost:8080/swagger-ui/index.html`
* **Prometheus Metrikleri:** `http://localhost:8080/actuator/prometheus`

### Testler ve CI/CD
Proje toplam **174** JUnit 5 testine sahiptir; dış ağ/Redis bağımlı testler `@Tag("integration")` ile ayrılmıştır:

```bash
# Çevrimdışı deterministik birim testleri (CI varsayılanı — 132 test)
cd fonmap-backend
mvn clean test -Dgroups="!integration"

# Tüm test paketi (entegrasyon dahil — 174 test)
mvn test
```

Frontend doğrulaması:
```bash
cd fonmap-frontend
npm ci
npx tsc --noEmit
npm run lint
npm run build
```

GitHub Actions (`.github/workflows/ci.yml`) her push ve PR'da **`backend-ci`** (Java 21 + offline unit tests) ve **`frontend-ci`** (Node 20 + `tsc` + `eslint` + `next build`) işlerini paralel çalıştırır.

---

## 13. REST API Uç Noktaları

| Yöntem | Uç Nokta | Açıklama |
|---|---|---|
| `GET` | `/api/v1/funds` | Aktif fonların özet kart listesini döner. |
| `GET` | `/api/v1/funds/{code}` | Fonun detay künyesini ve son rapor bilgisini döner. |
| `GET` | `/api/v1/funds/{code}/backtest` | Fonun ekonometrik backtest raporunu döner. |
| `GET` | `/api/v1/estimates/latest` | Tüm aktif fonların güncel tahmin özetini döner (`force=true` ile anlık yenileme). |
| `GET` | `/api/v1/estimates/{fundCode}` | Fonun detaylı tahmini, lider/baskılayan hisseleri ve tüm varlık katkılarını döner. |
| `GET` | `/api/v1/estimates/{fundCode}/history` | Fonun gün içi tahmin zaman serisini döner. |
| `POST` | `/api/v1/auth/login` | Admin kullanıcı girişi ve JWT token üretimi. |
| `GET` | `/api/v1/auth/me` | Geçerli JWT kullanıcısının profilini döner. |
| `GET` | `/api/v1/admin/funds` | Aktif (ve `includeDeleted=true` ile arşivlenmiş) fonları listeler. |
| `GET` | `/api/v1/admin/funds/lookup/{code}` | TEFAS'tan fon künyesi ve kurucu bilgisini sorgular. |
| `POST` | `/api/v1/admin/funds` | Yeni fon ekler ve `autoDiscover=true` ise KAP'tan son raporu indirir. |
| `PUT` | `/api/v1/admin/funds/{code}` | Fon künye ve yönetim ücreti bilgilerini günceller. |
| `DELETE` | `/api/v1/admin/funds/{code}?mode=soft\|hard` | Fonu arşivler (`soft`) veya tüm verisiyle kalıcı siler (`hard`). |
| `POST` | `/api/v1/admin/funds/{code}/restore` | Arşivlenmiş fonu geri yükler ve arka plan telafisini başlatır. |
| `POST` | `/api/v1/admin/funds/{code}/preview-pdf` | Yüklenen PDF'i DB'ye yazmadan (Dry-Run) ayrıştırıp önizler. |
| `POST` | `/api/v1/admin/funds/{code}/preview-kap` | KAP'taki son raporu indirip Dry-Run önizlemesi sunar. |
| `POST` | `/api/v1/admin/funds/{code}/discover-report` | KAP'tan en güncel raporu keşfedip içe aktarır. |
| `POST` | `/api/v1/admin/funds/{code}/upload-report` | Manuel PDF yükleyerek yeni portföy snapshot'ı oluşturur. |
| `POST` | `/api/v1/admin/funds/{code}/fetch-report-url` | SSRF korumalı KAP URL'sinden PDF indirip işler. |
| `GET` | `/api/v1/admin/funds/{code}/reports` | Fonun aktif ve geçmiş rapor arşivini listeler. |
| `DELETE` | `/api/v1/admin/funds/{code}/reports/{reportId}` | Hatalı raporu ve ilişkili snapshot kayıtlarını siler. |
| `POST` | `/api/v1/admin/backtest/{fundCode}/run` | Parametreli tekil backtest çalıştırır (`force=true` ile önbelleksiz). |
| `POST` | `/api/v1/admin/backtest/run-all` | Tüm aktif fonlar için toplu backtest çalıştırır. |
| `POST` | `/api/v1/admin/reconcile/{targetDate}` | Belirli bir işlem günü için manuel TEFAS mutabakatı tetikler. |
| `GET` | `/api/v1/admin/aliases` | Onay bekleyen enstrüman takma adlarını listeler. |
| `POST` | `/api/v1/admin/aliases/{id}/approve` | Enstrüman eşleşmesini onaylayıp sözlüğe işler. |

---

## Yasal Uyarı
Bu platform tarafından üretilen tüm getiri ve birim pay fiyatları **bilgilendirme amaçlı model tahminidir; yatırım tavsiyesi veya resmi fon fiyatı değildir.** Resmi birim katılma payı fiyatları her iş günü sonunda TEFAS ve ilgili portföy yönetim şirketleri tarafından ilan edilir.

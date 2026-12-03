package com.fonmap.infrastructure.client.tcmb;

import com.fonmap.infrastructure.client.PriceProvider;
import com.fonmap.infrastructure.client.dto.MarketPriceDto;
import com.fonmap.infrastructure.client.exception.PriceProviderException;
import com.fonmap.infrastructure.config.PolicyRateProperties;
import com.fonmap.infrastructure.service.InstrumentClassificationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * TCMB resmi günlük kur XML servisinden ({@code today.xml}) döviz kurlarını okur ve
 * repo/mevduat enstrümanları için yapılandırılmış politika faizinden günlük getiri tahakkuku üretir.
 */
@Slf4j
@Component("tcmbPriceProvider")
public class TcmbPriceProvider implements PriceProvider {

    private static final String PROVIDER_NAME = "TCMB";
    private static final String TCMB_URL = "https://www.tcmb.gov.tr/kurlar/today.xml";
    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private final RestClient restClient;
    private final PolicyRateProperties policyRateProperties;
    private final InstrumentClassificationService classificationService;

    @Autowired
    public TcmbPriceProvider(
            PolicyRateProperties policyRateProperties,
            InstrumentClassificationService classificationService) {
        this.policyRateProperties = policyRateProperties != null
                ? policyRateProperties
                : new PolicyRateProperties();
        this.classificationService = classificationService != null
                ? classificationService
                : new InstrumentClassificationService();
        this.restClient = buildDefaultRestClient();
    }

    public TcmbPriceProvider() {
        this(new PolicyRateProperties(), new InstrumentClassificationService());
    }

    public TcmbPriceProvider(BigDecimal policyRate) {
        this(new PolicyRateProperties(policyRate), new InstrumentClassificationService());
    }

    private static RestClient buildDefaultRestClient() {
        HttpClient jdkClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(jdkClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(10));

        return RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.USER_AGENT, USER_AGENT)
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_XML_VALUE, MediaType.TEXT_XML_VALUE, "*/*")
                .build();
    }

    @Override
    public MarketPriceDto getPrice(String symbol) {
        if (classificationService.isMoneyMarketOrRepo(symbol)) {
            return fetchPolicyRate(symbol);
        }

        String currencyCode = normalizeSymbol(symbol);
        log.debug("[{}] '{}' (Kod: '{}') için TCMB kuru çekiliyor...", PROVIDER_NAME, symbol, currencyCode);

        Map<String, MarketPriceDto> allRates = fetchAllRates();
        MarketPriceDto dto = allRates.get(currencyCode);

        if (dto == null) {
            throw new PriceProviderException(PROVIDER_NAME, symbol,
                    String.format("TCMB bülteninde '%s' para birimi bulunamadı.", currencyCode));
        }

        return dto;
    }

    @Override
    public List<MarketPriceDto> getPrices(List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return List.of();
        }

        boolean needsFx = symbols.stream().anyMatch(s -> s != null && !classificationService.isMoneyMarketOrRepo(s));
        Map<String, MarketPriceDto> allRates = needsFx ? fetchAllRates() : Collections.emptyMap();
        List<MarketPriceDto> result = new ArrayList<>();

        for (String symbol : symbols) {
            if (symbol == null || symbol.isBlank()) {
                continue;
            }
            if (classificationService.isMoneyMarketOrRepo(symbol)) {
                result.add(fetchPolicyRate(symbol));
                continue;
            }

            String currencyCode = normalizeSymbol(symbol);
            MarketPriceDto dto = allRates.get(currencyCode);
            if (dto != null) {
                result.add(dto);
            } else {
                log.warn("[{}] '{}' sembolü TCMB bülteninde bulunamadı.", PROVIDER_NAME, symbol);
            }
        }

        return result;
    }

    public MarketPriceDto fetchPolicyRate() {
        return fetchPolicyRate("REPO");
    }

    public MarketPriceDto fetchPolicyRate(String symbol) {
        String sym = symbol != null ? symbol.trim().toUpperCase(Locale.ROOT) : "REPO";
        BigDecimal policyRate = policyRateProperties.getEffectivePolicyRate();
        log.debug("[{}] Resmi TCMB politika faizi uygulandı: {} (Sembol: {})", PROVIDER_NAME, policyRate, sym);
        return MarketPriceDto.ofRepo(sym, policyRate, PROVIDER_NAME);
    }

    @Override
    public String getProviderName() {
        return PROVIDER_NAME;
    }

    public Map<String, MarketPriceDto> fetchAllRates() {
        try {
            String xmlResponse = restClient.get()
                    .uri(TCMB_URL)
                    .retrieve()
                    .body(String.class);

            if (xmlResponse == null || xmlResponse.isBlank()) {
                throw new PriceProviderException(PROVIDER_NAME, "ALL", "TCMB'den boş XML yanıtı alındı.");
            }

            return parseXml(xmlResponse);

        } catch (PriceProviderException ppe) {
            throw ppe;
        } catch (Exception e) {
            log.error("[{}] TCMB kurları indirilirken hata: {}", PROVIDER_NAME, e.getMessage());
            throw new PriceProviderException(PROVIDER_NAME, "ALL", e.getMessage(), e);
        }
    }

    private Map<String, MarketPriceDto> parseXml(String xmlContent) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);

        DocumentBuilder builder = factory.newDocumentBuilder();
        Document doc = builder.parse(new ByteArrayInputStream(xmlContent.getBytes(StandardCharsets.UTF_8)));
        doc.getDocumentElement().normalize();

        NodeList currencyNodes = doc.getElementsByTagName("Currency");
        Map<String, MarketPriceDto> rates = new HashMap<>();

        for (int i = 0; i < currencyNodes.getLength(); i++) {
            Node node = currencyNodes.item(i);
            if (node.getNodeType() == Node.ELEMENT_NODE) {
                Element elem = (Element) node;
                String code = elem.getAttribute("CurrencyCode");
                if (code == null || code.isBlank()) {
                    code = elem.getAttribute("Kod");
                }
                if (code == null || code.isBlank()) {
                    continue;
                }

                String forexSellingStr = getElementText(elem, "ForexSelling");
                if (forexSellingStr == null || forexSellingStr.isBlank()) {
                    forexSellingStr = getElementText(elem, "BanknoteSelling");
                }

                if (forexSellingStr != null && !forexSellingStr.isBlank()) {
                    try {
                        BigDecimal forexSelling = new BigDecimal(forexSellingStr.trim());
                        String unitStr = getElementText(elem, "Unit");
                        if (unitStr != null && !unitStr.isBlank()) {
                            BigDecimal unit = new BigDecimal(unitStr.trim());
                            if (unit.compareTo(BigDecimal.ONE) > 0) {
                                forexSelling = forexSelling.divide(unit, 6, RoundingMode.HALF_UP);
                            }
                        }

                        MarketPriceDto dto = MarketPriceDto.of(code, forexSelling, forexSelling, PROVIDER_NAME);
                        rates.put(code.toUpperCase(Locale.ROOT), dto);
                    } catch (NumberFormatException nfe) {
                        log.trace("[{}] '{}' için fiyat parse edilemedi: {}", PROVIDER_NAME, code, forexSellingStr);
                    }
                }
            }
        }

        return rates;
    }

    private String getElementText(Element parent, String tagName) {
        NodeList list = parent.getElementsByTagName(tagName);
        if (list != null && list.getLength() > 0) {
            Node child = list.item(0);
            if (child != null) {
                return child.getTextContent();
            }
        }
        return null;
    }

    private String normalizeSymbol(String symbol) {
        if (symbol == null) {
            return "";
        }
        String s = symbol.trim().toUpperCase(Locale.ROOT);
        if (s.endsWith("=X")) {
            s = s.substring(0, s.length() - 2);
        }
        if (s.endsWith("TRY") && s.length() > 3) {
            s = s.substring(0, s.length() - 3);
        }
        if (s.contains("/")) {
            s = s.split("/")[0].trim();
        }
        return s;
    }
}

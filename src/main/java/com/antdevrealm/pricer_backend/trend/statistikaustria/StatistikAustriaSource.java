package com.antdevrealm.pricer_backend.trend.statistikaustria;

import com.antdevrealm.pricer_backend.trend.dto.MonthlyIndexDto;
import com.antdevrealm.pricer_backend.trend.dto.PriceIndexGroupDto;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** The raw files aren't archived as Spar's are: they hold the whole history and can be downloaded again. */
@Component
public class StatistikAustriaSource {

    private final StatistikAustriaHttpClient statistikAustriaHttpClient;
    private final StatistikAustriaParser statistikAustriaParser;
    private final StatistikAustriaProperties statistikAustriaProperties;

    StatistikAustriaSource(StatistikAustriaHttpClient statistikAustriaHttpClient,
                           StatistikAustriaParser statistikAustriaParser,
                           StatistikAustriaProperties statistikAustriaProperties) {
        this.statistikAustriaHttpClient = statistikAustriaHttpClient;
        this.statistikAustriaParser = statistikAustriaParser;
        this.statistikAustriaProperties = statistikAustriaProperties;
    }

    public StatistikAustriaResponse fetch() {
        List<PriceIndexGroupDto> priceIndexGroupDtos = statistikAustriaParser.parseGroups(
                statistikAustriaHttpClient.get(statistikAustriaProperties.groupsUrl()));
        List<MonthlyIndexDto> monthlyIndexDtos = statistikAustriaParser.parseValues(
                statistikAustriaHttpClient.get(statistikAustriaProperties.valuesUrl()));
        if (monthlyIndexDtos.isEmpty()) {
            throw new StatistikAustriaException("the file has no monthly food values");
        }

        Set<String> codesWithValues = monthlyIndexDtos.stream().map(MonthlyIndexDto::groupCode).collect(Collectors.toSet());
        List<PriceIndexGroupDto> usedPriceIndexGroupDtos = priceIndexGroupDtos.stream()
                .filter(priceIndexGroupDto -> codesWithValues.contains(priceIndexGroupDto.code()))
                .toList();
        if (usedPriceIndexGroupDtos.size() != codesWithValues.size()) {
            throw new StatistikAustriaException(codesWithValues.size() + " groups have values, but "
                    + usedPriceIndexGroupDtos.size() + " of them have a name");
        }
        return new StatistikAustriaResponse(usedPriceIndexGroupDtos, monthlyIndexDtos);
    }
}

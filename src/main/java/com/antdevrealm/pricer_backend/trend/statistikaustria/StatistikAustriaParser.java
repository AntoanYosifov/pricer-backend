package com.antdevrealm.pricer_backend.trend.statistikaustria;

import com.antdevrealm.pricer_backend.trend.dto.MonthlyIndexDto;
import com.antdevrealm.pricer_backend.trend.dto.PriceIndexGroupDto;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the two CSV files. One unreadable food row fails the whole file: a trend with a silent hole is worse than last
 * month's trend, which stays stored.
 */
@Component
class StatistikAustriaParser {

    /** 01 is food and non-alcoholic drinks. */
    private static final String FOOD = "VPICOICOP18-01";
    private static final String CODE_PREFIX = "VPICOICOP18-";
    private static final Pattern MONTH = Pattern.compile("VPIZR-(\\d{4})(0[1-9]|1[0-2])");
    private static final Pattern YEARLY_AVERAGE = Pattern.compile("VPIZR-\\d{4}");
    private static final Pattern INDEX_VALUE = Pattern.compile("\\d{1,5},\\d{1,5}");
    /** "01152   Butter (V)": the code again, and a mark for goods that are used up. */
    private static final Pattern GROUP_NAME = Pattern.compile("\\d+\\s++(?!\\(V\\)$)(.+?)(\\s*\\(V\\))?");

    List<MonthlyIndexDto> parseValues(String csv) {
        List<MonthlyIndexDto> monthlyIndexDtos = new ArrayList<>();
        for (List<String> row : foodRows(csv, "C-VPICOICOP18_5-0", "C-VPIZR-0", "F-VPIMZBM")) {
            String period = row.get(1);
            if (YEARLY_AVERAGE.matcher(period).matches()) {
                continue;
            }
            Matcher month = MONTH.matcher(period);
            if (!month.matches()) {
                throw new StatistikAustriaException("unreadable month '" + period + "' for " + row.getFirst());
            }
            if (!INDEX_VALUE.matcher(row.get(2)).matches()) {
                throw new StatistikAustriaException("unreadable value '" + row.get(2) + "' for " + row.getFirst()
                        + " in " + period);
            }
            monthlyIndexDtos.add(new MonthlyIndexDto(row.getFirst().substring(CODE_PREFIX.length()),
                    YearMonth.of(Integer.parseInt(month.group(1)), Integer.parseInt(month.group(2))),
                    new BigDecimal(row.get(2).replace(',', '.'))));
        }
        return monthlyIndexDtos;
    }

    List<PriceIndexGroupDto> parseGroups(String csv) {
        List<PriceIndexGroupDto> priceIndexGroupDtos = new ArrayList<>();
        for (List<String> row : foodRows(csv, "code", "name")) {
            Matcher name = GROUP_NAME.matcher(row.get(1).strip());
            if (!name.matches()) {
                throw new StatistikAustriaException("unreadable name '" + row.get(1) + "' for " + row.getFirst());
            }
            priceIndexGroupDtos.add(new PriceIndexGroupDto(row.getFirst().substring(CODE_PREFIX.length()), name.group(1)));
        }
        return priceIndexGroupDtos;
    }

    /** The named columns of every row whose first named column is a food group. */
    private static List<List<String>> foodRows(String csv, String... columns) {
        List<String> lines = csv.lines().toList();
        List<String> header = lines.isEmpty() ? List.of() : cells(lines.getFirst());
        List<Integer> positions = Arrays.stream(columns).map(header::indexOf).toList();
        if (positions.contains(-1)) {
            throw new StatistikAustriaException("the file needs the columns " + List.of(columns)
                    + " but starts with '" + shorten(lines.isEmpty() ? "" : lines.getFirst()) + "'");
        }
        List<List<String>> rows = new ArrayList<>();
        for (String line : lines.subList(1, lines.size())) {
            List<String> cells = cells(line);
            // A short row is only a problem if it is, or could be, a food row.
            if (cells.size() < header.size() && line.contains(FOOD)) {
                throw new StatistikAustriaException("incomplete row '" + shorten(line) + "'");
            }
            if (cells.size() >= header.size() && cells.get(positions.getFirst()).startsWith(FOOD)) {
                rows.add(positions.stream().map(cells::get).toList());
            }
        }
        return rows;
    }

    private static List<String> cells(String line) {
        return List.of(line.split(";", -1));
    }

    private static String shorten(String text) {
        return text.length() <= 100 ? text : text.substring(0, 100) + "...";
    }
}

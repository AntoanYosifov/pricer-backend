package com.antdevrealm.pricer_backend.trend.index;

import com.antdevrealm.pricer_backend.trend.dto.MonthlyIndexDto;
import com.antdevrealm.pricer_backend.trend.dto.PriceIndexGroupDto;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Types;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class PriceIndexStore {

    private final NamedParameterJdbcTemplate jdbc;

    public PriceIndexStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<YearMonth> findNewestMonth() {
        return Optional.ofNullable(jdbc.queryForObject("SELECT max(month) FROM price_index", Map.of(), LocalDate.class))
                .map(YearMonth::from);
    }

    public List<String> findCodesWithValues() {
        return jdbc.queryForList("""
                SELECT code FROM price_index_group g
                WHERE EXISTS (SELECT 1 FROM price_index i WHERE i.price_index_group_id = g.id)""", Map.of(), String.class);
    }

    /**
     * Replaces everything, because Statistik Austria revises earlier months. Fewer values than stored are refused: that
     * is a cut-off file, or one that starts later and would drop history.
     */
    @Transactional
    public void replaceAll(List<PriceIndexGroupDto> priceIndexGroupDtos, List<MonthlyIndexDto> monthlyIndexDtos) {
        Integer stored = jdbc.queryForObject("SELECT count(*) FROM price_index", Map.of(), Integer.class);
        if (stored != null && monthlyIndexDtos.size() < stored) {
            throw new IllegalStateException("the new price index has " + monthlyIndexDtos.size() + " values, but "
                    + stored + " are stored. They are kept. If the smaller file is right, empty price_index first");
        }
        jdbc.update("DELETE FROM price_index", Map.of());
        jdbc.update("DELETE FROM price_index_group", Map.of());
        jdbc.batchUpdate("INSERT INTO price_index_group (code, name) VALUES (:code, :name)", priceIndexGroupDtos.stream()
                .map(priceIndexGroupDto -> new MapSqlParameterSource("code", priceIndexGroupDto.code())
                        .addValue("name", priceIndexGroupDto.name()))
                .toArray(SqlParameterSource[]::new));
        // The subquery is null for an unknown group, so NOT NULL refuses the value instead of dropping it.
        jdbc.batchUpdate("""
                INSERT INTO price_index (price_index_group_id, month, index_value)
                VALUES ((SELECT id FROM price_index_group WHERE code = :groupCode), :month, :indexValue)""",
                monthlyIndexDtos.stream()
                        .map(monthlyIndexDto -> new MapSqlParameterSource("groupCode", monthlyIndexDto.groupCode())
                                .addValue("month", monthlyIndexDto.month().atDay(1), Types.DATE)
                                .addValue("indexValue", monthlyIndexDto.indexValue()))
                        .toArray(SqlParameterSource[]::new));
    }
}

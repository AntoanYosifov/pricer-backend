package com.antdevrealm.pricer_backend.trend.statistikaustria;

import com.antdevrealm.pricer_backend.trend.dto.MonthlyIndexDto;
import com.antdevrealm.pricer_backend.trend.dto.PriceIndexGroupDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The layout is the real files', the numbers are invented. */
class StatistikAustriaParserTest {

    private static final String VALUES_HEADER = "C-VPIZR-0;C-VPICOICOP18_5-0;F-VPIMZBM;F-VPIMZVM\r\n";
    private static final String GROUPS_HEADER = "code;name;FK;en_name\r\n";

    private final StatistikAustriaParser parser = new StatistikAustriaParser();

    @Test
    void aMonthlyFoodValueIsReadAsPublished() {
        assertThat(parser.parseValues(VALUES_HEADER + "VPIZR-202611;VPICOICOP18-01152;103,45000;99,10000\r\n"))
                .containsExactly(new MonthlyIndexDto("01152", YearMonth.of(2026, 11), new BigDecimal("103.45000")));
    }

    @Test
    void yearlyAveragesAndOtherGroupsAreLeftOut() {
        String csv = VALUES_HEADER + """
                VPIZR-2025;VPICOICOP18-01152;1,00000;1,00000
                VPIZR-202512;VPICOICOP18-0;2,00000;1,00000
                VPIZR-202512;VPICOICOP18-02;3,00000;1,00000
                VPIZR-202512;VPICOICOP18-SS010;4,00000;1,00000
                VPIZR-202512;VPICOICOP18-01;5,00000;1,00000
                """;

        assertThat(parser.parseValues(csv)).extracting(MonthlyIndexDto::groupCode).containsExactly("01");
    }

    @Test
    void columnsAreFoundByNameNotByPosition() {
        assertThat(parser.parseValues("F-VPIMZVM;F-VPIMZBM;C-VPICOICOP18_5-0;C-VPIZR-0\n9,0;7,5;VPICOICOP18-01;VPIZR-202101"))
                .containsExactly(new MonthlyIndexDto("01", YearMonth.of(2021, 1), new BigDecimal("7.5")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"VPIZR-202613;VPICOICOP18-01;1,0;1,0", "VPIZR-202600;VPICOICOP18-01;1,0;1,0",
            "Nov.26;VPICOICOP18-01;1,0;1,0", "VPIZR-202611;VPICOICOP18-01;;1,0", "VPIZR-202611;VPICOICOP18-01;1.0;1,0",
            "VPIZR-202611;VPICOICOP18-01;-1,0;1,0", "VPIZR-202611;VPICOICOP18-01;x;1,0", "VPIZR-202611;VPICOICOP18-01"})
    void anUnreadableFoodRowFailsTheFile(String row) {
        assertThatThrownBy(() -> parser.parseValues(VALUES_HEADER + row)).isInstanceOf(StatistikAustriaException.class);
    }

    @Test
    void anUnreadableRowOfAnotherGroupIsIgnored() {
        assertThat(parser.parseValues(VALUES_HEADER + "VPIZR-202611;VPICOICOP18-02;..;1,0\n\n")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "<!doctype html><html>404</html>", "C-VPIZR-0;C-VPICOICOP18_5-0;F-VPIMZVM"})
    void aFileWithoutTheNeededColumnsIsRefusedAndSaysWhich(String csv) {
        assertThatThrownBy(() -> parser.parseValues(csv)).isInstanceOf(StatistikAustriaException.class)
                .hasMessageContaining("F-VPIMZBM");
    }

    @Test
    void aGroupNameLosesItsCodeAndItsMark() {
        String csv = GROUPS_HEADER + """
                VPICOICOP18-01;01 NAHRUNGSMITTEL;VPICOICOP18-0;01 FOOD
                VPICOICOP18-01152;01152   Butter und andere Fettstoffe aus der Milch (V);VPICOICOP18-0115;Butter
                VPICOICOP18-02;02 ALKOHOL;VPICOICOP18-0;02 ALCOHOL
                """;

        assertThat(parser.parseGroups(csv)).containsExactly(new PriceIndexGroupDto("01", "NAHRUNGSMITTEL"),
                new PriceIndexGroupDto("01152", "Butter und andere Fettstoffe aus der Milch"));
    }

    @Test
    void aGroupWithoutANameFailsTheFile() {
        assertThatThrownBy(() -> parser.parseGroups(GROUPS_HEADER + "VPICOICOP18-01152;;x;y"))
                .isInstanceOf(StatistikAustriaException.class).hasMessageContaining("VPICOICOP18-01152");
    }

    // ---- adversarial additions (qa-tester, issue #66) ----

    @ParameterizedTest
    @ValueSource(strings = {"VPIZR-20261", "VPIZR-2026111", "VPIZR-2026-11", "VPIZR-202611x", "202611", "VPIZR-", ""})
    void anUnreadableMonthIsNeverSilentlySkipped(String month) {
        String good = "VPIZR-202610;VPICOICOP18-01;1,0;1,0\r\n";
        assertThat(parser.parseValues(VALUES_HEADER + good)).hasSize(1);

        assertThatThrownBy(() -> parser.parseValues(VALUES_HEADER + good + month + ";VPICOICOP18-01;1,0;1,0"))
                .isInstanceOf(StatistikAustriaException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"C-VPIZR-0", "C-VPICOICOP18_5-0", "F-VPIMZBM"})
    void eachMissingValueColumnIsNamed(String column) {
        String header = VALUES_HEADER.replace(column, "SOMETHING-ELSE");

        assertThatThrownBy(() -> parser.parseValues(header + "VPIZR-202611;VPICOICOP18-01;1,0;1,0"))
                .isInstanceOf(StatistikAustriaException.class).hasMessageContaining(column);
    }

    @ParameterizedTest
    @ValueSource(strings = {"code", "name"})
    void eachMissingGroupColumnIsNamed(String column) {
        String header = GROUPS_HEADER.replaceFirst("(^|;)" + column + ";", "$1something_else;");

        assertThatThrownBy(() -> parser.parseGroups(header + "VPICOICOP18-01;01 FOOD;x;y"))
                .isInstanceOf(StatistikAustriaException.class).hasMessageContaining(column);
    }

    @Test
    void onlyTheCodeInFrontAndTheTrailingMarkAreCutFromAName() {
        String csv = GROUPS_HEADER + """
                VPICOICOP18-01179;01179 Anderes Gemüse (ohne Kartoffeln) (V);x;y
                VPICOICOP18-01163;01163 Obst (V) und Nüsse;x;y
                VPICOICOP18-01111;01111 Reis (gekocht);x;y
                VPICOICOP18-01250;01250 Wasser mit 100 % Quelle (V);x;y
                """;

        assertThat(parser.parseGroups(csv)).extracting(PriceIndexGroupDto::name).containsExactly(
                "Anderes Gemüse (ohne Kartoffeln)", "Obst (V) und Nüsse", "Reis (gekocht)", "Wasser mit 100 % Quelle");
    }

    @ParameterizedTest
    @ValueSource(strings = {"01152", "01152   ", "01152 (V)", "   "})
    void aNameThatIsOnlyTheCodeOrTheMarkIsNoName(String name) {
        assertThatThrownBy(() -> parser.parseGroups(GROUPS_HEADER + "VPICOICOP18-01152;" + name + ";x;y"))
                .isInstanceOf(StatistikAustriaException.class).hasMessageContaining("VPICOICOP18-01152");
    }

    @Test
    void semicolonsAndLineBreaksInALaterColumnDoNotDisturbTheNames() {
        String csv = "code;name;de_desc\r\n"
                + "VPICOICOP18-01152;01152 Butter (V);\"Umfasst: Butter; Butterschmalz\r\nNicht: Margarine; Öl\"\r\n"
                + "VPICOICOP18-01145;01145 Käse (V);\r\n";

        assertThat(parser.parseGroups(csv)).containsExactly(new PriceIndexGroupDto("01152", "Butter"),
                new PriceIndexGroupDto("01145", "Käse"));
    }
}

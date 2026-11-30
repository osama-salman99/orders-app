package work.osmosis.ordersapp.extract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class MoneyRulesTest {

    @Test
    void aTotalPrintedInBoldWithNoCurrencyIsRead() {
        String text = "Sub-Totaal: 10,00 Ophalen bij een PostNL locatie (Ophalen\n"
                + "bij een PostNL locatie) 3,95 Totaal: *13,95* Uw bestelling is\nbetaald\n";
        assertEquals("€ 13,95", MoneyRules.findTotal(text));
    }

    @Test
    void aSubtotalInBoldIsNotTheTotal() {
        assertNull(MoneyRules.findTotal("Sub-Totaal: *10,00*\nVerzendkosten 3,95\n"));
    }

    @Test
    void aTotalWithItsCurrencyStillWins() {
        assertEquals("€ 20,00", MoneyRules.findTotal("Totaal: € 20,00\nTotaal: *13,95*\n"));
    }

    @Test
    void aTotalOverAThousandWithNoGroupingIsReadWhole() {
        // Some shops write the euros straight out; reading three digits would file this order at "€ 125".
        assertEquals("€ 1250.00", MoneyRules.findTotal("Acme Wall Mount 2.0\n€ 40.00\nDelivery Free\nTotal € 1250.00\n"));
        assertEquals("€ 1.250,00", MoneyRules.findTotal("Totaal € 1.250,00\n"));
    }
}

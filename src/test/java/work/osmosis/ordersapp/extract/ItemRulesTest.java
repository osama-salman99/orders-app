package work.osmosis.ordersapp.extract;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ItemRulesTest {

    @Test
    void itemsAreReadFromThePictureAndTheNameBelowIt() {
        String text = "[Ikea logo]\nItems purchased\nQuantity\nSubtotal\nSplit delivery\n1 / 2\n"
                + "[FJELLA]\nFJELLA\nlamp shade\n€ 10.00\n30 cm\nwhite\nArticle no : 123.456.78\nx 1\n€ 10.00\n"
                + "[STOLPA]\nSTOLPA\nstool\n€ 20.00\n";
        assertEquals("FJELLA lamp shade +1 more", ItemRules.find("Confirmation of your IKEA order", text));
    }

    @Test
    void aHeadingWithTheOrderNumberIntroducesTheItem() {
        String text = "Your order with order number 123456789\n"
                + "Acme Game Controller Midnight Blue (https://shop.example/p) 59.00\nTotal\n€ 59.00\n";
        assertEquals("Acme Game Controller Midnight Blue", ItemRules.find("Thank you", text));
    }

    @Test
    void aSizeWrittenWithAnXKeepsItsEnd() {
        String text = "Productomschrijving Aantal\nBOEKENKAST EIKEN OPEN 80X180\nArt nr: 1234567\nTotaal € 100,00\n";
        assertEquals("BOEKENKAST EIKEN OPEN 80X180", ItemRules.find("Bedankt voor je bestelling", text));
    }

    @Test
    void aPriceWrittenBeforeTheEuroSignIsNotAnItem() {
        String text = "Artikel overzicht\nARTIKEL MAAT KLEUR PRIJS\nHandschoenen\n1234.5.678\nM\nzwart 20,00 €\nTotaal 20,00 €\n";
        assertEquals("Handschoenen", ItemRules.find("Uw bestelling", text));
    }

    @Test
    void theNumberedPartsOfASplitOrderAreNotItems() {
        String text = "Details van de bestelling\nPakket 1\nBeschikbaar vanaf 3-4-2030\nVerkocht door Sportwinkel\n"
                + "Tennisballen set van 3\n€ 10,00\nHoeveelheid: 1\nMijn bestelling wijzigen of annuleren\n";
        assertEquals("Tennisballen set van 3", ItemRules.find("Orderbevestiging", text));
    }

    @Test
    void theShopsSalesCopyAfterTheNameIsLeftOut() {
        String text = "Je bestelling\nAcme Ventilator FX-1200 - Stille tafelventilator - Zomer Deal\nTotaal\n";
        assertEquals("Acme Ventilator FX-1200", ItemRules.find("Bedankt", text));
        assertEquals("ACME Smart Plug Mini 2.0", ItemRules.shortName("ACME Smart Plug Mini 2.0 | SP-10"));
        assertEquals("Acme Router AX100", ItemRules.shortName("Acme Router AX100"));
    }

    @Test
    void theContentsOfTheOrderIntroduceTheItems() {
        String text = "Ontvangen & Betaald Ingepakt\nVerzonden\nInhoud van uw bestelling\nOrdernr: 1234567\n"
                + "Notitieboek A5 Gelinieerd 2ST\n<https://shop.example/p/1>\n1x\n€ 5,00\n"
                + "Gelpennen Blauw 10ST\n<https://shop.example/p/2>\n1x\n€ 5,00\n"
                + "Sub-Totaal: 10,00 Ophalen bij een PostNL locatie 3,95 Totaal: *13,95*\n";
        assertEquals("Notitieboek A5 Gelinieerd 2ST +1 more",
                ItemRules.find("Uw bestelling is betaald (1234567)", text));
    }

    @Test
    void onlyTheLinkedNamesAreItemsWhenTheShopLinksThem() {
        // A shop that links each product and prints its specifications and services under it unlinked.
        String text = "You ordered this\n\n"
                + "Acme Television TV-55 (NL) (https://shop.example/a)\n"
                + "Screen: 55 inch | 4K | Energy label E | 120 Hz\n€ 800.00\n"
                + "Extra services\n\nConnect and place in the desired spot\n€ 25.00\n\n"
                + "Acme Soundbar SB-300 (https://shop.example/b)\n"
                + "Build quality: mid-range | 3.1 channels | Wireless subwoofer\n€ 350.00\n"
                + "Extra services\n\nConnect and place in the desired spot\n€ 25.00\nMount on the wall\n€ 10.00\n\n"
                + "Acme Wall Mount 2.0 (https://shop.example/c)\n"
                + "For screens from 32 to 65 inch\n€ 40.00\nDelivery Free\nTotal € 1250.00\n";
        assertEquals("Acme Television TV-55 (NL) +2 more", ItemRules.find("Your order is successful", text));
    }
}

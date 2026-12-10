package work.osmosis.ordersapp.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class Windows1252Test {

    @Test
    void aDashSentInTheWrongCharacterSetShowsAsADash() {
        assertThat(Windows1252.repaired("Your Replacement Has Shipped \u0096 RMA")).isEqualTo("Your Replacement Has Shipped \u2013 RMA");
        assertThat(Windows1252.repaired("\u0093Quoted\u0094 for \u008020")).isEqualTo("\u201cQuoted\u201d for \u20ac20");
    }

    @Test
    void codesWithNoMeaningAreDroppedAndNormalTextIsLeftAlone() {
        assertThat(Windows1252.repaired("a\u0081b")).isEqualTo("ab");
        assertThat(Windows1252.repaired("Caf\u00e9 \u2013 ok")).isEqualTo("Caf\u00e9 \u2013 ok");
        assertThat(Windows1252.repaired(null)).isNull();
    }

    @Test
    void anEmailGivesTheRepairedSubject() {
        ReceivedEmail email = new ReceivedEmail();
        email.refreshFrom("Shipped \u0096 now", "Shop", "shop@example.com", null, null, "x", "body \u0092s");
        assertThat(email.getSubject()).isEqualTo("Shipped \u2013 now");
        assertThat(email.getBodyText()).isEqualTo("body \u2019s");
    }
}

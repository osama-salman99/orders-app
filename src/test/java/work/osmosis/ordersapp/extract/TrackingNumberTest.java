package work.osmosis.ordersapp.extract;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TrackingNumberTest {

    /** The DHL app on the phone opens only links to DHL eCommerce's own address, never dhl.com. */
    @Test
    void dhlEcommerceParcelLinksToTheAddressTheDhlAppOpens() {
        TrackingNumber parcel = new TrackingNumber("DHL", "JVGL0000000000000000001");

        assertThat(parcel.trackingUrl("1234 ab"))
                .isEqualTo("https://my.dhlecommerce.nl/go-track-trace?pid=JVGL0000000000000000001&lang=en_NL&pc=1234AB");
        assertThat(parcel.trackingUrl())
                .isEqualTo("https://my.dhlecommerce.nl/go-track-trace?pid=JVGL0000000000000000001&lang=en_NL");
    }

    /** Other DHL numbers (an Express waybill) are not DHL eCommerce's, so they keep DHL's world page. */
    @Test
    void otherDhlNumbersKeepDhlsWorldPage() {
        assertThat(new TrackingNumber("DHL", "1234567890").trackingUrl("1234AB"))
                .isEqualTo("https://www.dhl.com/nl-nl/home/tracking.html?tracking-id=1234567890");
    }
}

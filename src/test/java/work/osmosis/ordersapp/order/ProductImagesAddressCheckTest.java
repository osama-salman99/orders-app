package work.osmosis.ordersapp.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import org.junit.jupiter.api.Test;

/** Only public web addresses are fetched: never this server, its network, the cloud's metadata or anything private. */
class ProductImagesAddressCheckTest {

    @Test
    void privateAndOddAddressesAreRefused() {
        for (String link : new String[] {"http://127.0.0.1/a.png", "http://localhost/a.png", "http://10.0.0.5/a.png",
                "http://192.168.0.1/a.png", "http://172.16.0.1/a.png", "http://169.254.169.254/latest/meta-data",
                "http://0.0.0.0/a.png", "http://[::1]/a.png", "http://[fd12::1]/a.png",
                "http://[::ffff:10.0.0.1]/a.png", "file:///etc/passwd", "ftp://shop.example/a.png",
                "https://user:pw@8.8.8.8/a.png", "https://8.8.8.8:8250/a.png"}) {
            assertThatThrownBy(() -> ProductImages.check(link)).as(link).isInstanceOf(IOException.class);
        }
    }

    @Test
    void numbersWrittenWithLeadingZerosAreNotTakenForPublicAddresses() {
        // Java reads 0177.0.0.1 with a decimal 177, curl as the octal 127.0.0.1: this server itself.
        for (String link : new String[] {"http://0177.0.0.1/", "http://012.77.0.1/", "http://0x7f.0.0.1/",
                "http://127.000.000.001/", "http://[::7f00:1]/", "http://[::a4d:1]/"}) {
            assertThatThrownBy(() -> ProductImages.check(link)).as(link).isInstanceOf(IOException.class);
        }
    }

    @Test
    void aPublicAddressIsVisitedAtTheAddressThatWasChecked() throws Exception {
        assertThat(ProductImages.check("https://8.8.8.8/picture.jpg").address().getHostAddress()).isEqualTo("8.8.8.8");
        assertThat(ProductImages.isPublic(InetAddress.getByName("8.8.8.8"))).isTrue();
        assertThat(ProductImages.isPublic(InetAddress.getByName("2a00:1450::2004"))).isTrue();
        assertThat(ProductImages.isPublic(InetAddress.getByAddress(new byte[] {100, 100, 100, 100}))).isFalse();
        assertThat(ProductImages.isPublic(InetAddress.getByAddress(new byte[] {100, 64, 0, 1}))).isFalse();
    }
}

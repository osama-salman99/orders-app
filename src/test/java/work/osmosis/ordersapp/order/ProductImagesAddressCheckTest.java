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
    void anIpv4AddressWrappedInAnIpv6OneIsJudgedByWhatItWraps() throws Exception {
        // This server, the home tunnel, a home network and the cloud's metadata, each written inside an IPv6 address
        // (translation 64:ff9b::, 6to4 2002::), then the dead Teredo tunnel and the documentation range.
        for (String a : new String[] {"64:ff9b::7f00:1", "64:ff9b::a4d:1", "64:ff9b::a9fe:a9fe", "64:ff9b:1::808:808",
                "2002:7f00:1::1", "2002:c0a8:1::1", "2002:a9fe:a9fe::", "2001:0:4136:e378:8000:63bf:3fff:fdd2",
                "2001:db8::1"}) {
            assertThat(ProductImages.isPublic(InetAddress.getByName(a))).as(a).isFalse();
        }
        assertThatThrownBy(() -> ProductImages.check("http://[64:ff9b::7f00:1]/")).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> ProductImages.check("http://[2002:7f00:1::1]/")).isInstanceOf(IOException.class);
        // The same wrappers around a public address stay usable, and so does ordinary IPv6.
        assertThat(ProductImages.isPublic(InetAddress.getByName("64:ff9b::808:808"))).isTrue();
        assertThat(ProductImages.isPublic(InetAddress.getByName("2002:808:808::1"))).isTrue();
        assertThat(ProductImages.isPublic(InetAddress.getByName("2a00:1450::2004"))).isTrue();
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

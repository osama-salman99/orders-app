package work.osmosis.ordersapp;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The app as the owner meets it: a fake osmosis-auth checks each cookie's signature with {@link #KEY}, as the
 * real one does, and answers the owner's as the owner. The app itself holds no key. Shared by the tests that
 * need the owner, so they run on one started app.
 */
@SpringBootTest(properties = {"management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:orders-owner-test", "spring.datasource.username=sa",
        "spring.datasource.password=", "orders.ingest-token=owner-test-ingest",
        "orders.archive-dir=build/test-data/owner/archive", "orders.image-dir=build/test-data/owner/images",
        "orders.marks-file=build/test-data/owner/reader-marks.json"})
@AutoConfigureMockMvc
abstract class AsTheOwner {

    /** The contract's test key, owner {@code owner}, and its valid v1 cookie (expires in 2100). */
    static final String KEY = "test-signing-key-0123456789";
    static final String OWNER_VECTOR =
            "b3duZXI6NDEwMjQ0NDgwMDo0N2RlODcxNDA1MmFlN2VmMzgxMWQ1M2YwMWQ1ZmRmMWMyNGE1ZDc0MThjZjBmYmEzYWFjMTMyNjg5NjFjNzNh";
    static final FakeAuthServer AUTH = FakeAuthServer.start(KEY);

    @DynamicPropertySource
    static void lookup(DynamicPropertyRegistry registry) {
        registry.add("osmosis.auth.lookup-url", AUTH::url);
    }
}

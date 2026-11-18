package work.osmosis.ordersapp.web;

import java.time.Duration;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * The page's font, kept by the phone for a year, as Care and the sign-in pages keep theirs: the file name carries
 * the start of the font's checksum, so a new font gets a new address and is never confused with the old one.
 * Without this the 90 KB font was fetched again on every open.
 */
@Configuration
class Fonts implements WebMvcConfigurer {

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/fonts/**")
                .addResourceLocations("classpath:/static/fonts/")
                .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable());
    }
}

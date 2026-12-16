package com.li.lipicturecloud.config;

import cn.dev33.satoken.config.SaTokenConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.web.ServerProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.web.server.Cookie;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class SessionCookieConfigTest {

    @Test
    void loginCookieAndIdleSessionLastThirtyDays() throws IOException {
        Binder binder = configuration(new MockEnvironment(), "application.yaml");
        assertThat(sessionCookie(binder).getMaxAge()).isEqualTo(Duration.ofDays(30));
        assertThat(binder.bind("spring.session.timeout", Duration.class).get()).isEqualTo(Duration.ofDays(30));
    }

    @Test
    void obsoleteSpringSessionPropertiesAreAbsent() throws IOException {
        Binder binder = configuration(new MockEnvironment(), "application.yaml");
        assertThat(binder.bind("spring.session.cookie", Bindable.mapOf(String.class, Object.class)).isBound()).isFalse();
        assertThat(binder.bind("spring.session.store-type", String.class).isBound()).isFalse();
    }

    @Test
    void eachLoginHasItsOwnThirtyDayHttpOnlyToken() throws IOException {
        Binder binder = configuration(new MockEnvironment(), "application.yaml");
        SaTokenConfig token = binder.bindOrCreate("sa-token", SaTokenConfig.class);
        assertThat(token.getTimeout()).isEqualTo(2_592_000);
        assertThat(token.getActiveTimeout()).isEqualTo(-1);
        assertThat(token.getIsReadCookie()).isTrue();
        assertThat(token.getCookie().getHttpOnly()).isTrue();
        assertThat(token.getCookie().getSameSite()).isEqualTo("Lax");
        assertThat(token.getCookie().getPath()).isEqualTo("/api");
        assertThat(token.getIsShare()).isFalse();
    }

    @Test
    void productionSecuresBothCookiesByDefault() throws IOException {
        Binder binder = configuration(new MockEnvironment(), "application-prod.yaml", "application.yaml");
        Cookie session = sessionCookie(binder);
        assertThat(session.getSecure()).isTrue();
        assertThat(session.getHttpOnly()).isTrue();
        assertThat(session.getSameSite()).isEqualTo(Cookie.SameSite.LAX);
        assertThat(binder.bindOrCreate("sa-token", SaTokenConfig.class).getCookie().getSecure()).isTrue();
        assertThat(session.getMaxAge()).isEqualTo(Duration.ofDays(30));
    }

    @Test
    void productionUsesTheSameSecureSwitchForBothCookies() throws IOException {
        var environment = new MockEnvironment().withProperty("SESSION_COOKIE_SECURE", "false");
        Binder binder = configuration(environment, "application-prod.yaml", "application.yaml");
        assertThat(sessionCookie(binder).getSecure()).isFalse();
        assertThat(binder.bindOrCreate("sa-token", SaTokenConfig.class).getCookie().getSecure()).isFalse();
    }

    private Cookie sessionCookie(Binder binder) {
        return binder.bind("server", ServerProperties.class).get().getServlet().getSession().getCookie();
    }

    private Binder configuration(MockEnvironment environment, String... files) throws IOException {
        var loader = new YamlPropertySourceLoader();
        for (String file : files) {
            for (var source : loader.load(file, new ClassPathResource(file))) {
                environment.getPropertySources().addLast(source);
            }
        }
        return Binder.get(environment);
    }
}

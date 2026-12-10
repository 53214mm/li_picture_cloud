package com.li.lipicturecloud.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RecallApiKeyResolutionTest {

    private static String resolve(Map<String, Object> overrides) throws IOException {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yaml"))
                .forEach(source -> env.getPropertySources().addLast(source));
        env.getPropertySources().addFirst(new MapPropertySource("test", overrides));
        return env.getProperty("app.recall.api-key");
    }

    @Test
    void fallsBackToLocalDashScopeKeyWhenEnvironmentVariableIsAbsent() throws IOException {
        assertThat(resolve(Map.of("spring.ai.dashscope.api-key", "sk-local"))).isEqualTo("sk-local");
    }

    @Test
    void environmentVariableStillWins() throws IOException {
        assertThat(resolve(Map.of("DASHSCOPE_API_KEY", "sk-env", "spring.ai.dashscope.api-key", "sk-local")))
                .isEqualTo("sk-env");
    }

    @Test
    void emptyWhenNeitherIsConfigured() throws IOException {
        assertThat(resolve(Map.of())).isEmpty();
    }
}

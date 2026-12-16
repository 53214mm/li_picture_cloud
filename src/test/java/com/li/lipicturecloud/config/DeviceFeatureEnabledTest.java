package com.li.lipicturecloud.config;

import com.li.lipicturecloud.application.device.DeviceIngestGate;
import org.junit.jupiter.api.Test;
import com.li.lipicturecloud.application.recall.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"app.device.enabled=true",
        "spring.datasource.url=jdbc:h2:mem:device_enabled;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"})
@ActiveProfiles("test")
class DeviceFeatureEnabledTest {
    @MockitoBean UnderstandingModel model;
    @MockitoBean RecallEmbedder embedder;
    @MockitoBean RecallQuota quota;
    @MockitoBean RecallIndex index;
    @Autowired WebApplicationContext context;
    @Autowired DeviceProperties properties;
    @Autowired FilterRegistrationBean<DeviceIngestGate> gate;

    @Test void gateRunsFirstAndOnlyOnAssets() {
        assertThat(gate.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE);
        assertThat(gate.getUrlPatterns()).containsExactly("/device/assets");
    }

    @Test void usesDefaultDeviceSettingsWhenOnlyEnabled() {
        assertThat(properties.maxBodyBytes()).isEqualTo(2097152);
        assertThat(properties.ingestConcurrency()).isEqualTo(2);
        assertThat(properties.pairingTtl().toSeconds()).isEqualTo(600);
    }

    @Test void enablesOnlyExpectedDeviceRoutes() throws Exception {
        var api = MockMvcBuilders.webAppContextSetup(context).build();
        api.perform(get("/device/me").accept("application/json")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("DEVICE_UNAUTHORIZED"));
        api.perform(post("/device/pairings/demo/approve")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("NOT_LOGGED_IN"));
        api.perform(get("/devices").accept("application/json")).andExpect(status().isUnauthorized());
    }
}

package com.li.lipicturecloud.config;

import org.junit.jupiter.api.Test;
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
    @Autowired WebApplicationContext context;
    @Autowired DeviceProperties properties;

    @Test void enablesOnlyExpectedDeviceRoutes() throws Exception {
        assertThat(properties.maxBodyBytes()).isEqualTo(2097152);
        assertThat(properties.ingestConcurrency()).isEqualTo(4);
        assertThat(properties.pairingTtl().toSeconds()).isEqualTo(600);
        var api = MockMvcBuilders.webAppContextSetup(context).build();
        api.perform(get("/device/me").accept("application/json")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("DEVICE_UNAUTHORIZED"));
        api.perform(post("/device/pairings/demo/approve")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("NOT_LOGGED_IN"));
        api.perform(get("/devices").accept("application/json")).andExpect(status().isUnauthorized());
    }
}

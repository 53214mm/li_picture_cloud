package com.li.lipicturecloud.config;

import com.li.lipicturecloud.aop.DeviceTokenInterceptor;
import com.li.lipicturecloud.controller.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties =
        "spring.datasource.url=jdbc:h2:mem:device_disabled;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@ActiveProfiles("test")
class DeviceFeatureSwitchTest {
    @Autowired WebApplicationContext context;

    @Test void deviceEndpointsAreAbsentWhenDisabled() throws Exception {
        assertThat(context.containsBean("deviceIngestGate")).isFalse();
        for (Class<?> type : new Class<?>[]{DevicePairingController.class, DeviceTokenInterceptor.class,
                DeviceController.class, DeviceManageController.class, DeviceApiAdvice.class})
            assertThat(context.getBeansOfType(type)).isEmpty();
        var api = MockMvcBuilders.webAppContextSetup(context).build();
        api.perform(get("/device/me").accept("application/json")).andExpect(status().isNotFound());
        api.perform(delete("/device/assets/8")).andExpect(status().isNotFound());
        api.perform(get("/devices").accept("application/json")).andExpect(status().isNotFound());
        api.perform(post("/device/pairings")).andExpect(status().isNotFound());
        api.perform(post("/device/pairings/demo/approve")).andExpect(status().isNotFound());
        api.perform(get("/devices/1")).andExpect(status().isNotFound());
    }
}

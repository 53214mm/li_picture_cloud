package com.li.lipicturecloud.config;

import com.li.lipicturecloud.aop.DeviceTokenInterceptor;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.recall.*;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Instant;
import java.util.*;
import static org.mockito.Mockito.*;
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

    @Test void disabledLookupHidesEvenReadyDeviceRows() {
        var assets = mock(AssetRepository.class);
        var visibility = new RecallConfiguration.Enabled().recallVisibility(assets, null, null,
                context.getBeanProvider(DeviceSourceLookup.class));
        var ids = List.of(1L);
        var old = new RecallSearch("old",9,"query", Instant.EPOCH, RecallSearch.View.ONE,ids,Map.of(),Map.of(1L,2L),0);
        when(assets.existingReadySegments(List.of(2L))).thenReturn(Set.of(2L));
        when(assets.findByIds(ids)).thenReturn(List.of(new Asset(1,AssetKind.IMAGE,AssetOrigin.DEVICE,
                9,null,null,3L,"hash","file",Instant.EPOCH,1,1,AssetStatus.READY,null,0,Instant.EPOCH,null,null,null)));
        ReflectionTestUtils.invokeMethod(visibility, "currentSegments", old, new RecallScope(9,List.of()), ids);
        verify(assets).findSegmentsByIds(List.of());
    }

    @Test void deviceEndpointsAreAbsentWhenDisabled() throws Exception {
        assertThat(context.getBeansOfType(DeviceSourceLookup.class)).isEmpty();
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

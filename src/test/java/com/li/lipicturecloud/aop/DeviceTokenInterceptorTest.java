package com.li.lipicturecloud.aop;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.device.DeviceAssetIngestService;
import com.li.lipicturecloud.application.device.DeviceAssetDeletionService;
import com.li.lipicturecloud.application.device.DeviceSourceService;
import com.li.lipicturecloud.application.device.DeviceTokens;
import com.li.lipicturecloud.controller.DeviceController;
import com.li.lipicturecloud.domain.device.*;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.time.*;
import java.util.Optional;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class DeviceTokenInterceptorTest {
    final DeviceRepository devices = mock(DeviceRepository.class);
    final Instant now = Instant.parse("2026-12-16T00:00:00Z");
    final DeviceTokenInterceptor interceptor = new DeviceTokenInterceptor(devices, Clock.fixed(now, ZoneOffset.UTC), new ObjectMapper());
    final org.springframework.test.web.servlet.MockMvc api = MockMvcBuilders
            .standaloneSetup(new DeviceController(mock(DeviceSourceService.class), mock(DeviceAssetIngestService.class),
                    mock(DeviceAssetDeletionService.class)))
            .addInterceptors(interceptor).build();

    private ResultActions call(String header) throws Exception {
        return api.perform(get("/device/me").accept("application/json").header("Authorization",header).param("deviceId","99"));
    }

    private void device(DeviceStatus status) {
        when(devices.findByTokenHash(DeviceTokens.sha256Hex("fixture")))
                .thenReturn(Optional.of(new Device(5,7,"test",status,null,now)));
    }

    @Test void deleteRequiresAnActiveDeviceToken() throws Exception {
        api.perform(delete("/device/assets/8").sessionAttr("user_login", 7L))
                .andExpect(status().isUnauthorized());
        device(DeviceStatus.REVOKED);
        api.perform(delete("/device/assets/8").header("Authorization","Device fixture"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.message").value("DEVICE_REVOKED"));
    }

    @Test void missingHeaderIs401Unauthorized() throws Exception {
        api.perform(get("/device/me").accept("application/json")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("DEVICE_UNAUTHORIZED"));
    }

    @Test void wrongSchemeIs401() throws Exception {
        call("Bearer fixture").andExpect(status().isUnauthorized());
        verifyNoInteractions(devices);
    }

    @Test void unknownTokenIs401() throws Exception {
        call("Device invalid").andExpect(status().isUnauthorized());
    }

    @Test void revokedDeviceIs401Revoked() throws Exception {
        device(DeviceStatus.REVOKED);
        call("Device fixture").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("DEVICE_REVOKED"));
        verify(devices, never()).touch(anyLong(), any());
    }

    @Test void activeDeviceReachesControllerWithContext() throws Exception {
        device(DeviceStatus.ACTIVE);
        call("Device fixture").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deviceId").value(5)).andExpect(jsonPath("$.data.boundUserId").value(7))
                .andExpect(jsonPath("$.data.quotaLeftToday").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.tokenHash").doesNotHaveJsonPath());
    }

    @Test void sessionAloneCannotCallDeviceApi() throws Exception {
        api.perform(get("/device/me").accept("application/json").cookie(new Cookie("SESSION","fixture"))).andExpect(status().isUnauthorized());
    }

    @Test void touchesLastSeen() throws Exception {
        device(DeviceStatus.ACTIVE);
        call("Device fixture").andExpect(status().isOk());
        verify(devices).touch(5,now);
    }
}

package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.application.device.*;
import com.li.lipicturecloud.exception.*;
import com.li.lipicturecloud.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.Optional;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class DevicePairingControllerTest {
    final UserService users = mock(UserService.class);
    final DevicePairingService service = mock(DevicePairingService.class);
    final org.springframework.test.web.servlet.MockMvc api = MockMvcBuilders
            .standaloneSetup(new DevicePairingController(service, users))
            .setControllerAdvice(new DeviceApiAdvice(), new GlobalExceptionHandler()).build();

    private org.springframework.test.web.servlet.ResultActions token() throws Exception {
        return api.perform(post("/device/pairings/demo/token").contentType("application/json")
                .content("{\"pollSecret\":\"fixture\"}"));
    }

    @Test void pendingIs202() throws Exception {
        when(service.poll("demo","fixture")).thenReturn(Optional.empty());
        token().andExpect(status().isAccepted()).andExpect(jsonPath("$.data.status").value("PENDING"));
    }

    @Test void issuedIs200() throws Exception {
        when(service.poll("demo","fixture")).thenReturn(Optional.of(new DevicePairingService.Issued(5,"test-only-token",7)));
        token().andExpect(status().isOk()).andExpect(jsonPath("$.data.boundUserId").value(7))
                .andExpect(jsonPath("$.data.deviceId").value(5));
    }

    @Test void goneIs410WithCode() throws Exception {
        when(service.poll("demo","fixture")).thenThrow(new DeviceApiException(HttpStatus.GONE,"PAIRING_GONE"));
        token().andExpect(status().isGone()).andExpect(jsonPath("$.message").value("PAIRING_GONE"))
                .andExpect(jsonPath("$.code").value(41000));
    }

    @Test void approveRequiresLogin() throws Exception {
        when(users.getLoginUser(any())).thenThrow(new BusinessException(ErrorCode.NOT_LOGIN_ERROR));
        api.perform(post("/device/pairings/demo/approve")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test void createUsesForwardedClientAddress() throws Exception {
        when(service.create("laptop", "192.0.2.1")).thenReturn(new DevicePairingService.Created("demo","fixture","fixture",600));
        api.perform(post("/device/pairings").contentType("application/json").header("X-Real-IP","192.0.2.1")
                .content("{\"deviceName\":\"laptop\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.expiresIn").value(600));
    }
}

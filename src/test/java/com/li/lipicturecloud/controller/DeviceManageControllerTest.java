package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.domain.device.*;
import com.li.lipicturecloud.exception.*;
import com.li.lipicturecloud.model.vo.UserVO;
import com.li.lipicturecloud.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class DeviceManageControllerTest {
    final UserService users = mock(UserService.class);
    final DeviceRepository devices = mock(DeviceRepository.class);
    final org.springframework.test.web.servlet.MockMvc api = MockMvcBuilders
            .standaloneSetup(new DeviceManageController(devices, users))
            .setControllerAdvice(new DeviceApiAdvice(), new GlobalExceptionHandler()).build();

    @Test void listsOnlyCurrentUsersDevices() throws Exception {
        var user = new UserVO();
        user.setId(7L);
        when(users.getLoginUser(any())).thenReturn(user);
        when(devices.listByUser(7)).thenReturn(List.of(new Device(5,7,"test",DeviceStatus.ACTIVE,null,Instant.EPOCH)));
        api.perform(get("/devices").accept("application/json").param("userId","8")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(5))
                .andExpect(jsonPath("$.data[0].userId").doesNotHaveJsonPath());
        verify(devices).listByUser(7);
    }

    @Test void notLoggedInIs401() throws Exception {
        when(users.getLoginUser(any())).thenThrow(new BusinessException(ErrorCode.NOT_LOGIN_ERROR));
        api.perform(get("/devices").accept("application/json")).andExpect(status().isUnauthorized());
    }

    @Test void deviceTokenAloneCannotListDevices() throws Exception {
        when(users.getLoginUser(any())).thenThrow(new BusinessException(ErrorCode.NOT_LOGIN_ERROR));
        api.perform(get("/devices").accept("application/json").header("Authorization","Device fixture")).andExpect(status().isUnauthorized());
        verifyNoInteractions(devices);
    }
}

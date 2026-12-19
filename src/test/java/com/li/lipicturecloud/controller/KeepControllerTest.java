package com.li.lipicturecloud.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.device.*;
import com.li.lipicturecloud.application.keep.*;
import com.li.lipicturecloud.exception.*;
import com.li.lipicturecloud.model.vo.UserVO;
import com.li.lipicturecloud.service.UserService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.boot.test.system.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(OutputCaptureExtension.class)
class KeepControllerTest {
    final UserService users=mock(UserService.class);
    final DesktopCaller caller=mock(DesktopCaller.class);
    final KeepService service=mock(KeepService.class);
    final DesktopContext who=new DesktopContext(9,11);
    final String path="/recall/keeps/7";
    final KeepView data=new KeepView("7","private-query",Instant.EPOCH,"private-note","9007199254740993");
    MockMvc api;

    @BeforeEach void init() {
        var u=new UserVO();u.setId(9L);
        when(users.getLoginUser(any())).thenReturn(u);
        when(caller.resolve("dummy-device",9)).thenReturn(Optional.of(who));
        api=MockMvcBuilders.standaloneSetup(new KeepController(users,caller,service,new ObjectMapper()))
                .setControllerAdvice(new KeepApiAdvice()).build();
    }
    ResultActions perform(MockHttpServletRequestBuilder r) throws Exception {
        return api.perform(r.header("X-LPC-Device","dummy-device").contentType("application/json"))
                .andExpect(header().string("Cache-Control","no-store"));
    }
    @Test void noSessionBeforeJson() throws Exception {
        when(users.getLoginUser(any())).thenThrow(new BusinessException(ErrorCode.NOT_LOGIN_ERROR));
        perform(put(path).content("{")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40100)).andExpect(jsonPath("$.message").value("NOT_LOGGED_IN"));
        verifyNoInteractions(caller,service);
    }
    @Test void noDeviceBeforeInvalidBodyOrId() throws Exception {
        for (var req:List.of(put("/recall/keeps/bad").content("{"),patch(path).content("{"),delete(path))) {
            api.perform(req).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(40400))
                    .andExpect(jsonPath("$.message").value("NOT_FOUND")).andExpect(header().string("Cache-Control","no-store"));
        }
        verifyNoInteractions(service);
    }
    @ParameterizedTest @ValueSource(strings={"0","01","-1","1.0","9223372036854775808"})
    void invalidIds(String id) throws Exception {
        perform(delete(path).param("rev",id)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(40000));
        perform(delete("/recall/keeps/"+id).param("rev","1")).andExpect(status().isBadRequest());
    }
    @ParameterizedTest @ValueSource(strings={"{","{}","[]","{\"note\":1,\"rev\":\"3\"}","{\"rev\":\"3\"}","{\"note\":null,\"rev\":3}"})
    void invalidPatch(String body) throws Exception {
        perform(patch(path).content(body)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("BAD_REQUEST"));
    }
    @Test void noteAbsentVsNull() throws Exception {
        when(service.keep(eq(who),eq(7L),eq("s"),any(),any())).thenReturn(data);
        perform(put(path).content("{\"searchId\":\"s\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.rev").isString())
                .andExpect(jsonPath("$.data.assetId").isString());
        verify(service).keep(who,7,"s",NoteChange.absent(),OptionalLong.empty());
        perform(put(path).content("{\"searchId\":\"s\",\"note\":null,\"rev\":\"5\"}")).andExpect(status().isOk());
        verify(service).keep(who,7,"s",NoteChange.of(null),OptionalLong.of(5));
    }
    @Test void patchAndDelete() throws Exception {
        perform(patch(path).content("{\"note\":null,\"rev\":\"7\"}")).andExpect(status().isOk());
        verify(service).editNote(who,7,null,7);
        perform(delete(path).param("rev","7")).andExpect(status().isOk()).andExpect(jsonPath("$.data").value(true));
        verify(service).unkeep(who,7,7);
    }
    @ParameterizedTest @CsvSource({"404,SEARCH_EXPIRED","409,KEEP_CHANGED","429,KEEP_DAILY_LIMIT","503,RETRY_LATER"})
    void serviceErrors(int code,String message) throws Exception {
        when(service.keep(any(),anyLong(),any(),any(),any())).thenThrow(new KeepApiException(code,message,code==409?data:null));
        var res=perform(put(path).content("{\"searchId\":\"s\"}")).andExpect(status().is(code))
                .andExpect(jsonPath("$.code").value(code*100)).andExpect(jsonPath("$.message").value(message));
        if(code==409) res.andExpect(jsonPath("$.data.note").value(data.note()));
    }
    @Test void logsNeverContainNoteQueryOrToken(CapturedOutput output) throws Exception {
        when(service.keep(any(),anyLong(),any(),any(),any())).thenThrow(new IllegalStateException("private-note private-query dummy-device"));
        perform(put(path).content("{\"searchId\":\"s\",\"note\":\"private-note\"}"))
                .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.message").value("INTERNAL"));
        assertThat(output.getAll()).doesNotContain("private-note","private-query","dummy-device");
    }
}

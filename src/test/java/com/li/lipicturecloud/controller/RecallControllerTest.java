package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.application.device.DesktopCaller;
import com.li.lipicturecloud.application.device.DesktopContext;
import com.li.lipicturecloud.config.RecallProperties;
import com.li.lipicturecloud.exception.*;
import com.li.lipicturecloud.manager.auth.SpaceAuthorizationAccessService;
import com.li.lipicturecloud.model.vo.UserVO;
import com.li.lipicturecloud.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class RecallControllerTest {
    @Test void deviceIdIsLosslessAndCloudFieldsAreExplicitNulls() throws Exception {
        enable();
        var builder = new org.springframework.http.converter.json.Jackson2ObjectMapperBuilder();
        new com.li.lipicturecloud.config.JacksonConfig().longToStringCustomizer().customize(builder);
        var api = MockMvcBuilders.standaloneSetup(controller).setMessageConverters(
                new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter(builder.build())).build();
        var device = new RecallResultItem(1,"DEVICE",null,null,1,1,null,"a","b","IMAGE",null,List.of(),0,
                9007199254740993L,"笔记本","PAUSED");
        var cloud = new RecallResultItem(2,"CLOUD",3L,null,1,1,null,"a","b","IMAGE",null,List.of(),0);
        when(service.get(7,"s","one",0)).thenReturn(new RecallSearchService.Results(
                List.of(device,cloud),2,2,true,0,null,false,null,false));
        api.perform(get("/recall/searches/s"))
                .andExpect(jsonPath("$.data.items[0].deviceId").isString())
                .andExpect(jsonPath("$.data.items[0].deviceId").value("9007199254740993"))
                .andExpect(jsonPath("$.data.items[0].deviceName").value("笔记本"))
                .andExpect(jsonPath("$.data.items[0].sourceStatus").value("PAUSED"))
                .andExpect(jsonPath("$.data.items[1].deviceId").hasJsonPath())
                .andExpect(jsonPath("$.data.items[1].deviceName").hasJsonPath())
                .andExpect(jsonPath("$.data.items[1].sourceStatus").hasJsonPath())
                .andExpect(jsonPath("$.data.items[1].deviceId").doesNotExist())
                .andExpect(jsonPath("$.data.items[1].deviceName").doesNotExist())
                .andExpect(jsonPath("$.data.items[1].sourceStatus").doesNotExist());
    }
    final RecallProperties config=mock(RecallProperties.class);
    final UserService users=mock(UserService.class);
    final RecallSearchService service=mock(RecallSearchService.class);
    @SuppressWarnings("unchecked")
    final ObjectProvider<RecallSearchService> provider=mock(ObjectProvider.class);
    final RecallController controller=new RecallController(config,mock(RecallAssets.class),users,mock(SpaceAuthorizationAccessService.class),provider,mock(com.li.lipicturecloud.application.document.DocumentService.class));
    void enable() {
        when(config.enabled()).thenReturn(true);
        var user=new UserVO(); user.setId(7L);
        when(users.getLoginUser(any())).thenReturn(user);
        when(provider.getObject()).thenReturn(service);
    }
    @Test void bindsCursorAndViewOnActualHttpRoute() throws Exception {
        enable();
        var api=MockMvcBuilders.standaloneSetup(controller).build();
        when(service.get(7,"s","many",12)).thenReturn(new RecallSearchService.Results(List.of(),12,26,true,0,null,true,24,false));
        api.perform(get("/recall/searches/s").accept(org.springframework.http.MediaType.APPLICATION_JSON).param("view","many").param("cursor","12"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.hasMore").value(true))
                .andExpect(jsonPath("$.data.totalCount").value(26)).andExpect(jsonPath("$.data.nextCursor").value(24));
        api.perform(get("/recall/searches/s"));
        verify(service).get(7,"s","one",0);
    }
    @Test void preservesOwnershipAndValidationErrors() {
        enable();
        var req=mock(HttpServletRequest.class);
        when(service.get(7,"foreign","many",0)).thenThrow(new BusinessException(ErrorCode.NOT_FOUND_ERROR,"不存在"));
        when(service.get(7,"s","bad",0)).thenThrow(new BusinessException(ErrorCode.PARAMS_ERROR,"视图应为 one 或 many"));
        assertThatThrownBy(()->controller.get("foreign","many",0,req)).hasMessage("不存在");
        assertThatThrownBy(()->controller.get("s","bad",0,req)).isInstanceOf(BusinessException.class);
    }
    @Test void disabledFeatureRejectsAllThreeRoutesBeforeLoginOrStore() {
        var req=mock(HttpServletRequest.class);
        assertThatThrownBy(()->controller.retry(1,req)).hasMessage("找图功能暂未开启");
        assertThatThrownBy(()->controller.create(new RecallController.SearchRequest("图"),req)).hasMessage("找图功能暂未开启");
        assertThatThrownBy(()->controller.get("s","one",0,req)).hasMessage("找图功能暂未开启");
        verifyNoInteractions(users,provider,mock(com.li.lipicturecloud.application.document.DocumentService.class));
    }

    @Test void webAndUnverifiedDevicesNeverSeeKept() throws Exception {
        enable();
        var caller = mock(DesktopCaller.class);
        controller.setDesktopCaller(caller);
        var api = MockMvcBuilders.standaloneSetup(controller).build();
        var plain = new RecallSearchService.Results(List.of(),0,0,true,0,null,null,null,false);
        when(service.get(7,"s","one",0)).thenReturn(plain);
        api.perform(get("/recall/searches/s").accept("application/json"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.kept").doesNotHaveJsonPath());
        verifyNoInteractions(caller);
        api.perform(get("/recall/searches/s").accept("application/json").header("X-LPC-Device","invalid"))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.kept").doesNotHaveJsonPath());
        api.perform(post("/recall/searches").accept("application/json").contentType("application/json")
                        .content("{\"query\":\"test\"}").header("X-LPC-Device","invalid"))
                .andExpect(status().isOk());
        verify(service, times(2)).get(7,"s","one",0);
        verify(service).create(7,"test");
        verifyNoMoreInteractions(service);
    }

    @Test void desktopSearchesArePrivateAndRevIsLossless() throws Exception {
        enable();
        var caller = mock(DesktopCaller.class);
        var who = new DesktopContext(7, 12);
        when(caller.resolve("fixture", 7)).thenReturn(java.util.Optional.of(who));
        controller.setDesktopCaller(caller);
        var builder = new org.springframework.http.converter.json.Jackson2ObjectMapperBuilder();
        new com.li.lipicturecloud.config.JacksonConfig().longToStringCustomizer().customize(builder);
        var api = MockMvcBuilders.standaloneSetup(controller).addFilters(new KeepPrivacyFilter())
                .setMessageConverters(new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter(
                        builder.build())).build();
        var item = new KeptItem(15, 9007199254740993L, "private-query", java.time.Instant.EPOCH, "private-note",
                "DEVICE", null, null, 120, 240, null, "image.png", "IMAGE", 17L, "PC", "PAUSED");
        when(service.getForDesktop(who, "s", "one", 0)).thenReturn(
                new RecallSearchService.Results(List.of(),0,0,true,0,null,null,null,false).withKept(List.of(item)));
        when(service.createForDesktop(who, "test")).thenReturn(new RecallSearchService.Created("s","one",0));
        api.perform(post("/recall/searches").contentType("application/json")
                        .content("{\"query\":\"test\"}").header("X-LPC-Device","fixture"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.searchId").value("s"));
        api.perform(get("/recall/searches/s").header("X-LPC-Device","fixture"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.data.kept[0].reason").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.kept[0].queryText").value("private-query"))
                .andExpect(jsonPath("$.data.kept[0].note").value("private-note"))
                .andExpect(jsonPath("$.data.kept[0].rev").isString())
                .andExpect(jsonPath("$.data.kept[0].rev").value("9007199254740993"))
                .andExpect(jsonPath("$.data.kept[0].assetId").value("15"))
                .andExpect(jsonPath("$.data.kept[0].deviceId").value("17"))
                .andExpect(jsonPath("$.data.kept[0].sourceStatus").value("PAUSED"));
        verify(service).createForDesktop(who,"test");
        verify(service).getForDesktop(who,"s","one",0);
        verifyNoMoreInteractions(service);
    }

    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    @Test void deviceLookupFailureFallsBackOnceForCreateAndGet(
            org.springframework.boot.test.system.CapturedOutput output) throws Exception {
        enable();
        var caller = mock(DesktopCaller.class);
        controller.setDesktopCaller(caller);
        when(caller.resolve("fixture",7)).thenThrow(new IllegalStateException("not-for-logs"));
        var api = MockMvcBuilders.standaloneSetup(controller).addFilters(new KeepPrivacyFilter()).build();
        when(service.create(7,"test")).thenReturn(new RecallSearchService.Created("ordinary","one",0));
        when(service.get(7,"ordinary","one",0)).thenReturn(
                new RecallSearchService.Results(List.of(),0,0,true,0,null,null,null,false));
        api.perform(post("/recall/searches").accept("application/json").contentType("application/json")
                        .content("{\"query\":\"test\"}").header("X-LPC-Device","fixture"))
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.searchId").value("ordinary"))
                .andExpect(header().string("Cache-Control","no-store"));
        api.perform(get("/recall/searches/ordinary").accept("application/json").header("X-LPC-Device","fixture"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.kept").doesNotHaveJsonPath())
                .andExpect(header().string("Cache-Control","no-store"));
        verify(service).create(7, "test");
        verify(service).get(7, "ordinary", "one", 0);
        verifyNoMoreInteractions(service);
        assertThat(output.getAll()).doesNotContain("not-for-logs");
    }

    @Test void identityFallbackNeverSwallowsApplicationOrLoginFailures() {
        enable();
        var req = mock(HttpServletRequest.class);
        when(req.getHeader("X-LPC-Device")).thenReturn("fixture");
        var caller = mock(DesktopCaller.class);
        controller.setDesktopCaller(caller);
        when(caller.resolve("fixture",7)).thenThrow(new IllegalStateException());
        var input = new RecallController.SearchRequest("test");
        when(service.create(7,"test")).thenThrow(new BusinessException(ErrorCode.OPERATION_ERROR,"quota"));
        when(service.get(7,"s","one",0)).thenThrow(new BusinessException(ErrorCode.NOT_FOUND_ERROR,"missing"));
        assertThatThrownBy(() -> controller.create(input,req)).hasMessage("quota");
        assertThatThrownBy(() -> controller.get("s","one",0,req)).hasMessage("missing");
        when(users.getLoginUser(req)).thenThrow(new BusinessException(ErrorCode.NOT_LOGIN_ERROR,"login"));
        assertThatThrownBy(() -> controller.create(input,req)).hasMessage("login");
        assertThatThrownBy(() -> controller.get("s","one",0,req)).hasMessage("login");
        verify(caller, times(2)).resolve("fixture",7);
        verify(service).create(7,"test");
        verify(service).get(7,"s","one",0);
        verifyNoMoreInteractions(service,caller);
    }

    @Test void verifiedDeviceDoesNotReplayCreationAfterAnOrdinaryFailure() {
        enable();
        var caller = mock(DesktopCaller.class);
        var who = new DesktopContext(7,12);
        var req = mock(HttpServletRequest.class);
        when(req.getHeader("X-LPC-Device")).thenReturn("fixture");
        when(caller.resolve("fixture",7)).thenReturn(java.util.Optional.of(who));
        controller.setDesktopCaller(caller);
        when(service.createForDesktop(who,"test")).thenThrow(new BusinessException(ErrorCode.OPERATION_ERROR,"quota"));
        assertThatThrownBy(() -> controller.create(new RecallController.SearchRequest("test"),req)).hasMessage("quota");
        verify(service).createForDesktop(who,"test");
        verifyNoMoreInteractions(service);
    }
}

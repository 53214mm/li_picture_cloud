package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.application.recall.*;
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
}

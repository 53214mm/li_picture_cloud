package com.li.lipicturecloud.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class HttpRequestWrapperFilterTest {
    private final HttpRequestWrapperFilter filter = new HttpRequestWrapperFilter();

    private MockHttpServletRequest json(String path) {
        var request = new MockHttpServletRequest("POST", "/api" + path);
        request.setContextPath("/api");
        request.setContentType("application/json");
        request.setContent("{}".getBytes(StandardCharsets.UTF_8));
        return request;
    }

    private Object forward(MockHttpServletRequest request) throws Exception {
        var chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        return chain.getRequest();
    }

    @Test void jsonRequestsAreStillWrapped() throws Exception {
        assertThat(forward(json("/user/login"))).isInstanceOf(RequestWrapper.class);
    }

    @Test void deviceRequestsAreNotWrapped() throws Exception {
        var upload = json("/device/assets");
        assertThat(forward(upload)).isSameAs(upload);
        assertThat(upload.getInputStream().readAllBytes()).isEqualTo("{}".getBytes(StandardCharsets.UTF_8));
    }

    @Test void devicesCollectionIsStillWrapped() throws Exception {
        assertThat(forward(json("/devices"))).isInstanceOf(RequestWrapper.class);
    }
}

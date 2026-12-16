package com.li.lipicturecloud.service.impl;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.context.SaHolder;
import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.servlet.model.SaRequestForServlet;
import cn.dev33.satoken.servlet.model.SaResponseForServlet;
import cn.dev33.satoken.servlet.model.SaStorageForServlet;
import com.li.lipicturecloud.model.vo.UserVO;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;

import static com.li.lipicturecloud.constant.UserConstant.SESSION_USER_KEY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

class UserLogoutTest {

    private final UserServiceImpl service = new UserServiceImpl();

    @Test
    void invalidatesWholeSessionEvenWithoutSaTokenContext() {
        var request = new MockHttpServletRequest();
        var session = new MockHttpSession();
        session.setAttribute(SESSION_USER_KEY, new UserVO());
        request.setSession(session);

        assertThat(service.userLogout(request)).isTrue();
        assertThat(session.isInvalid()).isTrue();
        assertThat(request.getSession(false)).isNull();
    }

    @Test
    void expiresBothApiAndPreviousRootTokenCookies() {
        var request = new MockHttpServletRequest();
        request.setCookies(new Cookie("satoken", "test-session"));
        var response = new MockHttpServletResponse();
        var config = new SaTokenConfig();
        config.getCookie().setPath("/api").setHttpOnly(true).setSecure(true).setSameSite("Lax");
        var dao = mock(SaTokenDao.class);

        // 使用真实的 Sa-Token Servlet 适配器，仅在当前线程隔离上下文和存储。
        try (var holder = mockStatic(SaHolder.class);
             var manager = mockStatic(SaManager.class, CALLS_REAL_METHODS)) {
            holder.when(SaHolder::getRequest).thenReturn(new SaRequestForServlet(request));
            holder.when(SaHolder::getResponse).thenReturn(new SaResponseForServlet(response));
            holder.when(SaHolder::getStorage).thenReturn(new SaStorageForServlet(request));
            manager.when(SaManager::getConfig).thenReturn(config);
            manager.when(SaManager::getSaTokenDao).thenReturn(dao);

            assertThat(service.userLogout(request)).isTrue();
        }

        assertThat(response.getCookies())
                .allSatisfy(cookie -> {
                    assertThat(cookie.getName()).isEqualTo("satoken");
                    assertThat(cookie.getMaxAge()).isZero();
                    assertThat(cookie.isHttpOnly()).isTrue();
                    assertThat(cookie.getSecure()).isTrue();
                    assertThat(cookie.getAttribute("SameSite")).isEqualTo("Lax");
                })
                .extracting(Cookie::getPath)
                .containsExactlyInAnyOrder("/api", "/");
    }

    @Test
    void logoutWithoutSessionSucceedsWithoutCreatingOne() {
        var request = new MockHttpServletRequest();

        assertThat(service.userLogout(request)).isTrue();
        assertThat(request.getSession(false)).isNull();
    }
}

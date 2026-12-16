package com.li.lipicturecloud.service.impl;

import com.li.lipicturecloud.model.vo.UserVO;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import static com.li.lipicturecloud.constant.UserConstant.SESSION_USER_KEY;
import static org.assertj.core.api.Assertions.assertThat;

class LoginSessionTest {

    private final UserServiceImpl service = new UserServiceImpl();

    @Test
    void replacesPreviousSessionWithoutCarryingOverItsAttributes() {
        var request = new MockHttpServletRequest();
        var previous = new MockHttpSession(null, "fixed-A");
        previous.setAttribute(SESSION_USER_KEY, new UserVO());
        previous.setAttribute("stale", "previous account");
        request.setSession(previous);
        var user = new UserVO();

        var current = service.startLoginSession(request, user);

        assertThat(previous.isInvalid()).isTrue();
        assertThat(request.getSession(false)).isSameAs(current);
        assertThat(current.getId()).isNotEqualTo("fixed-A");
        assertThat(current.getAttribute(SESSION_USER_KEY)).isSameAs(user);
        assertThat(current.getAttribute("stale")).isNull();
    }

    @Test
    void createsSessionWhenLoggingInForTheFirstTime() {
        var request = new MockHttpServletRequest();
        var user = new UserVO();

        var current = service.startLoginSession(request, user);

        assertThat(request.getSession(false)).isSameAs(current);
        assertThat(current.getAttribute(SESSION_USER_KEY)).isSameAs(user);
    }
}

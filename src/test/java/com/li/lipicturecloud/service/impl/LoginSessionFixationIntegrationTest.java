package com.li.lipicturecloud.service.impl;

import com.li.lipicturecloud.model.vo.UserVO;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.session.Session;
import org.springframework.session.data.redis.RedisSessionRepository;
import org.springframework.session.web.http.SessionRepositoryFilter;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static com.li.lipicturecloud.constant.UserConstant.SESSION_USER_KEY;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "REDIS_PASSWORD", matches = ".+")
class LoginSessionFixationIntegrationTest {

    private final Set<String> sessionIds = new HashSet<>();
    private LettuceConnectionFactory connection;
    private RedisSessionRepository repository;

    @BeforeEach
    void connect() {
        var config = new RedisStandaloneConfiguration("127.0.0.1", Integer.getInteger("redis.port", 6379));
        config.setPassword(System.getenv("REDIS_PASSWORD"));
        connection = new LettuceConnectionFactory(config);
        connection.afterPropertiesSet();

        var redis = new RedisTemplate<String, Object>();
        redis.setConnectionFactory(connection);
        redis.setKeySerializer(RedisSerializer.string());
        redis.setHashKeySerializer(RedisSerializer.string());
        redis.afterPropertiesSet();
        repository = new RedisSessionRepository(redis);
        repository.setRedisKeyNamespace("bug020:test:" + UUID.randomUUID());
    }

    @AfterEach
    void cleanup() {
        try {
            sessionIds.forEach(repository::deleteById);
        } finally {
            connection.destroy();
        }
    }

    @Test
    void loginSendsNewCookieAndRemovesPreviousSessionFromRedis() throws Exception {
        var filter = new SessionRepositoryFilter<>(repository);
        var firstResponse = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest(), firstResponse, (request, response) -> {
            var session = ((HttpServletRequest) request).getSession(true);
            sessionIds.add(session.getId());
            var previous = new UserVO();
            previous.setId(1L);
            session.setAttribute(SESSION_USER_KEY, previous);
        });
        Cookie first = firstResponse.getCookie("SESSION");
        String previousId = sessionId(first);
        assertThat(repository.findById(previousId)).isNotNull();

        var login = new MockHttpServletRequest();
        login.setCookies(first);
        var loginResponse = new MockHttpServletResponse();
        var user = new UserVO();
        user.setId(2L);
        var service = new UserServiceImpl();
        filter.doFilter(login, loginResponse, (request, response) -> {
            var session = service.startLoginSession((HttpServletRequest) request, user);
            sessionIds.add(session.getId());
        });

        String currentId = sessionId(loginResponse.getCookie("SESSION"));
        assertThat(currentId).isNotEqualTo(previousId);
        assertThat(repository.findById(previousId)).isNull();
        Session current = repository.findById(currentId);
        assertThat(current).isNotNull();
        assertThat(current.<UserVO>getAttribute(SESSION_USER_KEY)).isEqualTo(user);
    }

    private String sessionId(Cookie cookie) {
        assertThat(cookie).as("Spring Session 应在响应里下发 SESSION").isNotNull();
        return new String(Base64.getDecoder().decode(cookie.getValue()), StandardCharsets.UTF_8);
    }
}

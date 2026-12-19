package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.constant.UserConstant;
import com.li.lipicturecloud.model.vo.UserVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:workspace;MODE=MySQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
@Transactional
@Sql("classpath:e2e-schema.sql")
class WorkspaceSummaryControllerTest {
    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    MockMvc mvc;

    @BeforeEach void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test void rejectsAnonymousAccessBeforeReadingAnySpace() throws Exception {
        mvc.perform(get("/workspace/summary"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40100))
                .andExpect(header().string("Cache-Control", containsString("no-store")));
    }

    @Test void usesTheLiveAccountAndReturnsOnlyPrivateAggregateFields() throws Exception {
        jdbc.update("INSERT INTO user(id,userAccount,userPassword) VALUES(1,'a','x'),(2,'b','x')");
        jdbc.update("INSERT INTO space(id,userId,spaceName) VALUES(9007199254740993,1,'private'),(2,2,'other')");
        jdbc.update("INSERT INTO picture(id,userId,spaceId,name,url) VALUES(9,2,9007199254740993,'secret','private')");
        UserVO user = new UserVO();
        user.setId(1L);
        mvc.perform(get("/workspace/summary").sessionAttr(UserConstant.SESSION_USER_KEY, user)
                        .param("userId", "2").param("spaceId", "2"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("private")))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.spaces[0].originals").isNumber())
                .andExpect(jsonPath("$.data.spaces[0].spaceId").isString())
                .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.aMapWithSize(3)))
                .andExpect(jsonPath("$.data.spaces[0]").value(org.hamcrest.Matchers.aMapWithSize(8)))
                .andExpect(jsonPath("$.data.spaces.length()").value(1))
                .andExpect(jsonPath("$.data.spaces[0].spaceId").value("9007199254740993"))
                .andExpect(jsonPath("$.data.spaces[0].unclassified").value(1))
                .andExpect(jsonPath("$.data.complete").value(true))
                .andExpect(jsonPath("$.data.recallEnabled").value(false));
    }
}

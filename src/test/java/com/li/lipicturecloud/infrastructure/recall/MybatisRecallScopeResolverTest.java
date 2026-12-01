package com.li.lipicturecloud.infrastructure.recall;

import com.li.lipicturecloud.mapper.SpaceMapper;
import com.li.lipicturecloud.mapper.SpaceUserMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:recall_scopes;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=USER")
@ActiveProfiles("test")
@Transactional
@Sql("classpath:e2e-schema.sql")
class MybatisRecallScopeResolverTest {
    @Autowired SpaceMapper spaces;
    @Autowired SpaceUserMapper members;
    @Autowired JdbcTemplate jdbc;

    @Test void restrictsMembershipToExistingTeamSpacesAndReflectsRevocation() {
        jdbc.update("INSERT INTO space(id,userId,spaceType) VALUES(1,11,0),(2,11,1),(3,22,1),(4,22,0)");
        jdbc.update("INSERT INTO space_user(id,spaceId,userId,spaceRole) VALUES(1,3,11,'viewer'),(2,4,11,'viewer')");
        var resolver=new MybatisRecallScopeResolver(spaces,members);
        assertThat(resolver.resolve(11).spaceIds()).containsExactlyInAnyOrder(1L,2L,3L);
        spaces.deleteById(3L);
        assertThat(resolver.resolve(11).spaceIds()).containsExactlyInAnyOrder(1L,2L);
        jdbc.update("UPDATE space SET isDelete=0 WHERE id=3");members.deleteById(1L);
        assertThat(resolver.resolve(11).spaceIds()).containsExactlyInAnyOrder(1L,2L);
    }
}

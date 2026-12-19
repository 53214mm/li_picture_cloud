package com.li.lipicturecloud.application.keep;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.li.lipicturecloud.manager.CosManager;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.Objects;

/** These tests commit short transactions, so they must never share the application's default test database. */
@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:keep_private;MODE=MySQL;DB_CLOSE_DELAY=0;DATABASE_TO_LOWER=TRUE",
        "spring.liquibase.change-log=classpath:/keep/private.xml"})
@ActiveProfiles("test")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
public abstract class KeepDatabaseFixture {
    @MockitoBean protected CosManager storage;

    @org.junit.jupiter.api.BeforeAll
    static void verifyFixture(@org.springframework.beans.factory.annotation.Autowired IdentifierGenerator keepFixtureIds) {
        org.assertj.core.api.Assertions.assertThat(existingGenerator()).isSameAs(keepFixtureIds);
    }

    public static IdentifierGenerator existingGenerator() {
        return (IdentifierGenerator) Objects.requireNonNull(ReflectionTestUtils.getField(IdWorker.class,"IDENTIFIER_GENERATOR"));
    }
}

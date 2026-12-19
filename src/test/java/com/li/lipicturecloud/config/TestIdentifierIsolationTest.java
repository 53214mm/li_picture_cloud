package com.li.lipicturecloud.config;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext.HierarchyMode;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashSet;

import static org.assertj.core.api.Assertions.assertThat;

class TestIdentifierIsolationTest {
    @SpringBootTest
    @ActiveProfiles("test")
    static class DefaultContext {}

    @SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:identifier_isolation;MODE=MySQL;DB_CLOSE_DELAY=0;DATABASE_TO_LOWER=TRUE")
    @ActiveProfiles("test")
    static class IndependentContext {}

    @ParameterizedTest
    @ValueSource(booleans={false,true})
    void reusingEitherContextKeepsBothIdPathsOnOneSequence(boolean independentFirst) {
        Class<?> first=independentFirst?IndependentContext.class:DefaultContext.class;
        Class<?> second=independentFirst?DefaultContext.class:IndependentContext.class;
        try {
            var original=factory(first);
            var other=factory(second);
            assertThat(other).isNotSameAs(original);
            assertThat(factory(first)).isSameAs(original);

            // Checking identity also catches the defect when the calls happen in different milliseconds.
            var generator=generator(original);
            assertThat(generator(other)).isSameAs(generator);
            assertThat(ReflectionTestUtils.getField(IdWorker.class,"IDENTIFIER_GENERATOR")).isSameAs(generator);
            var ids=new HashSet<Long>();
            for (int i=0;i<2000;i++) {
                ids.add(IdWorker.getId());
                ids.add(generator.nextId(null).longValue());
            }
            assertThat(ids.size()).isEqualTo(4000);
        } finally {
            // Leave the suite's default cached context alone.
            new TestContextManager(IndependentContext.class).getTestContext()
                    .markApplicationContextDirty(HierarchyMode.CURRENT_LEVEL);
        }
    }

    private static SqlSessionFactory factory(Class<?> type) {
        return new TestContextManager(type).getTestContext().getApplicationContext().getBean(SqlSessionFactory.class);
    }

    private static IdentifierGenerator generator(SqlSessionFactory factory) {
        return GlobalConfigUtils.getGlobalConfig(factory.getConfiguration()).getIdentifierGenerator();
    }
}

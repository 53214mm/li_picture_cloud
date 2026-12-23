package com.li.lipicturecloud.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import com.li.lipicturecloud.controller.*;
import com.li.lipicturecloud.application.keep.*;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.device.DeviceRepository;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import com.li.lipicturecloud.mapper.KeepOpMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.data.redis.core.StringRedisTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.domain.keep.KeepRepository;
import static org.mockito.Mockito.*;
import com.li.lipicturecloud.exception.GlobalExceptionHandler;
import org.springframework.boot.test.context.TestConfiguration;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class KeepSwitchTest {
    @Test void cloudSweepUsesOnlyRecallSwitch() {
        for (boolean recall : new boolean[]{true, false}) {
            for (boolean device : new boolean[]{false, true}) {
                new WebApplicationContextRunner().withUserConfiguration(RecallSweepConfiguration.class)
                        .withPropertyValues("app.device.enabled=" + device, "app.recall.enabled=" + recall)
                        .withBean(AssetRepository.class, () -> mock(AssetRepository.class))
                        .withBean(RecallIndex.class, () -> mock(RecallIndex.class))
                        .withBean(RecallConfiguration.Enabled.RecallIndexStore.class,
                                () -> new RecallConfiguration.Enabled.RecallIndexStore(mock(com.zaxxer.hikari.HikariDataSource.class)))
                        .run(c -> {
                            if (recall) assertThat(c).hasSingleBean(CloudSegmentSweeper.class);
                            else assertThat(c).doesNotHaveBean(CloudSegmentSweeper.class);
                        });
            }
        }
    }

    @TestConfiguration(proxyBeanMethods=false) @EnableWebMvc static class Web {}
    @Test void recallOff() { disabled(false); }
    @Test void recallOn() { disabled(true); }
    @Test void bothOnWireDesktopOnly() {
        new WebApplicationContextRunner().withUserConfiguration(KeepConfiguration.class,KeepController.class)
                .withPropertyValues("app.device.enabled=true","app.recall.enabled=true")
                .withBean(JdbcTemplate.class,()->mock(JdbcTemplate.class))
                .withBean(java.time.Clock.class,java.time.Clock::systemUTC)
                .withBean(KeepRepository.class,()->mock(KeepRepository.class))
                .withBean(KeepOpMapper.class,()->mock(KeepOpMapper.class))
                .withBean(PlatformTransactionManager.class,()->mock(PlatformTransactionManager.class))
                .withBean(AssetRepository.class,()->mock(AssetRepository.class))
                .withBean(DeviceRepository.class,()->mock(DeviceRepository.class))
                .withBean(RecallVisibility.class,()->mock(RecallVisibility.class))
                .withBean(RecallScopeResolver.class,()->mock(RecallScopeResolver.class))
                .withBean(RecallSearchStore.class,()->mock(RecallSearchStore.class))
                .withBean(RecallEmbedder.class,()->mock(RecallEmbedder.class))
                .withBean(StringRedisTemplate.class,()->mock(StringRedisTemplate.class))
                .withBean(ObjectMapper.class,()->new ObjectMapper())
                .withBean(com.li.lipicturecloud.service.UserService.class,()->mock(com.li.lipicturecloud.service.UserService.class))
                .withBean(RecallConfiguration.Enabled.RecallIndexStore.class,
                        ()->new RecallConfiguration.Enabled.RecallIndexStore(mock(com.zaxxer.hikari.HikariDataSource.class)))
                .run(c -> {
                    assertThat(c).hasSingleBean(KeepController.class).hasSingleBean(KeepService.class);
                    assertThat(c).hasSingleBean(KeepLookup.class);
                    assertThat(c).hasSingleBean(KeepRepairJob.class);
                    assertThat(c.getBean("keepPrivacyFilter")).isNotNull();
                });
    }
    @Test void repairUsesRecallSwitchAlone() {
        for (boolean recall : new boolean[]{true,false}) {
            new WebApplicationContextRunner().withUserConfiguration(KeepConfiguration.class)
                    .withPropertyValues("app.device.enabled=false","app.recall.enabled=" + recall)
                    .withBean(JdbcTemplate.class,()->mock(JdbcTemplate.class))
                    .withBean(java.time.Clock.class,java.time.Clock::systemUTC)
                    .withBean(KeepRepository.class,()->mock(KeepRepository.class))
                    .withBean(PlatformTransactionManager.class,()->mock(PlatformTransactionManager.class))
                    .withBean(AssetRepository.class,()->mock(AssetRepository.class))
                    .withBean(RecallVisibility.class,()->mock(RecallVisibility.class))
                    .withBean(RecallScopeResolver.class,()->mock(RecallScopeResolver.class))
                    .withBean(RecallEmbedder.class,()->mock(RecallEmbedder.class))
                    .withBean(RecallConfiguration.Enabled.RecallIndexStore.class,
                            ()->new RecallConfiguration.Enabled.RecallIndexStore(mock(com.zaxxer.hikari.HikariDataSource.class)))
                    .run(c -> {
                        assertThat(c).doesNotHaveBean(KeepService.class);
                        if (recall) assertThat(c).hasSingleBean(KeepRepairJob.class).hasSingleBean(KeepCleaner.class);
                        else assertThat(c).doesNotHaveBean(KeepRepairJob.class).doesNotHaveBean(KeepCleaner.class);
                    });
        }
    }

    @Test void enabledWithoutRecallFailsStartup() {
        new WebApplicationContextRunner().withUserConfiguration(DeviceConfiguration.class)
                .withPropertyValues("app.device.enabled=true","app.recall.enabled=false")
                .withBean(DeviceRepository.class,()->mock(DeviceRepository.class))
                .withBean(AssetRepository.class,()->mock(AssetRepository.class))
                .run(c -> assertThat(c.getStartupFailure()).hasRootCauseMessage("app.device.enabled 需要 app.recall.enabled=true"));
    }
    void disabled(boolean recall) {
        new WebApplicationContextRunner().withUserConfiguration(Web.class,DisabledDeviceRoutes.class,
                KeepController.class,KeepApiAdvice.class,GlobalExceptionHandler.class)
                .withPropertyValues("app.device.enabled=false","app.recall.enabled="+recall)
                .run(c -> {
                    assertThat(c).doesNotHaveBean(KeepController.class);
                    assertThat(c).doesNotHaveBean(KeepLookup.class);
                    var api=MockMvcBuilders.webAppContextSetup(c).build();
                    String path="/recall/keeps/7";
                    for (var r:java.util.List.of(put(path),patch(path),delete(path)))
                        api.perform(r).andExpect(status().isNotFound());
                });
    }
}

package com.li.lipicturecloud.config;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** MyBatis-Plus publishes every new factory's generator to IdWorker, even when older factories are cached. */
@Configuration(proxyBeanMethods = false)
@Profile("test")
public class SharedTestIdentifiers {
    @Bean
    public static IdentifierGenerator testIdentifierGenerator() {
        return DefaultIdentifierGenerator.getInstance();
    }

    /** Factories built outside Spring must use the same sequence as the test contexts. */
    public static GlobalConfig configure(MybatisConfiguration configuration) {
        return GlobalConfigUtils.getGlobalConfig(configuration).setIdentifierGenerator(testIdentifierGenerator());
    }
}

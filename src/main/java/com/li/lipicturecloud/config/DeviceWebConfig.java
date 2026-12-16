package com.li.lipicturecloud.config;

import com.li.lipicturecloud.aop.DeviceTokenInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.device.enabled", havingValue = "true")
@RequiredArgsConstructor
public class DeviceWebConfig implements WebMvcConfigurer {
    private final DeviceTokenInterceptor interceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor).addPathPatterns("/device/**")
                .excludePathPatterns("/device/pairings", "/device/pairings/**");
    }
}

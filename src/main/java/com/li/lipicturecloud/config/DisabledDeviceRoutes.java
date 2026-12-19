package com.li.lipicturecloud.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.List;

/** Keep absent device endpoints at 404 before the global catch-all translates them to 500. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.device.enabled", havingValue = "false", matchIfMissing = true)
public class DisabledDeviceRoutes implements WebMvcConfigurer {
    @Override
    public void extendHandlerExceptionResolvers(List<HandlerExceptionResolver> resolvers) {
        resolvers.add(0, (request, response, handler, exception) -> {
            if (!(exception instanceof NoResourceFoundException || exception instanceof NoHandlerFoundException))
                return null;
            String path = request.getRequestURI().substring(request.getContextPath().length());
            if (!path.matches("/(devices?|recall/keeps)(/.*)?")) return null;
            response.setStatus(404);
            return new ModelAndView();
        });
    }
}

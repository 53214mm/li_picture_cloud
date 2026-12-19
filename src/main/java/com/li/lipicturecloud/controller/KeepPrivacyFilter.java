package com.li.lipicturecloud.controller;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

public final class KeepPrivacyFilter implements Filter {
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (((HttpServletRequest) request).getHeader("X-LPC-Device") != null) {
            ((HttpServletResponse) response).setHeader("Cache-Control", "no-store");
        }
        chain.doFilter(request, response);
    }
}

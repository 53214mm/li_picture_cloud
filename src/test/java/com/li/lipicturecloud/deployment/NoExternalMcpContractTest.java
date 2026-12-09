package com.li.lipicturecloud.deployment;

import org.junit.jupiter.api.Test;
import org.springframework.util.ClassUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class NoExternalMcpContractTest {
    @Test
    void mainSourcesNoLongerMentionMcp() throws IOException {
        var matches = new ArrayList<Path>();
        var marker = Pattern.compile("mcp|mxai", Pattern.CASE_INSENSITIVE);
        try (var files = Files.walk(Path.of("src/main"))) {
            for (var path : files.filter(Files::isRegularFile).toList()) {
                if (path.startsWith(Path.of("src/main/resources/db/changelog"))
                        || path.getFileName().toString().endsWith("-local.yaml")) continue;
                if (marker.matcher(Files.readString(path)).find()) matches.add(path);
            }
        }
        assertThat(matches).isEmpty();
    }

    @Test
    void buildAndDeployFilesNoLongerReferenceMcp() throws IOException {
        var matches = new ArrayList<String>();
        if (Files.readString(Path.of("pom.xml")).contains("mcp-client")) matches.add("pom.xml");
        for (var file : List.of("compose.yaml", "deploy/test/compose.yaml", ".env.example", "deploy/test/.env.example")) {
            if (Files.readString(Path.of(file)).contains("MXAI")) matches.add(file);
        }
        assertThat(matches).isEmpty();
    }

    @Test
    void mcpClientIsNotOnTheClasspath() {
        assertThat(List.of("io.modelcontextprotocol.client.McpSyncClient",
                "org.springframework.ai.mcp.client.common.autoconfigure.McpToolCallbackAutoConfiguration"))
                .noneMatch(name -> ClassUtils.isPresent(name, null));
    }
}

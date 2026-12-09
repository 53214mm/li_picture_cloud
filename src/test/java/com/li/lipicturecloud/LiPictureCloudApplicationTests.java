package com.li.lipicturecloud;

import org.springframework.ai.tool.ToolCallback;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class LiPictureCloudApplicationTests {

    @Autowired
    private Environment environment;

    @Autowired
    private ToolCallback[] allTools;

    @Test
    void contextLoads() {
        assertThat(Arrays.asList(environment.getActiveProfiles())).containsExactly("test");
        assertThat(allTools).extracting(tool -> tool.getToolDefinition().name())
                .containsOnlyOnce("saveToMySpace")
                .noneMatch(name -> name.startsWith("generate_"));
    }
}

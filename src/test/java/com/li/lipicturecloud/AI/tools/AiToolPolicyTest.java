package com.li.lipicturecloud.AI.tools;

import com.li.lipicturecloud.AI.app.PicCloudApp;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

class AiToolPolicyTest {

    @Test
    void limitsSavingToExplicitlyRequestedUrls() throws NoSuchMethodException {
        Tool saveTool = AIGenerationTool.class
                .getMethod("saveToMySpace", String.class, String.class)
                .getAnnotation(Tool.class);
        String systemPrompt = (String) ReflectionTestUtils.getField(PicCloudApp.class, "SYSTEM_PROMPT");

        assertThat(saveTool.description())
                .contains("用户明确提供")
                .doesNotContain("MCP 生成图片后调用");
        assertThat(systemPrompt)
                .contains("只有用户明确给出图片 URL 并要求保存时，才调用 saveToMySpace")
                .doesNotContain("MCP", "generate_image", "get_task_status");
    }
}

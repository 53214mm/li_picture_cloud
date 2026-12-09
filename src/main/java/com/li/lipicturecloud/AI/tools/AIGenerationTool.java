package com.li.lipicturecloud.AI.tools;

import com.li.lipicturecloud.AI.common.UserContextHolder;
import com.li.lipicturecloud.AI.service.AiPictureSaveService;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * AI 助手工具：用户明确给出外部图片 URL 并要求保存时，把图片保存到当前用户的私有空间。
 */
@Component
@RequiredArgsConstructor
public class AIGenerationTool {

    private final AiPictureSaveService saveService;

    @Tool(description = "仅当用户明确提供外部图片 URL 并要求保存时，将图片上传到当前用户的私有空间。")
    public String saveToMySpace(
            @ToolParam(description = "要保存的图片 URL") String imageUrl,
            @ToolParam(description = "图片名称（可选）") String name) {

        return saveService.save(imageUrl, name, UserContextHolder.get());
    }
}

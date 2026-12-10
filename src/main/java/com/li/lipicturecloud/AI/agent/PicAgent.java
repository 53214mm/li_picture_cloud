package com.li.lipicturecloud.AI.agent;

import com.li.lipicturecloud.AI.advisor.MyLoggerAdvisor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * 图片云智能助手 Agent，使用平台本地工具。
 */
@Component
public class PicAgent extends ToolCallAgent {

    public PicAgent(ToolCallback[] allTools, @Qualifier("dashScopeChatModel") ChatModel dashscopeChatModel) {
        super(allTools);
        this.setName("PicAgent");
        String SYSTEM_PROMPT = """
                你是 PicAgent，LiPictureCloud 图片云平台的 AI 智能助手。

                【平台工具】
                - saveToMySpace：用户明确给出图片 URL 并要求保存时，保存到私有空间
                - searchPictures：搜索公开图片
                - analyzePicture：分析图片格式和优化建议
                - getFormatGuide：图片格式知识
                - search：联网搜索
                - doTerminate：完成任务后结束

                你不能生成图片或视频，用户要求时如实说明。
                请用中文回复。
                """;
        this.setSystemPrompt(SYSTEM_PROMPT);
        this.setNextStepPrompt("根据用户需求选择工具。完成后调用 doTerminate。");
        this.setMaxSteps(15);
        ChatClient chatClient = ChatClient.builder(dashscopeChatModel)
                .defaultAdvisors(new MyLoggerAdvisor())
                .build();
        this.setChatClient(chatClient);
    }
}

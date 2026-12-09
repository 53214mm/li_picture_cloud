package com.li.lipicturecloud.AI.app;

import com.li.lipicturecloud.AI.advisor.MyLoggerAdvisor;
import com.li.lipicturecloud.AI.chatMemory.RedisBasedChatMemory;
import com.li.lipicturecloud.AI.common.UserContextHolder;
import com.li.lipicturecloud.model.entity.User;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

/**
 * 图片云 AI 核心应用类，封装对话、RAG 检索、工具调用等核心功能
 */
@Component
@Slf4j
public class PicCloudApp {
    static {
        // ★ 先触发 UserContextHolder 加载，确保其 ContextRegistry 注册在 Hooks 初始化之前完成
        UserContextHolder.clear();
        reactor.core.publisher.Hooks.enableAutomaticContextPropagation();
    }

    private final ChatClient chatClient;
    private static final String SYSTEM_PROMPT = """
            你是 LiPictureCloud 图片云平台的 AI 助手，具备以下能力：

            ## 可用工具
            - 📷 **图片搜索**：在公开图库中按关键词搜索图片、查看图片详情、浏览最新上传
            - 📊 **图片分析**：分析图片格式、尺寸、宽高比，给出压缩和格式转换建议
            - 💾 **保存到空间**：用户明确给出外部图片 URL 并要求保存时，保存到用户的私有空间

            ## 核心规则
            1. 调用工具后，**必须如实汇报工具返回的结果**，绝不能编造或猜测
            2. 工具调用失败时，如实告知用户失败原因，不要假装成功
            3. 用户只是闲聊打招呼时，直接回复即可，不需要调用工具
            4. 用中文回复，简洁友好，适当使用 Markdown 排版
            5. **重要**：当工具返回图片 URL 时，用 Markdown 图片语法展示：`![描述](图片URL)`
            6. 搜索图片时，将图片缩略图以 Markdown 格式直接展示给用户浏览
            7. 只有用户明确给出图片 URL 并要求保存时，才调用 saveToMySpace
            8. 你不能生成图片或视频；用户要求生成时，如实说明目前不支持
            """;

    public PicCloudApp(@Qualifier("dashScopeChatModel") ChatModel dashscopeChatModel,
                       RedisBasedChatMemory redisBasedChatMemory) {
        chatClient = ChatClient.builder(dashscopeChatModel)
                .defaultSystem(SYSTEM_PROMPT)
                .defaultAdvisors(
                        MessageChatMemoryAdvisor.builder(redisBasedChatMemory).build(),
                        new MyLoggerAdvisor()
                )
                .build();
    }

    /**
     * AI 基础对话（支持多轮对话记忆）
     */
    public String doChat(String message, String chatId) {
        ChatResponse chatResponse = chatClient
                .prompt()
                .user(message)
                .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, chatId))
                .call()
                .chatResponse();
        return chatResponse.getResult().getOutput().getText();
    }

    /**
     * AI 基础对话（流式）
     */
    public Flux<String> doChatByStream(String message, String chatId) {
        return chatClient
                .prompt()
                .user(message)
                .stream()
                .content();
    }

    @Resource
    private ToolCallback[] allTools;

    /**
     * AI 流式对话（带工具调用）
     */
    public Flux<String> doChatStream(String message, String chatId, User currentUser) {
        return chatClient.prompt()
                .user(message)
                .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, chatId))
                .toolCallbacks(allTools)
                .stream().content()
                .contextWrite(context -> context.put(UserContextHolder.class, currentUser));
    }

    /**
     * AI 对话（带工具调用 + 用户上下文）
     */
    public String doChatWithTools(String message, String chatId, User currentUser) {
        UserContextHolder.set(currentUser);
        try {
            ChatResponse chatResponse = chatClient
                    .prompt()
                    .user(message)
                    .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, chatId))
                    .toolCallbacks(allTools)
                    .call()
                    .chatResponse();
            return chatResponse.getResult().getOutput().getText();
        } finally {
            UserContextHolder.clear();
        }
    }
}

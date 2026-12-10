package com.li.lipicturecloud.AI.app;

import com.li.lipicturecloud.AI.chatMemory.RedisBasedChatMemory;
import com.li.lipicturecloud.AI.common.UserContextHolder;
import com.li.lipicturecloud.model.entity.User;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PicCloudAppStreamUserTest {

    @Test
    void overlappingStreamsUseTheirOwnUserOnTheWorkerAndLeaveCallerClean() {
        ChatModel model = mock(ChatModel.class);
        when(model.stream(any(Prompt.class))).thenReturn(Flux.defer(() -> {
            User user = UserContextHolder.get();
            String reply = user == null ? "anonymous" : user.getId().toString();
            return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage(reply)))));
        }).subscribeOn(Schedulers.boundedElastic()));

        PicCloudApp app = new PicCloudApp(model, mock(RedisBasedChatMemory.class));
        ReflectionTestUtils.setField(app, "allTools", new ToolCallback[0]);
        User first = new User();
        first.setId(41L);
        User second = new User();
        second.setId(42L);
        try {
            Flux<String> one = app.doChatStream("hello", "one", first);
            Flux<String> two = app.doChatStream("hello", "two", second);
            assertThat(two.blockLast(Duration.ofSeconds(5))).isEqualTo("42");
            assertThat(one.blockLast(Duration.ofSeconds(5))).isEqualTo("41");
            assertThat(UserContextHolder.get()).isNull();
        } finally {
            UserContextHolder.clear();
        }
    }
}

package com.tianji.aigc.service.impl;

import cn.hutool.core.date.DateUtil;
import com.tianji.aigc.config.SystemPromptConfig;
import com.tianji.aigc.enums.ChatEventTypeEnum;
import com.tianji.aigc.service.ChatService;
import com.tianji.aigc.vo.ChatEventVO;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChatServiceImpl implements ChatService {
    // 线程安全的Map，用于存储会话id和生成状态
//    private static final Map<String, Boolean> GENERATE_STATUS = new ConcurrentHashMap<>();

    private static final String GENERATE_KEY_PREFIX = "aigc:chat:generate:";
    private static final Duration GENERATE_TTL = Duration.ofMinutes(10);


    private final StringRedisTemplate stringRedisTemplate;
    private final SystemPromptConfig systemPromptConfig;
    private final ChatClient chatClient;

    /**
     * 聊天
     *
     * @param question  问题
     * @param sessionId 会话id
     * @return 回答内容
     */
    @Override
    public Flux<ChatEventVO> chat(String question, String sessionId) {
        String conversationId = ChatService.getConversationId(sessionId);
        String key = GENERATE_KEY_PREFIX + sessionId;

        return this.chatClient.prompt()
                .system(promptSystem -> promptSystem
                        .text(this.systemPromptConfig.getChatSystemMessage().get())
                        .params(Map.of("now", DateUtil.now()))
                )
                .advisors(advisor -> advisor.param(ChatMemory.CONVERSATION_ID, conversationId))
                .user(question)
                .stream()
                .chatResponse()
                .doFirst(() -> stringRedisTemplate.opsForValue().set(key, "1", GENERATE_TTL))// 流式生成开始时将会话id和生成状态放入Map
                .doOnError(throwable -> stringRedisTemplate.delete(key))// 流式生成发生错误时将会话id和生成状态从Map中移除
                .doOnComplete(() -> stringRedisTemplate.delete(key))// 流式生成完成时将会话id和生成状态从Map中移除
                .takeWhile(response -> stringRedisTemplate.hasKey(key))
                .map(chatResponse ->
                {
                    var text = chatResponse.getResult().getOutput().getText();
                    return ChatEventVO.builder()
                            .eventData(text)
                            .eventType(ChatEventTypeEnum.DATA.getValue()).build();
                }).concatWith(Flux.just(ChatEventVO.builder().eventType(ChatEventTypeEnum.STOP.getValue()).build()));
    }

    @Override
    public void stop(String sessionId) {
        // 移除标记
        stringRedisTemplate.delete(GENERATE_KEY_PREFIX + sessionId);
    }
}

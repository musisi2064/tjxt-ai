package com.tianji.aigc.service.impl;

import cn.hutool.core.date.DateUtil;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.ObjectUtil;
import com.tianji.aigc.config.SystemPromptConfig;
import com.tianji.aigc.config.ToolResultHolder;
import com.tianji.aigc.constants.Constant;
import com.tianji.aigc.enums.ChatEventTypeEnum;
import com.tianji.aigc.service.ChatService;
import com.tianji.aigc.service.ChatSessionService;
import com.tianji.aigc.tools.CourseTools;
import com.tianji.aigc.tools.OrderTools;
import com.tianji.aigc.vo.ChatEventVO;
import com.tianji.common.utils.UserContext;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
@ConditionalOnProperty(prefix = "tj.ai", name = "chat-type", havingValue = "ENHANCE")
public class ChatServiceImpl implements ChatService {
    // 线程安全的Map，用于存储会话id和生成状态
//    private static final Map<String, Boolean> GENERATE_STATUS = new ConcurrentHashMap<>();

    private static final String GENERATE_KEY_PREFIX = "aigc:chat:generate:";
    private static final Duration GENERATE_TTL = Duration.ofMinutes(10);

    public static final ChatEventVO STOP_EVENT = ChatEventVO.builder()
            .eventType(ChatEventTypeEnum.STOP.getValue())
            .build();

    private final ChatMemory chatMemory;
    private final StringRedisTemplate stringRedisTemplate;
    private final SystemPromptConfig systemPromptConfig;
    private final ChatClient chatClient;
    private final VectorStore vectorStore;
    private final ChatSessionService chatSessionService;
    private final CourseTools courseTools;
    private final OrderTools orderTools;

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
        // 大模型输出内容的缓存器，用于在输出中断后的数据存储
        StringBuilder outputBuilder = new StringBuilder();
        // 生成请求id
        var requestId = IdUtil.fastSimpleUUID();
        // 获取用户id
        var userId = UserContext.getUser();
        // 创建QuestionAnswerAdvisor，用于知识库查询
        QuestionAnswerAdvisor questionAnswerAdvisor = QuestionAnswerAdvisor.builder(this.vectorStore)
                .searchRequest(SearchRequest.builder()
                        .topK(5)
                        .similarityThreshold(0.4)
                        .build())
                .build();

        chatSessionService.update(sessionId,question, userId);

        return this.chatClient.prompt()
                .system(promptSystem -> promptSystem
                        .text(this.systemPromptConfig.getChatSystemMessage().get())
                        .params(Map.of("now", DateUtil.now()))
                )
                .advisors(advisor -> advisor
                        .advisors(questionAnswerAdvisor)
                        .param(ChatMemory.CONVERSATION_ID, conversationId))
                .tools(courseTools, orderTools)
                .toolContext(Map.of(Constant.REQUEST_ID, requestId, Constant.USER_ID, userId)) //通过工具上下文传递参数
                .user(question)
                .stream()
                .chatResponse()
                .doFirst(() -> stringRedisTemplate.opsForValue().set(key, "1", GENERATE_TTL))// 流式生成开始时将会话id和生成状态放入Redis
                .doOnError(throwable -> stringRedisTemplate.delete(key))// 流式生成发生错误时将会话id和生成状态从Redis中移除
                .doOnComplete(() -> stringRedisTemplate.delete(key))// 流式生成完成时将会话id和生成状态从Redis中移除
                .doOnCancel(() -> {
                    ToolResultHolder.remove(requestId);
                    // 当输出被取消时，保存输出的内容到历史记录中
                    this.saveStopHistoryRecord(conversationId, outputBuilder.toString());
                })
                .takeWhile(response -> stringRedisTemplate.hasKey(key))
                .map(chatResponse ->
                {
                    // 获取大模型输出的内容
                    String text = chatResponse.getResult().getOutput().getText();
                    // 追加到输出内容中
                    outputBuilder.append(text);

                    if (chatResponse.getResult().getMetadata().getFinishReason().equals(Constant.STOP)) {
                        //获取消息id
                        String messageId = chatResponse.getMetadata().getId();
                        //将消息id与请求id进行关联
                        ToolResultHolder.put(messageId, Constant.REQUEST_ID, requestId);
                    }

                    return ChatEventVO.builder()
                            .eventData(text)
                            .eventType(ChatEventTypeEnum.DATA.getValue()).build();
                })
                .concatWith(Flux.defer(() ->{
            var result = ToolResultHolder.get(requestId);
                    ToolResultHolder.remove(requestId);
            if (ObjectUtil.isNotEmpty(result)) {
                ToolResultHolder.remove(requestId);
                return Flux.just(ChatEventVO.builder()
                                .eventData(result)
                                .eventType(ChatEventTypeEnum.PARAM.getValue())
                                .build(),
                        STOP_EVENT
                );
            }
            return Flux.just(STOP_EVENT);
        }))
                // 流正常结束或用户停止后，异步总结整段会话生成标题
                .doOnComplete(() -> this.chatSessionService.generateTitleAsync(
                        sessionId, userId, question, outputBuilder.toString()))
                ;

    }
    /**
     * 保存停止输出的记录
     *
     * @param conversationId 会话id
     * @param content        大模型输出的内容
     */
    private void saveStopHistoryRecord(String conversationId, String content) {
        this.chatMemory.add(conversationId, new AssistantMessage(content));
    }
    @Override
    public void stop(String sessionId) {
        // 移除标记
        stringRedisTemplate.delete(GENERATE_KEY_PREFIX + sessionId);
    }
}

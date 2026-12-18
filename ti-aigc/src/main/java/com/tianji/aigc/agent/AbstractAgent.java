package com.tianji.aigc.agent;


import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.ObjectUtil;
import com.tianji.aigc.config.ToolResultHolder;
import com.tianji.aigc.constants.Constant;
import com.tianji.aigc.enums.ChatEventTypeEnum;
import com.tianji.aigc.service.ChatService;
import com.tianji.aigc.service.ChatSessionService;
import com.tianji.aigc.vo.ChatEventVO;
import com.tianji.common.utils.UserContext;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.jetbrains.annotations.NotNull;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.data.redis.core.StringRedisTemplate;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.Map;



@Slf4j
public abstract class AbstractAgent implements Agent {

    public static final ChatEventVO STOP_EVENT = ChatEventVO.builder()
            .eventType(ChatEventTypeEnum.STOP.getValue())
            .build();


    private static final String GENERATE_KEY_PREFIX = "aigc:chat:generate:";
    private static final Duration GENERATE_TTL = Duration.ofMinutes(10);
    // 大模型输出内容的缓存器，用于在输出中断后的数据存储
    StringBuilder outputBuilder = new StringBuilder();
    @Resource
    private ChatClient chatClient;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private ChatSessionService chatSessionService;
    @Resource
    private ChatMemory chatMemory;
    /**
     * 处理流式请求（如流式回答）
     *
     * @param question  用户输入的问题
     * @param sessionId 会话唯一标识
     * @return 包含中间结果的反应式事件流（Flux）
     */
    @Override
    public Flux<ChatEventVO> processStream(String question, String sessionId) {
        String key = GENERATE_KEY_PREFIX + sessionId;
        String conversationId = ChatService.getConversationId(sessionId);
        //生成请求id
        String requestId = generateRequestId();
        var userId = UserContext.getUser();
        chatSessionService.update(sessionId,question, userId);
        return this.getChatClientRequest(question, sessionId, requestId)
                .stream()
                .chatResponse()
                .doFirst(() -> stringRedisTemplate.opsForValue().set(key, "1", GENERATE_TTL))// 流式生成开始时将会话id和生成状态放入Redis
                .doOnError(throwable -> stringRedisTemplate.delete(key))// 流式生成发生错误时将会话id和生成状态从Redis中移除
                .doOnComplete(() -> stringRedisTemplate.delete(key))// 流式生成完成时将会话id和生成状态从Redis中移除
                .doOnCancel(() -> {
                    ToolResultHolder.remove(requestId);
                    // 当输出被取消时，保存输出的内容到历史记录中
                    this.saveStopHistoryRecord(conversationId, outputBuilder.toString());
                    stringRedisTemplate.delete(key);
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
                        sessionId, userId, question, outputBuilder.toString()));
    }

    /**
     * 处理标准请求（非流式）
     *
     * @param question  用户输入的问题
     * @param sessionId 会话唯一标识
     * @return 最终处理结果字符串
     */
    @Override
    public String process(String question, String sessionId) {
        //生成请求id
        String requestId = generateRequestId();
        return this.getChatClientRequest(question, sessionId, requestId)
                .call()
                .content();
    }

    private ChatClient.ChatClientRequestSpec getChatClientRequest(String question, String sessionId, String requestId) {
        return chatClient.prompt()
                .system(promptSystemSpec -> promptSystemSpec.text(this.systemMessage()).params(this.systemMessageParams()))
                .advisors(advisorSpec -> advisorSpec.advisors(this.advisors()).params(this.advisorParams(sessionId, requestId)))
                .tools(this.tools())
                .toolContext(this.toolContext(sessionId, requestId))
                .user(question);
    }

    private String generateRequestId() {
        return IdUtil.fastSimpleUUID();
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

    /**
     * 停止指定会话的处理
     *
     * @param sessionId 需要终止的会话ID
     */
    @Override
    public void stop(String sessionId) {
        stringRedisTemplate.delete(GENERATE_KEY_PREFIX + sessionId);
    }


    /**
     * 创建并返回一个Advisor的空Map对象。
     *
     * @param sessionId 会话标识符
     * @param requestId 请求标识符
     * @return 默认返回一个空的Map对象，子类可以覆盖重写该方法以返回自定义的工具上下文。
     */
    @Override
    public Map<String, Object> advisorParams(String sessionId, String requestId) {
        return Map.of(ChatMemory.CONVERSATION_ID, ChatService.getConversationId(sessionId));
    }
}

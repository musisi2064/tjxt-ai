package com.tianji.aigc.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollStreamUtil;
import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.stream.StreamUtil;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.RandomUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import com.tianji.aigc.config.SessionProperties;
import com.tianji.aigc.constants.Constant;
import com.tianji.aigc.entity.ChatSession;
import com.tianji.aigc.enums.MessageTypeEnum;
import com.tianji.aigc.mapper.ChatSessionMapper;
import com.tianji.aigc.memory.MyAssistantMessage;
import com.tianji.aigc.service.ChatService;
import com.tianji.aigc.service.ChatSessionService;
import com.tianji.aigc.vo.ChatSessionVO;
import com.tianji.aigc.vo.MessageVO;
import com.tianji.aigc.vo.SessionVO;
import com.tianji.common.utils.UserContext;
import jakarta.annotation.Resource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChatSessionServiceImpl extends ServiceImpl<ChatSessionMapper, ChatSession> implements ChatSessionService {

    private final SessionProperties sessionProperties;
    private final ChatMemory chatMemory;

    @Resource(name = "titleChatClient")
    private ChatClient titleChatClient;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    private static final String TITLE_LOCK_PREFIX = "aigc:chat:title:";
    private static final Duration TITLE_LOCK_TTL = Duration.ofSeconds(30);
    private static final int TITLE_MAX_LEN = 20;

    @Override
    public SessionVO createSession(Integer num) {
        var sessionVO = BeanUtil.toBean(sessionProperties, SessionVO.class);
        // 随机获取examples
        sessionVO.setExamples(RandomUtil.randomEleList(sessionProperties.getExamples(), num));

        // 随机生成sessionId
        sessionVO.setSessionId(IdUtil.fastSimpleUUID());

        // 构建持久化对象，并持久化
        var chatSession = ChatSession.builder()
                .sessionId(sessionVO.getSessionId())
                .userId(UserContext.getUser())
                .title(Constant.DEFAULT_TITLE)
                .build();
        super.save(chatSession);

        return sessionVO;
    }

    @Override
    public List<SessionVO.Example> hotExamples(Integer num) {
        return RandomUtil.randomEleList(sessionProperties.getExamples(), num);
    }

    @Override
    public List<MessageVO> queryBySessionId(String sessionId) {
        //首先将sessionId转换为conversationId
        String conversationId = ChatService.getConversationId(sessionId);
        //根据conversationId来调用ChatMemory查询消息列表
        List<Message> messageList = chatMemory.get(conversationId);
        return StreamUtil.of(messageList)
                .filter(message -> message.getMessageType() == MessageType.USER || message.getMessageType() == MessageType.ASSISTANT)

                .map(message ->{
                    if (message instanceof MyAssistantMessage myAssistantMessage){
                        return MessageVO.builder()
                                    .type(MessageTypeEnum.valueOf(myAssistantMessage.getMessageType().name()))
                                    .content(myAssistantMessage.getText())
                                    .params(myAssistantMessage.getParams())
                                    .build();
                    }
                        return MessageVO.builder()
                                    .type(MessageTypeEnum.valueOf(message.getMessageType().name()))
                                    .content(message.getText())
                                    .build();
                        }
                        )
                .toList();

    }

    /**
     * 更新会话更新时间（标题由 generateTitleAsync 异步总结生成）
     *
     * @param sessionId 会话ID，用于标识特定的聊天会话
     * @param title     保留参数，不再直接作为标题
     * @param userId    用户ID
     */
    @Async
    @Override
    public void update(String sessionId, String title, Long userId) {
        //根据sessionId和userId查询符合的会话列表
        List<ChatSession> chatSessionList = super.lambdaQuery()
                .eq(ChatSession::getSessionId, sessionId)
                .eq(ChatSession::getUserId, userId).list();
        //如果查询结果为空，则返回
        if (chatSessionList.isEmpty()) {
            return;
        }
        //获取会话列表的第一条消息数据
        ChatSession chatSession = chatSessionList.get(0);
        //更新会话更新时间
        chatSession.setUpdateTime(LocalDateTime.now());
        //更新数据
        super.updateById(chatSession);
    }

    @Override
    public Map<String, List<ChatSessionVO>> queryHistorySession() {
        var userId = UserContext.getUser();
        // 查询历史会话，限制返回条数
        var list = super.lambdaQuery()
                .eq(ChatSession::getUserId, UserContext.getUser())
                .isNotNull(ChatSession::getTitle)
                .orderByDesc(ChatSession::getUpdateTime)
                .last("LIMIT 30")
                .list();

        if (CollUtil.isEmpty(list)) {
            log.info("No chat sessions found for user: {}", userId);
            return Map.of();
        }


        // 转换为 ChatSessionVO 列表
        var chatSessionVOS = CollStreamUtil.toList(list, chatSession ->
                ChatSessionVO.builder()
                        .sessionId(chatSession.getSessionId())
                        .title(chatSession.getTitle())
                        .updateTime(chatSession.getUpdateTime())
                        .build()
        );

        final var TODAY = "当天";
        final var LAST_30_DAYS = "最近30天";
        final var LAST_YEAR = "最近1年";
        final var MORE_THAN_YEAR = "1年以上";

        // 当前时间
        var now = LocalDateTime.now().toLocalDate();

        // 按照更新时间分组
        return CollStreamUtil.groupByKey(chatSessionVOS, vo -> {
            // 计算两个日期之间的天数差
            long between = Math.abs(ChronoUnit.DAYS.between(vo.getUpdateTime().toLocalDate(), now));
            if (between == 0) {
                return TODAY;
            } else if (between <= 30) {
                return LAST_30_DAYS;
            } else if (between <= 365) {
                return LAST_YEAR;
            } else {
                return MORE_THAN_YEAR;
            }
        });
    }

    @Override
    public void deleteHistorySession(String sessionId) {
        //删除数据库的数据
        LambdaQueryWrapper<ChatSession> queryWrapper = Wrappers.<ChatSession>lambdaQuery()
                .eq(ChatSession::getSessionId, sessionId)
                .eq(ChatSession::getUserId, UserContext.getUser());
        super.remove(queryWrapper);
        //删除redis/MySQL中的数据
        String conversationId = ChatService.getConversationId(sessionId);
        this.chatMemory.clear(conversationId);
    }

    @Override
    public void updateTitle(String sessionId, String title) {
        //标题不能为null或空字符串
        if (StrUtil.isBlank(title)) {
            return;
        }
        //获取用户id
        Long userId = UserContext.getUser();
        //根据用户id和会话id查询会话数据
        LambdaUpdateWrapper<ChatSession> updateWrapper = Wrappers.<ChatSession>lambdaUpdate()
                .eq(ChatSession::getSessionId, sessionId)
                .eq(ChatSession::getUserId, userId);
        //更新会话标题
        //标题0到100个字符

        super.update(updateWrapper.set(ChatSession::getTitle, StrUtil.sub(title, 0, 100)));
    }

    /**
     * 异步根据整段会话内容生成标题（仅当标题为空或仍为占位标题时写入，不覆盖用户手动改过的标题）
     */
    @Async
    @Override
    public void generateTitleAsync(String sessionId, Long userId, String question, String answer) {
        //1. 分布式锁，防止同一会话并发重复触发
        String lockKey = TITLE_LOCK_PREFIX + sessionId;
        Boolean locked = stringRedisTemplate.opsForValue().setIfAbsent(lockKey, "1", TITLE_LOCK_TTL);
        if (!Boolean.TRUE.equals(locked)) {
            return;
        }
        try {
            //2. 已有真实标题（已生成过或用户手动改过）则直接退出
            ChatSession session = super.lambdaQuery()
                    .eq(ChatSession::getSessionId, sessionId)
                    .eq(ChatSession::getUserId, userId)
                    .one();
            if (session == null || (StrUtil.isNotBlank(session.getTitle())
                    && !Constant.DEFAULT_TITLE.equals(session.getTitle()))) {
                return;
            }

            //3. 拼接会话内容：历史消息 + 本轮回答兜底
            String conversation = buildConversation(sessionId, userId, answer);

            //4. 调用独立的标题生成 ChatClient
            String raw = titleChatClient.prompt()
                    .system(Constant.TITLE_SYSTEM_PROMPT)
                    .user(u -> u.text("会话内容：\n<conversation>\n{conversation}\n</conversation>")
                            .param("conversation", conversation))
                    .options(DashScopeChatOptions.builder().withTemperature(0.0).withMaxToken(40).build())
                    .call()
                    .content();

            //5. 清洗 + 失败兜底
            String title = cleanTitle(raw);
            if (StrUtil.isBlank(title)) {
                title = StrUtil.sub(StrUtil.blankToDefault(question, Constant.DEFAULT_TITLE), 0, TITLE_MAX_LEN);
            }

            //6. 条件回写：只写 title，不覆盖用户手动改过的标题，也不动 updateTime
            super.lambdaUpdate()
                    .eq(ChatSession::getSessionId, sessionId)
                    .eq(ChatSession::getUserId, userId)
                    .and(w -> w.isNull(ChatSession::getTitle)
                            .or().eq(ChatSession::getTitle, "")
                            .or().eq(ChatSession::getTitle, Constant.DEFAULT_TITLE))
                    .set(ChatSession::getTitle, StrUtil.sub(title, 0, 100))
                    .update();
        } catch (Exception e) {
            log.error("生成会话标题失败，sessionId={}", sessionId, e);
        } finally {
            stringRedisTemplate.delete(lockKey);
        }
    }

    /**
     * 拼出用于生成标题的会话文本
     */
    private String buildConversation(String sessionId, Long userId, String answer) {
        // 异步线程里 UserContext 为空，不能调用 ChatService.getConversationId(sessionId)，直接按规则拼
        String conversationId = userId + "_" + sessionId;
        List<Message> messageList = chatMemory.get(conversationId);

        StringBuilder sb = new StringBuilder();
        String lastAssistantText = null;
        if (CollUtil.isNotEmpty(messageList)) {
            for (Message message : messageList) {
                if (message.getMessageType() == MessageType.USER) {
                    String text = StrUtil.sub(StrUtil.blankToDefault(message.getText(), "").trim(), 0, 300);
                    if (StrUtil.isNotBlank(text)) {
                        sb.append("用户：").append(text).append('\n');
                    }
                } else if (message.getMessageType() == MessageType.ASSISTANT) {
                    String text = StrUtil.blankToDefault(message.getText(), "").trim();
                    if (StrUtil.isBlank(text)) {
                        continue;
                    }
                    lastAssistantText = text;
                    sb.append("助手：").append(StrUtil.sub(text, 0, 100)).append('\n');
                }
            }
        }
        // 流刚结束时本轮 assistant 回复可能还没写入记忆，用 outputBuilder 的完整回答补齐
        if (StrUtil.isNotBlank(answer) && !StrUtil.equals(answer.trim(), lastAssistantText)) {
            sb.append("助手：").append(StrUtil.sub(answer.trim(), 0, 100)).append('\n');
        }
        return StrUtil.sub(sb.toString(), 0, 3000);
    }

    /**
     * 清洗模型返回的标题：去换行、引号、书名号、前缀，并截断到 20 字以内
     */
    private String cleanTitle(String raw) {
        if (StrUtil.isBlank(raw)) {
            return null;
        }
        String t = raw.replaceAll("[\\r\\n]+", " ").trim();
        t = t.replaceAll("^[\\s\"“”'‘’《》【】]+", "");
        t = t.replaceAll("[\\s\"“”'‘’《》【】]+$", "");
        t = StrUtil.removePrefix(t, "标题：").trim();
        t = StrUtil.removePrefix(t, "标题:").trim();
        if (StrUtil.isBlank(t)) {
            return null;
        }
        return StrUtil.sub(t, 0, TITLE_MAX_LEN);
    }
}

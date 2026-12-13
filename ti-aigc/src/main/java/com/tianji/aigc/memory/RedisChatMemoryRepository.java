package com.tianji.aigc.memory;

import cn.hutool.core.collection.CollStreamUtil;
import cn.hutool.core.stream.StreamUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import jakarta.annotation.Resource;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.Message;
import org.springframework.data.redis.core.BoundListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
/*
 * 基于Redis实现的ChatMemoryRepository
 */

public class RedisChatMemoryRepository implements ChatMemoryRepository {
    private final String prefix;
    public static final String DEFAULT_PREFIX = "CHAT:";

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    public RedisChatMemoryRepository() {
        this.prefix = DEFAULT_PREFIX;
    }
    public RedisChatMemoryRepository(String prefix) {
        this.prefix = prefix;
    }

    @Override
    public List<String> findConversationIds() {
        Set<String> keys = this.stringRedisTemplate.keys(this.prefix + "*");
        return StreamUtil.of(keys)
                .map(key -> StrUtil.replace(key, this.prefix, ""))
                .toList();
    }

    @Override
    public List<Message> findByConversationId(String conversationId) {
        String redisKey = this.getKey(conversationId);
        BoundListOperations<String, String>  listOps = stringRedisTemplate.boundListOps(redisKey);
        List<String> messages = listOps.range(0, -1);
        return CollStreamUtil.toList(messages, MessageUtil::toMessage);
    }

    @Transactional
    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        String redisKey = this.getKey(conversationId);
        BoundListOperations<String, String>  listOps = stringRedisTemplate.boundListOps(redisKey);

        //将原有消息全部删除
        this.deleteByConversationId(conversationId);

        //保存数据到Redis中
        messages.forEach(message -> listOps.rightPush(MessageUtil.toJson(message)));
    }

    @Override
    public void deleteByConversationId(String conversationId) {
        stringRedisTemplate.delete(this.getKey(conversationId));
    }

    private String getKey(String conversationId) {
        return this.prefix + conversationId;
    }
}

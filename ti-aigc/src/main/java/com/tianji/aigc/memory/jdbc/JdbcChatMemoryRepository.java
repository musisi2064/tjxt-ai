package com.tianji.aigc.memory.jdbc;

import cn.hutool.core.collection.CollStreamUtil;
import cn.hutool.core.convert.Convert;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.tianji.aigc.entity.ChatRecord;
import com.tianji.aigc.memory.MessageUtil;
import com.tianji.aigc.service.ChatRecordService;
import com.tianji.common.utils.UserContext;
import jakarta.annotation.Resource;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.Message;

import java.sql.Wrapper;
import java.util.List;

public class JdbcChatMemoryRepository implements ChatMemoryRepository {
    @Resource
    private ChatRecordService chatRecordService;

    @Override
    public List<String> findConversationIds() {
        List<ChatRecord> chatRecordList = chatRecordService.lambdaQuery()
                .select(ChatRecord::getConversationId)
                .list();
        return CollStreamUtil.toList(chatRecordList, ChatRecord::getConversationId);
    }

    @Override
    public List<Message> findByConversationId(String conversationId) {
        List<ChatRecord> chatRecordList = chatRecordService.lambdaQuery()
                .eq(ChatRecord::getConversationId, conversationId)
                .orderByAsc(ChatRecord::getCreateTime)
                .list();

        return CollStreamUtil.toList(chatRecordList, chatRecord -> MessageUtil.toMessage(chatRecord.getData()));
    }

    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        //先删除
        this.deleteByConversationId(conversationId);
        //从conversationId中获取用户ID
        Long userId = Convert.toLong(StrUtil.subBefore(conversationId, "_", false));
        //批量保存数据到数据库
        List<ChatRecord> chatRecordList = CollStreamUtil.toList(messages, message -> ChatRecord.builder()
                .data(MessageUtil.toJson(message))
                .conversationId(conversationId)
                .creater(userId)
                .updater(userId)
                .build());
        chatRecordService.saveBatch(chatRecordList);

    }

    @Override
    public void deleteByConversationId(String conversationId) {
        /*chatRecordService.lambdaUpdate()
                .eq(ChatRecord::getConversationId, conversationId)
                .remove();*/
        LambdaQueryWrapper<ChatRecord> queryWrapper = Wrappers.<ChatRecord>lambdaQuery()
                .eq(ChatRecord::getConversationId, conversationId);
        chatRecordService.remove(queryWrapper);
    }
}

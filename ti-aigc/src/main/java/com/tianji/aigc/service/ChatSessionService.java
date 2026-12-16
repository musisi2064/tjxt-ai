package com.tianji.aigc.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.tianji.aigc.entity.ChatSession;
import com.tianji.aigc.vo.ChatSessionVO;
import com.tianji.aigc.vo.MessageVO;
import com.tianji.aigc.vo.SessionVO;

import java.util.List;
import java.util.Map;

public interface ChatSessionService extends IService<ChatSession> {

    /**
     * 创建会话session
     *
     * @param num 热门问题的数量
     * @return 会话信息
     */
    SessionVO createSession(Integer num);

    /**
     * 获取热门问题
     * @param num
     * @return
     */
    List<SessionVO.Example> hotExamples(Integer num);

    List<MessageVO> queryBySessionId(String sessionId);
    /**
     * 更新会话更新时间
     *
     * @param sessionId 会话ID，用于标识特定的聊天会话
     * @param title     保留参数（会话标题改由异步总结生成）
     * @param userId    用户ID
     */
    void update(String sessionId, String title, Long userId);

    /**
     * 异步根据整段会话内容生成标题（仅当标题为空或仍为占位标题时写入）
     *
     * @param sessionId 会话ID
     * @param userId    用户ID
     * @param question  本轮用户问题
     * @param answer    本轮助手回答
     */
    void generateTitleAsync(String sessionId, Long userId, String question, String answer);

    Map<String, List<ChatSessionVO>> queryHistorySession();

    void deleteHistorySession(String sessionId);

    void updateTitle(String sessionId, String title);
}

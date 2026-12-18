package com.tianji.aigc.service.impl;

import cn.hutool.extra.spring.SpringUtil;
import com.tianji.aigc.agent.AbstractAgent;
import com.tianji.aigc.agent.Agent;
import com.tianji.aigc.enums.AgentTypeEnum;
import com.tianji.aigc.enums.ChatEventTypeEnum;
import com.tianji.aigc.service.ChatService;
import com.tianji.aigc.vo.ChatEventVO;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.util.Map;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "tj.ai", name = "chat-type", havingValue = "ROUTE")
public class AgentServiceImp implements ChatService {
    /**
     * 聊天
     *
     * @param question  问题
     * @param sessionId 会话id
     * @return 回答内容
     */
    @Override
    public Flux<ChatEventVO> chat(String question, String sessionId) {
        //先把问题发给路由智能体，然后根据路由结果，调用对应的智能体
        Agent routerAgent = findAgentByType(AgentTypeEnum.ROUTE);
        String routeResult = routerAgent.process(question, sessionId);

        //根据routeResult获取对应的智能体
        AgentTypeEnum agentTypeEnum = AgentTypeEnum.agentNameOf(routeResult);
        //根据 agentTypeEnum 获取对应的智能体实例
        Agent agent = findAgentByType(agentTypeEnum);
        if (agent == null){
            //未查询到对应的智能体，则直接返回routeResult
            ChatEventVO chatEventVO = ChatEventVO.builder()
                    .eventData(routeResult)
                    .eventType(ChatEventTypeEnum.DATA.getValue())
                    .build();
            return Flux.just(chatEventVO, AbstractAgent.STOP_EVENT);
        }
        // 执行智能体的逻辑
        return agent.processStream(question, sessionId);

    }

    /**
     * 停止生成
     *
     * @param sessionId 会话id
     */
    @Override
    public void stop(String sessionId) {

    }
    /**
     * 根据代理类型查找对应的Agent实例
     *
     * @param agentTypeEnum 要查找的代理类型
     * @return 与给定类型匹配的Agent实例，如果未找到或类型为null则返回null
     */
    private Agent findAgentByType(AgentTypeEnum agentTypeEnum) {
        if (agentTypeEnum == null) {
            return null;
        }

        //查找Spring容器中所有类型的Agent实例
        Map<String, Agent> beansOfType = SpringUtil.getBeansOfType(Agent.class);
        //变量所有Agent实例，找到与给定类型匹配的实例
        for (Agent agent : beansOfType.values()){
            if (agent.getAgentType().equals(agentTypeEnum)){
                return agent;
            }
        }
        //返回找到的Agent实例，如果没有找到则返回null
        return null;
    }

}

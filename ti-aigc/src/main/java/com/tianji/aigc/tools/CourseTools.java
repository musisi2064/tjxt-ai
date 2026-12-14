package com.tianji.aigc.tools;

import cn.hutool.core.convert.Convert;
import cn.hutool.core.map.MapUtil;
import cn.hutool.core.util.StrUtil;
import com.tianji.aigc.config.ToolResultHolder;
import com.tianji.aigc.constants.Constant;
import com.tianji.aigc.tools.result.CourseInfo;
import com.tianji.api.client.course.CourseClient;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.stereotype.Component;

import java.util.Optional;

@RequiredArgsConstructor
@Component
public class CourseTools {

    private final CourseClient courseClient;

    @Tool(description = Constant.Tools.QUERY_COURSE_BY_ID)
    public CourseInfo queryCourseInfo(@ToolParam(description = Constant.ToolParams.COURSE_ID) Long courseId, ToolContext toolContext) {
       /* return Optional.ofNullable(courseId)
                .map(id -> CourseInfo.of(this.courseClient.baseInfo(id, true)))
                .map(courseInfo -> {
                    String requestId = MapUtil.get(toolContext.getContext(), Constant.REQUEST_ID, String.class);
                    String field = Constant.COURSEINFO + courseId;
                    ToolResultHolder.put(requestId, field, courseInfo);
                    return courseInfo;
                })
                .orElse(null);*/
        if (courseId == null) {
            return null;
        }
        CourseInfo courseInfo = CourseInfo.of(this.courseClient.baseInfo(courseId, true));

        String requestId = MapUtil.get(toolContext.getContext(), Constant.REQUEST_ID, String.class);
        String field = Constant.COURSEINFO + courseId;
        ToolResultHolder.put(requestId, field, courseInfo);

        return courseInfo;
    }
}

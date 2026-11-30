package com.gewu.module.workflow.dto;

import lombok.Data;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 工作流运行请求体：{"input": {"query": "...", ...}}
 */
@Data
public class WorkflowRunRequest {

    /** 运行输入（预置进执行上下文，节点经 {{key}} 模板引用） */
    private Map<String, Object> input = new LinkedHashMap<>();
}

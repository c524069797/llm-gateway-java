package com.arcflow.gateway.provider;

import com.arcflow.gateway.model.ChatCompletionChunk;
import com.arcflow.gateway.model.ChatCompletionRequest;
import com.arcflow.gateway.model.ChatCompletionResponse;

import java.util.Iterator;
import java.util.List;

public interface LlmProvider {

    String name();

    List<String> models();

    /** 成本权重，越高越贵，参与路由打分（costScore = 1 - costWeight） */
    double costWeight();

    ChatCompletionResponse complete(ChatCompletionRequest request);

    /** 拉模式流：取到首个 chunk 视为供应商已成功接单，此前的失败可透明降级到下一供应商 */
    Iterator<ChatCompletionChunk> stream(ChatCompletionRequest request);
}

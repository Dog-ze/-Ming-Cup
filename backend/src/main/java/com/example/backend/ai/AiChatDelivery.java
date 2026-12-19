package com.example.backend.ai;

import com.example.backend.ai.vo.AiChatResult;

/**
 * 一次问茶回答的交付凭据。SSE 控制器写出 done 后只调用 finishDelivery，等客户端回执再确认 SUCCESS；
 * 一次性调用方可使用 complete。发送 done 或读取响应失败时调用 markDeliveryUncertain，绝不能自动退款。
 */
public interface AiChatDelivery {
    AiChatResult result();

    void complete();

    /** done 帧已写出但尚未得到客户端回执，结算保持 PROCESSING，超时后进入人工核对。 */
    void finishDelivery();

    void markDeliveryUncertain(RuntimeException failure);
}

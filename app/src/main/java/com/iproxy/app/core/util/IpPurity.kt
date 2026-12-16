package com.iproxy.app.core.util

/**
 * 出口 IP 纯净度：依据加密 HTTPS IP 情报源（如用户选填的个人 iplocate.io API Key）提供的 hosting / proxy 标记判断该 IP 是
 * 机房 IP 还是住宅 IP。机房 IP（托管/数据中心）更容易被 AI 与流媒体
 * 服务限制；住宅 IP（住宅/商业宽带）纯净度更高。
 *
 * 只有拿到肯定证据才能报结论；拿不到 hosting 标记时报 UNKNOWN，不许
 * 猜一个类型出来。
 */
enum class IpPurity {
    RESIDENTIAL,
    DATACENTER,
    UNKNOWN;

    companion object {

        /**
         * 纯函数：只根据输入算结论，不联网，方便单元测试。
         *
         * @param hosting HTTPS 情报源（如 iplocate.io）或覆写测试接口的 hosting 标记（true = 机房/托管；false = 非机房；null = 未拿到）
         * @param proxy HTTPS 情报源或覆写测试接口的 proxy 标记（true = 该 IP 被标记为已知代理）
         */
        fun decide(
            hosting: Boolean?,
            proxy: Boolean?
        ): IpPurityResult {
            if (hosting == null) {
                return IpPurityResult(
                    UNKNOWN,
                    "未测出 IP 属性"
                )
            }
            if (hosting) {
                return IpPurityResult(
                    DATACENTER,
                    "机房 IP（托管/数据中心），部分服务可能限制访问"
                )
            }
            if (proxy == true) {
                return IpPurityResult(
                    RESIDENTIAL,
                    "住宅 IP，但该 IP 被标记为已知代理"
                )
            }
            return IpPurityResult(
                RESIDENTIAL,
                "住宅 IP（住宅/商业宽带），纯净度较高"
            )
        }
    }
}

data class IpPurityResult(
    val purity: IpPurity,
    val reason: String
)

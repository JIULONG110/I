package com.iproxy.app.data.model

/**
 * 流媒体 / AI 服务解锁检测：一个节点能打开哪些服务。
 *
 * 检测方法：经该节点的代理实测各服务首页的 HTTP 状态，
 * 2xx/3xx = 能打开，403/451 = 被挡（地区限制），
 * 超时/其它错误 = 未测出。只记“能打开”的服务，
 * 图标只显示能打开的；没测过或全挡住就不显示。
 */
enum class UnlockService(
    /** 存节点上用的短 key（Gson 序列化用名字，key 只是给日志/调试看的）。 */
    val key: String,
    /** 节点行里小图标上显示的短标签。 */
    val label: String,
    /** 实测的首页地址。 */
    val url: String
) {
    GPT("gpt", "GPT", "https://chatgpt.com/"),
    CLAUDE("claude", "Claude", "https://claude.ai/"),
    GEMINI("gemini", "Gemini", "https://gemini.google.com/"),
    NETFLIX("netflix", "NF", "https://www.netflix.com/");

    companion object {
        /** HTTP 状态 2xx/3xx = 能打开（3xx 多是跳到登录页，说明服务通了）。 */
        fun isAccessible(statusCode: Int): Boolean = statusCode in 200..399
    }
}

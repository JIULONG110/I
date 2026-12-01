package com.iproxy.app.data.model

/**
 * 流媒体 / AI 服务解锁检测：一个节点能打开哪些服务。
 *
 * 检测方法：经该节点的代理实测各服务首页。
 * 只看状态码不够——Claude 在不支持的地区（比如香港）也会回 200，
 * 挡人的话写在页面内容里（"Claude is only available in certain
 * regions right now"），所以要同时看状态码和页面内容：
 * 状态 2xx/3xx 且页面里没有被挡的关键词，才算能打开；
 * 状态 403/451、或页面里有被挡关键词、或撞上 Cloudflare 人机
 * 验证（"Just a moment"），都不算能打开。只记“能打开”的服务，
 * 图标只显示能打开的；没测过或全挡住就不显示。
 */
enum class UnlockService(
    /** 存节点上用的短 key（Gson 序列化用名字，key 只是给日志/调试看的）。 */
    val key: String,
    /** 节点行里小图标上显示的短标签。 */
    val label: String,
    /** 实测的首页地址。 */
    val url: String,
    /** 页面里出现这些词（忽略大小写）就说明被挡了，哪怕状态码是 200。 */
    val blockedMarkers: List<String> = emptyList()
) {
    GPT("gpt", "GPT", "https://chatgpt.com/",
        listOf("not available in your country", "isn't available in your country")),
    CLAUDE("claude", "Claude", "https://claude.ai/",
        listOf("only available in certain regions", "not available in your region", "not available here")),
    GEMINI("gemini", "Gemini", "https://gemini.google.com/",
        listOf("isn't available in your country", "not available in your country")),
    NETFLIX("netflix", "NF", "https://www.netflix.com/",
        listOf("unblocker or proxy", "using an unblocker"));

    companion object {
        /** Cloudflare 人机验证页的特征：测不出是通还是挡，算未测出。 */
        private val CHALLENGE_MARKERS = listOf("just a moment", "challenges.cloudflare.com")

        /**
         * 状态码 + 页面内容一起判断：2xx/3xx（3xx 多是跳到登录页，说明
         * 服务通了），且页面里没有被挡关键词、也不是人机验证页，才算能打开。
         */
        fun isAccessible(statusCode: Int, body: String = ""): Boolean {
            if (statusCode !in 200..399) return false
            val lowerBody = body.lowercase()
            if (lowerBody.isNotBlank() && CHALLENGE_MARKERS.any { lowerBody.contains(it) }) return false
            return true
        }

        /** 带各服务被挡关键词的判断：页面里有被挡词就不算能打开。 */
        fun isAccessible(service: UnlockService, statusCode: Int, body: String = ""): Boolean {
            if (!isAccessible(statusCode, body)) return false
            val lowerBody = body.lowercase()
            if (lowerBody.isNotBlank() && service.blockedMarkers.any { lowerBody.contains(it) }) return false
            return true
        }
    }
}

package com.voiceagent.app.agent

sealed class LocalCommand {
    data object Stop : LocalCommand()
    data class Scroll(val direction: String) : LocalCommand()
    data object Back : LocalCommand()
    data object Home : LocalCommand()
    data object Recents : LocalCommand()
    data class OpenApp(val appName: String) : LocalCommand()
    data class ClickIndex(val index: Int) : LocalCommand()
}

object LocalCommandRouter {
    private val stopWords = setOf("停", "停止", "取消", "停一下", "别动", "stop", "cancel")
    private val scrollDownWords = setOf("往下滑", "向下滑", "向下滚动", "下滑", "滑一下", "翻页", "下一页", "scroll down")
    private val scrollUpWords = setOf("往上滑", "向上滑", "向上滚动", "上滑", "上一页", "scroll up")
    private val scrollLeftWords = setOf("往左滑", "向左滑", "左滑", "scroll left")
    private val scrollRightWords = setOf("往右滑", "向右滑", "右滑", "scroll right")
    private val backWords = setOf("返回", "返回上一页", "退回", "back")
    private val homeWords = setOf("回桌面", "回到桌面", "主页", "回主页", "home")
    private val recentsWords = setOf("多任务", "最近任务", "后台任务")

    private val openOnlyRegex = Regex("^(?:帮我|请)?打开\\s*([^，,。！？!?.\\s]{1,12})$")
    private val clickIndexRegex = Regex("^(?:点|点击)\\s*(?:第)?(\\d{1,3})(?:号)?$")

    fun parse(rawText: String): LocalCommand? {
        val text = rawText.trim()
            .trimEnd('。', '！', '？', '.', '!', '?', '，', ',')
            .lowercase()

        if (text.isEmpty()) return null
        if (text in stopWords) return LocalCommand.Stop
        if (text in scrollDownWords) return LocalCommand.Scroll("down")
        if (text in scrollUpWords) return LocalCommand.Scroll("up")
        if (text in scrollLeftWords) return LocalCommand.Scroll("left")
        if (text in scrollRightWords) return LocalCommand.Scroll("right")
        if (text in backWords) return LocalCommand.Back
        if (text in homeWords) return LocalCommand.Home
        if (text in recentsWords) return LocalCommand.Recents

        clickIndexRegex.matchEntire(text)?.let { m ->
            val idx = m.groupValues[1].toIntOrNull()
            if (idx != null && idx > 0) return LocalCommand.ClickIndex(idx)
        }

        // Only shortcut pure "打开XXX"; multi-step commands like "打开淘宝搜拍立得" go to the LLM.
        openOnlyRegex.matchEntire(text)?.let { m ->
            val app = m.groupValues[1]
            if (!app.contains("然后") && !app.contains("并") && !app.contains("搜")) {
                return LocalCommand.OpenApp(app)
            }
        }

        return null
    }
}

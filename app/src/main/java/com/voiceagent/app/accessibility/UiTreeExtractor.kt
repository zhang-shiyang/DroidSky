package com.voiceagent.app.accessibility

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

data class UiElement(
    val index: Int,
    val label: String,
    val role: String,
    val bounds: Rect,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checked: Boolean?,
    val viewId: String?
)

data class ScreenSnapshot(
    val packageName: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val elements: List<UiElement>,
    val summaryText: String
)

object UiTreeExtractor {
    private const val MAX_ELEMENTS = 120
    private const val MAX_DEPTH = 32

    fun extract(
        root: AccessibilityNodeInfo?,
        screenWidth: Int,
        screenHeight: Int
    ): ScreenSnapshot {
        if (root == null) {
            return ScreenSnapshot(
                packageName = "unknown",
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                elements = emptyList(),
                summaryText = "(当前无法读取界面控件)"
            )
        }

        val packageName = root.packageName?.toString() ?: "unknown"
        val elements = mutableListOf<UiElement>()
        val seenBounds = HashSet<String>()

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_DEPTH || elements.size >= MAX_ELEMENTS) return
            if (!node.isVisibleToUser) return

            // Privacy guard: never read text from password fields.
            if (node.isPassword) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (!rect.isEmpty) {
                    elements.add(
                        UiElement(
                            index = elements.size + 1,
                            label = "[密码输入框-受保护]",
                            role = "PasswordField",
                            bounds = rect,
                            clickable = node.isClickable,
                            editable = true,
                            scrollable = false,
                            checked = null,
                            viewId = null
                        )
                    )
                }
                return
            }

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val validRect = rect.width() > 4 && rect.height() > 4 &&
                rect.right > 0 && rect.bottom > 0 &&
                rect.left < screenWidth && rect.top < screenHeight

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val label = when {
                text.isNotEmpty() && desc.isNotEmpty() && text != desc -> "$text ($desc)"
                text.isNotEmpty() -> text
                desc.isNotEmpty() -> desc
                else -> ""
            }.take(80)

            val clickable = node.isClickable
            val editable = node.isEditable
            val scrollable = node.isScrollable
            val role = node.className?.toString()?.substringAfterLast('.') ?: "View"
            val viewId = node.viewIdResourceName?.substringAfterLast('/')

            val meaningful = validRect && (label.isNotEmpty() || clickable || editable)
            if (meaningful) {
                val key = "${rect.left},${rect.top},${rect.right},${rect.bottom}:$label"
                if (seenBounds.add(key)) {
                    elements.add(
                        UiElement(
                            index = elements.size + 1,
                            label = if (label.isNotEmpty()) label else (viewId ?: role),
                            role = role,
                            bounds = rect,
                            clickable = clickable,
                            editable = editable,
                            scrollable = scrollable,
                            checked = if (node.isCheckable) node.isChecked else null,
                            viewId = viewId
                        )
                    )
                }
            }

            for (i in 0 until node.childCount) {
                val child = node.getChild(i)
                walk(child, depth + 1)
            }
        }

        walk(root, 0)

        val sb = StringBuilder()
        sb.appendLine("当前应用包名: $packageName | 屏幕尺寸: ${screenWidth}x${screenHeight}")
        sb.appendLine("可见控件列表 (编号 [N] 角色 \"文本\" 中心点(x,y) 属性):")
        for (el in elements) {
            val attrs = buildList {
                if (el.clickable) add("可点击")
                if (el.editable) add("可输入")
                if (el.scrollable) add("可滚动")
                if (el.checked != null) add(if (el.checked) "已选中" else "未选中")
            }.joinToString(",")
            val attrStr = if (attrs.isNotEmpty()) " [$attrs]" else ""
            sb.appendLine("[${el.index}] ${el.role} \"${el.label}\" (${el.bounds.centerX()},${el.bounds.centerY()})$attrStr")
        }

        return ScreenSnapshot(
            packageName = packageName,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            elements = elements,
            summaryText = sb.toString()
        )
    }
}

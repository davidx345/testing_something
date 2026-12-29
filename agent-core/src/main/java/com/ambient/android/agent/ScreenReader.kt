package com.ambient.android.agent

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.ambient.android.contracts.ScreenBounds
import com.ambient.android.contracts.ScreenNode
import com.ambient.android.contracts.ScreenState
import com.ambient.android.contracts.CredentialRedaction
import org.json.JSONArray
import org.json.JSONObject

class ScreenReader(private val rootProvider: (Int) -> AccessibilityNodeInfo?) : ScreenSource {
    override fun read(displayId: Int): ScreenState {
        val root = rootProvider(displayId) ?: return ScreenState(displayId, "", emptyList(), "No accessibility tree")
        val packageName = root.packageName?.toString().orEmpty()
        val nodes = mutableListOf<ScreenNode>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>().apply { add(root to 0) }
        val visited = HashSet<AccessibilityNodeInfo>()
        while (queue.isNotEmpty() && visited.size < 500) {
            val (node, depth) = queue.removeFirst()
            if (depth > 32 || !visited.add(node)) continue
            if (node.isVisibleToUser) {
                val bounds = Rect().also { node.getBoundsInScreen(it) }
                val snapshot = ScreenNode(
                    if (node.isEditable || node.isPassword) "[REDACTED]" else CredentialRedaction.redact(packageName, node.text?.toString().orEmpty()).take(200),
                    if (node.isPassword) "[REDACTED]" else CredentialRedaction.redact(packageName,
                        if (node.isEditable) node.hintText?.toString().orEmpty() else node.contentDescription?.toString().orEmpty()).take(200),
                    node.viewIdResourceName.orEmpty(), ScreenBounds(bounds.left, bounds.top, bounds.right, bounds.bottom),
                    node.isClickable, node.isEditable, node.isEnabled, node.isPassword, node.inputType,
                )
                nodes.add(if (HandoffPolicy.isSecure(snapshot) && snapshot.editable) snapshot.copy(text = "[REDACTED]") else snapshot)
            }
            for (index in 0 until node.childCount.coerceAtMost(500)) {
                if (queue.size + visited.size >= 500) break
                node.getChild(index)?.let { queue.addLast(it to depth + 1) }
            }
        }
        return ScreenState(displayId, root.packageName?.toString().orEmpty(), nodes,
            if (queue.isNotEmpty()) "Screen tree exceeds the 500-node limit" else null)
    }

    companion object {
        fun summary(state: ScreenState): String {
            val nodes = JSONArray()
            for (node in state.nodes) nodes.put(JSONObject().put("text", node.text).put("contentDescription", node.description)
                .put("viewId", node.viewId).put("bounds", JSONArray(listOf(node.bounds.left, node.bounds.top, node.bounds.right, node.bounds.bottom)))
                .put("clickable", node.clickable).put("editable", node.editable).put("password", node.password))
            return JSONObject().put("package", state.packageName).put("displayId", state.displayId).put("nodes", nodes).toString()
        }
    }
}

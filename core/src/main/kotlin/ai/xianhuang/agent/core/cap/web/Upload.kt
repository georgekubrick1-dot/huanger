package ai.xianhuang.agent.core.cap.web

import ai.xianhuang.agent.core.uistate.withPortRef
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.declaredBy
import ai.xianhuang.agent.core.tool.dispatched
import ai.xianhuang.agent.core.agent.EffectExpect
import ai.xianhuang.agent.core.agent.EffectKind
import ai.xianhuang.agent.core.tool.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import ai.xianhuang.agent.core.workspace.WorkspacePathCheck
import ai.xianhuang.agent.core.uistate.action

/**
 * 把工作区里的文件交给页面上的文件控件;要点文件控件,和点击一样判不可逆。
 * 做法是真实点一下、接住页面弹出的文件选择框,所以点的可以是文件输入框本身(role file),也可以是页面自己做的「选择文件」按钮
 * (常见写法把真正的输入框藏起来,读屏里没有它);点了没弹出选择框时端口报 upload_not_opened。
 */
internal object Upload : WebTool {
    override val deferred = true
    override val verb = Verb.Upload
    override val label = "上传文件"
    override val risk = Risk.External
    override val gateTarget = GateTarget.FileControl
    override val logged = true
    override val wideTarget = true
    override val def = ToolDef("web_upload",
        Prompts.tool("web_upload", "max_files" to UPLOAD_MAX_FILES, "workspace" to WORKSPACE_PREFIX),
        mapOf(
            "ref" to str("ref of the file input (role file) or of the page's own button for choosing files, from the latest web_observe/web_list_elements."),
            "snapshotId" to str("snapshotId of that web_observe/web_list_elements result."),
            "paths" to buildJsonObject {
                put("type", "array"); put("description", "1-$UPLOAD_MAX_FILES workspace paths, e.g. /workspace/inbox/photo.jpg.")
                put("minItems", 1); put("maxItems", UPLOAD_MAX_FILES); put("items", buildJsonObject { put("type", "string") })
            },
        ), listOf("ref", "snapshotId", "paths"))

    /** F3/E:文件交给控件只算派发;账本期望之后在页面上读到第一个文件的名字。 */
    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution = upload(a, ctx).declaredBy(setOf("path_outside_workspace", "file_not_found")) { r ->
        val first = a.strList("paths", 1, UPLOAD_MAX_FILES)?.firstOrNull()?.trim()?.substringAfterLast('/').orEmpty()
        r.dispatched(if (first.isEmpty()) null else EffectExpect.Present(first).toJson(EffectKind.Other))
    }

    private suspend fun upload(a: Args, ctx: ToolContext): ToolExecution {
        val ref = a.ref()!!
        val paths = a.strList("paths", 1, UPLOAD_MAX_FILES)!!.map(String::trim)
        // 没接工作区检查时一律当越界:宁可传不了,不能把工作区外的文件交给页面
        val pathCheck = ctx.workspacePath ?: { WorkspacePathCheck.Outside }
        for (p in paths) {
            val check = if (!workspaceShaped(p)) WorkspacePathCheck.Outside else pathCheck(p)
            when (check) {
                WorkspacePathCheck.Outside -> return fail("path_outside_workspace",
                    Feedback.format("upload.outside", "path" to p, "workspace" to WORKSPACE_PREFIX))
                WorkspacePathCheck.NotFound -> return fail("file_not_found", Feedback.format("upload.not_found", "path" to p))
                WorkspacePathCheck.Ok -> Unit
            }
        }
        // 稳定编号开着时,模型手里的编号要先换回端口编号与端口那一屏;过期原因原样交给统一的 ref_expired
        return ctx.withPortRef(ref) { r -> ctx.action(ctx.web!!.upload(r!!.first, r.second, paths)) }
    }

    /** /workspace/ 下、没有 . 和 .. 段、没有连续斜杠的路径;其余交给 app 侧规范化后再判。 */
    private fun workspaceShaped(p: String): Boolean {
        if (!p.startsWith(WORKSPACE_PREFIX) || "//" in p) return false
        return p.removePrefix(WORKSPACE_PREFIX).split('/').none { it == "." || it == ".." || it.isEmpty() }
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) =
        (o["paths"] as? JsonArray)?.joinToString(", ") { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }
}

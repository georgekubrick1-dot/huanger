package ai.xianhuang.agent.account

import ai.xianhuang.agent.core.model.ModelSession
import android.util.Log
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import java.net.URLEncoder

/*
 * 路书(服务端 后端仓库 的 modules/huanger/routebook,前缀 /v1/huanger):
 * 用户本人授权(见 RouteConsent)后把办成的路线上传、服务端去隐私生成路书;按包名拉取已发布的路书作参考;回报执行结果;
 * 查看与撤回我的分享;路书广场。所有返回按「未知字段忽略、新字段可选」解析,服务端加字段不影响老版本。
 */

/** 分享被拒收(服务端 400 invalid_route 等校验错误):[message] 是给用户看的原话,如「路线里有疑似个人信息，未收」。 */
/** [reason]:服务器的拒收分类(routebook-rules 的拒收原因,如 `blind_taps`、`sensitive`);老服务器没给为 null。 */
/** [field]:格式错误时服务器给的第一处出错字段路径,只打日志用,不给用户看;没给为 null。 */
class RoutebookRejected(message: String, val code: String? = null, val reason: String? = null, val field: String? = null) : Exception(message)

/**
 * PUT /routebook/drafts 的结果(路书 v3,后端 docs/routebook-v3-contract.md)。一本路书 = 一个目标,下面可以有多条路径。
 * [created] 为 false:没办成或(去隐私、合并后的)步数不够,服务端什么都没存,看 [publish] 的 missing。
 * [lifecycle]:`pending` 待分享(出现在我的路书,可手动分享)/ `shared` 已分享(开了自动分享)/ `generated` 已生成
 * (去隐私检查没过,服务端存档,App 不展示,当作「已记录」,不提示失败)。
 * [role]:pioneer(开路人)或 contributor(贡献人);[match]:new_book、new_path、same_path;[percent] 返点比例,[reason] 一句话说明。
 * 返点生成即返,与 [lifecycle] 无关。字段全按可选解析,返点金额一律以 [rebate] 为准。
 */
@Serializable
data class ShareResult(
    val created: Boolean = true,
    val shareId: String? = null,
    val bookId: String? = null,
    val lifecycle: String? = null,
    val rebate: Double = 0.0,
    val reason: String? = null,
    val pathId: String? = null,
    val role: String? = null,
    val match: String? = null,
    val percent: Int? = null,
    /** 少返或不返的原因(上限、24 小时、没报名大赛);照常返为 null。和 [reason] 一起原样给用户看。 */
    val rebateNote: String? = null,
    /** 离生成路书还差什么([created] 为 false 时看它)。 */
    val publish: PublishGate? = null,
    // 0.7.2(契约 §2.6):role 改为 pioneer(办成)/ fixer(没办成);percent、rebate 恒 0
    val outcome: String? = null,
    /** 出了的卡片(CardDetail 投影);generated 时为 null。 */
    val card: JsonObject? = null,
    /** passed / queued / blocked;没走到内容检查为 null。 */
    val moderation: String? = null,
    val scoring: ShareScoring? = null,
    /** 这次分享对应那条线分享后的状态,用来弹升级。 */
    val line: PioneerLevel? = null,
) {
    /** 出了的卡片;没出或读不出为 null。 */
    val routeCard: ai.xianhuang.agent.core.routebook.RouteCard? get() = card?.let {
        runCatching { RoutebookClient.json.decodeFromJsonElement(ai.xianhuang.agent.core.routebook.RouteCard.serializer(), it) }.getOrNull()
    }
    /** 修路人(没办成的分享)。 */
    val fixer: Boolean get() = role == ROLE_FIXER
    /** 规整后的 match;不认识为 null。 */
    val kind: String? get() = match?.takeIf { it == MATCH_NEW_BOOK || it == MATCH_NEW_PATH || it == MATCH_SAME_PATH }

    /** 开路人:服务器说 pioneer,或没给 role 时 match 是新路书。 */
    val pioneer: Boolean get() = role?.let { it == ROLE_PIONEER } ?: (kind == MATCH_NEW_BOOK)

    /** 用户看得到的状态:待分享 / 已分享;没生成或只是存档(generated)为 null,界面当「已记录」。 */
    val visible: String? get() = lifecycle?.takeIf { created && (it == STATUS_PENDING || it == STATUS_SHARED) }

    companion object {
        const val ROLE_PIONEER = "pioneer"
        const val ROLE_CONTRIBUTOR = "contributor"
        const val ROLE_FIXER = "fixer"
        const val MATCH_NEW_BOOK = "new_book"
        const val MATCH_NEW_PATH = "new_path"
        const val MATCH_SAME_PATH = "same_path"
        const val STATUS_PENDING = "pending"
        const val STATUS_SHARED = "shared"
    }
}

/**
 * GET /routebook 拉到的一本已发布路书。新服务端给 [paths](每条 {id, steps, route:{steps:[…]}, uses, successRate},
 * 已按步数从少到多排好);老服务端只给书上的 [steps]。步骤原样保留(执行端自己解释 tool/argsJson/target/before/after),
 * 解析见 ReferenceBook.parse。
 */
@Serializable
data class SharedBook(
    val id: String,
    val task: String = "",
    val slots: Int = 0,
    val packages: List<String> = emptyList(),
    val appVersions: Map<String, String> = emptyMap(),
    val steps: JsonArray = JsonArray(emptyList()),
    val contributors: Int = 0,
    val successRate: Double? = null,
    val status: String = "",
    val pioneer: String? = null,
    val paths: JsonArray? = null,
)

/** POST /routebook/:id/result 回来的路书概况。 */
@Serializable
data class BookView(
    val id: String,
    val task: String = "",
    @SerialName("package") val packageName: String = "",
    val status: String = "",
    val steps: Int = 0,
    val contributors: Int = 0,
    val uses: Int = 0,
    val successes: Int = 0,
    val failures: Int = 0,
    val createdAt: Long? = null,
    val publishedAt: Long? = null,
    val note: String? = null,
)

/**
 * 我的路书里的一条(GET /me/routes,只有待分享 `pending` 和已分享 `shared`;已生成、撤回、书已不在的服务端不给)。
 * [role] 是我在这本路书里的角色(pioneer / contributor),[steps] 是这条路径的步数,[sharedAt] 分享时刻(毫秒,待分享为 null)。
 */
@Serializable
data class MyShare(
    val id: String,
    val at: Long = 0,
    val task: String = "",
    @SerialName("package") val packageName: String = "",
    /** 服务端给的 App 名(可能没有),见 [ai.xianhuang.agent.ui.AppNames]。 */
    val appName: String? = null,
    val steps: Int = 0,
    val rebate: Double = 0.0,
    val status: String = "",
    val sharedAt: Long? = null,
    val uses: Int = 0,
    val role: String? = null,
    val pathId: String? = null,
    val bookId: String? = null,
    val match: String? = null,
    val percent: Int? = null,
    val source: String? = null,
    /** 这次分享时的手机(小写标准值如 honor、vivo);没有为 null。 */
    val brand: String? = null,
    val model: String? = null,
    val osVersion: String? = null,
) {
    val isPioneer: Boolean get() = role == ShareResult.ROLE_PIONEER
    val pending: Boolean get() = status == ShareResult.STATUS_PENDING
    val shared: Boolean get() = status == ShareResult.STATUS_SHARED
}

/**
 * 一份分享离生成路书还差什么(达成目标且有效步数 ≥ [minSteps],门槛服务器取配置):[missing] 是原因码
 * (`goal_not_achieved`、`too_few_steps`;不认识的码界面忽略),达标为空。
 */
@Serializable
data class PublishGate(
    val qualified: Boolean = false,
    val achieved: Boolean = false,
    val steps: Int = 0,
    val minSteps: Int = 0,
    val missing: List<String> = emptyList(),
) {
    val goalMissing: Boolean get() = GOAL_NOT_ACHIEVED in missing
    val stepsMissing: Boolean get() = TOO_FEW_STEPS in missing

    companion object {
        const val GOAL_NOT_ACHIEVED = "goal_not_achieved"
        const val TOO_FEW_STEPS = "too_few_steps"
    }
}

/** 我的路书汇总:[total] = [pending] + [shared]。 */
@Serializable
data class MyRoutesSummary(
    val total: Int = 0,
    val pending: Int = 0,
    val shared: Int = 0,
    val helped: Int = 0,
    val rebate: Double = 0.0,
    val pioneer: Int = 0,
)

/**
 * 主站成长体系里的「开路人」勋章等级(GET /me/routes 的 pioneerLevel)。字段全可选:缺了的不显示,整个缺失时不显示勋章。
 * [next] 是升到下一级还要的积分,可能是数字,也可能是 {points|need|threshold, name?} 对象(见 [nextPoints])。
 */
@Serializable
data class PioneerLevel(
    val code: String? = null,
    val name: String? = null,
    val level: Int? = null,
    val points: Double? = null,
    val next: JsonElement? = null,
) {
    /** 下一级的门槛积分;已满级或没给为 null。 */
    val nextPoints: Double? get() = when (val n = next) {
        is kotlinx.serialization.json.JsonPrimitive -> n.content.toDoubleOrNull()
        is JsonObject -> listOf("points", "threshold", "need").firstNotNullOfOrNull { k ->
            (n[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()
        }
        else -> null
    }
}

/** GET /me/routes。[pioneerLevel] 老服务端没有为 null。 */
@Serializable
data class MyRoutes(
    val items: List<MyShare> = emptyList(),
    val summary: MyRoutesSummary = MyRoutesSummary(),
    val pioneerLevel: PioneerLevel? = null,
)

/** 路书广场里的一条。 */
@Serializable
data class PlazaItem(
    val id: String,
    val task: String = "",
    @SerialName("package") val packageName: String? = null,
    val appName: String? = null,
    val steps: Int = 0,
    val contributors: Int = 0,
    val uses: Int = 0,
    val successRate: Double? = null,
    val pioneer: String? = null,
    val publishedAt: Long? = null,
    /** 可用路径条数与其中最短的步数(新服务端);老服务端只有 [steps]。 */
    val paths: Int? = null,
    val shortestSteps: Int? = null,
    /** 详情里才有:各条路径(步数少的在前,最多 10 条)。 */
    val pathList: List<PlazaPath> = emptyList(),
    /** 点赞数(0.6.11;只做展示与排序参考,不计返点)。老服务端没有为 0。 */
    val likeCount: Int = 0,
    // 以下只在详情里有(0.6.11 详情页改版),老服务端没有时界面不显示对应分区
    val likedByMe: Boolean = false,
    val builders: List<PlazaBuilder> = emptyList(),
    val others: PlazaOthers? = null,
    val mine: PlazaMine? = null,
    val appVersions: Map<String, String> = emptyMap(),
    val updatedAt: Long? = null,
    /**
     * 0.6.15 服务端:代表路径(最短的;按品牌筛选时是该品牌里最短的)录制时的手机。[brand] 是小写标准值,未知为 unknown;
     * 老服务端不给为 null,界面不显示品牌。[brands] 是可用路径覆盖的品牌。
     */
    val brand: String? = null,
    val model: String? = null,
    val osVersion: String? = null,
    val brands: List<String> = emptyList(),
    /** 详情里才有:跟系统设置有关(各品牌界面不同),详情显示品牌与机型。老服务端没有为 false。 */
    val systemRelated: Boolean = false,
) {
    /** 显示用的步数:服务端给的最短路径步数;没给时取 [pathList] 里最短的;都没有用 [steps]。 */
    val shownSteps: Int get() = shortestSteps ?: pathList.mapNotNull { it.stepCount }.minOrNull() ?: steps
}

@Serializable
data class PlazaPage(val items: List<PlazaItem> = emptyList(), val next: String? = null, val nextCursor: String? = null) {
    /** 下一页游标:服务端字段是 nextCursor,早期是 next。 */
    val cursor: String? get() = nextCursor ?: next
}

/** 广场可选品牌(GET /routebook/plaza/brands,0.6.15):[brand] 小写标准值,[label] 中文名,[count] 有这个品牌路径的书的本数。 */
@Serializable
data class PlazaBrand(val brand: String = "", val label: String = "", val count: Int = 0)

@Serializable
private data class BrandsResponse(val brands: List<PlazaBrand> = emptyList())

/** 广场详情里给人看的一步:[action] 是动作类别,[label] 是说明文字。 */
@Serializable
data class PlazaStep(val action: String = "", val label: String = "", val fixedBy: StepFix? = null)

/** 这一步是谁修的([nick] 打码昵称)、为什么([note] 可能没有)。 */
@Serializable
data class StepFix(val nick: String = "", val note: String? = null)

/** 共建者角色:开路人、修路人、验证人(走通已有路径)。 */
object BuilderRole {
    const val PIONEER = "pioneer"
    const val FIXER = "fixer"
    const val VERIFIER = "verifier"
}

/** 详情里的一位共建者:[share] 是他在本书返点里占的百分比(只显示比例,不显示点数)。 */
@Serializable
data class PlazaBuilder(
    val nick: String = "",
    val role: String = BuilderRole.VERIFIER,
    val paths: Int = 0,
    val fixedSteps: List<Int> = emptyList(),
    val share: Int = 0,
    val firstAt: Long? = null,
)

@Serializable
data class PlazaOthers(val count: Int = 0, val share: Int = 0)

/** 我在这本书上的贡献(只给本人)。 */
@Serializable
data class PlazaMine(val role: String = BuilderRole.VERIFIER, val shares: Int = 0, val share: Int = 0, val rebate: Int = 0)

/** 路径走出它的人。 */
@Serializable
data class PathBuilder(val nick: String = "", val role: String = BuilderRole.PIONEER)

/** 点赞 / 取消点赞后服务器给的状态。 */
@Serializable
data class LikeState(val likeCount: Int = 0, val likedByMe: Boolean = false)

/** 广场详情里的一条路径:步数、成功率(0–100 或 0–1)、被用次数,[stepList] 是这条路径给人看的摘要(可能没有)。 */
@Serializable
data class PlazaPath(
    val id: String = "",
    /** 步数;也认步骤摘要数组(见 [stepCount])。 */
    val steps: JsonElement? = null,
    val successRate: Double? = null,
    val uses: Int = 0,
    val stepList: List<PlazaStep> = emptyList(),
    val builder: PathBuilder? = null,
    /** 这条路径录制时的手机(0.6.15 服务端);老服务端为 null。 */
    val brand: String? = null,
    val model: String? = null,
    val osVersion: String? = null,
) {
    val stepCount: Int? get() = when (val s = steps) {
        is kotlinx.serialization.json.JsonPrimitive -> s.content.toDoubleOrNull()?.toInt()
        is JsonArray -> s.size
        else -> null
    }
}

/**
 * 广场详情:服务端回 `{book:{…, pathList:[…]}}`(路径在书里);老形状的 [steps]、[paths] 放在外层也认。
 * [allPaths] 是合起来的各条路径(按步数从少到多),[shownSteps] 是给人看的步骤(最短那条路径的摘要)。
 */
@Serializable
data class PlazaDetail(val book: PlazaItem, val steps: List<PlazaStep> = emptyList(), val paths: List<PlazaPath> = emptyList()) {
    val allPaths: List<PlazaPath> get() = book.pathList.ifEmpty { paths }
    val shownSteps: List<PlazaStep> get() = steps.ifEmpty { allPaths.firstOrNull()?.stepList.orEmpty() }
}

@Serializable
private data class ItemResponse(val item: MyShare? = null)

@Serializable
private data class BooksResponse(val books: List<SharedBook> = emptyList())

@Serializable
private data class BookResponse(val book: BookView? = null, val path: PathView? = null)

/** POST /routebook/:bookId/paths/:pathId/result 回来的那条路径。 */
@Serializable
data class PathView(val id: String = "", val steps: Int = 0, val uses: Int = 0, val successRate: Double? = null)

/** 广场排序。 */
enum class PlazaSort(val wire: String) { Hot("hot"), New("new"), Likes("likes") }

/**
 * 路书接口,基址 [HuangerAccount.routebookBase](= HUANGER_API);
 * 登录头、设备头、会话头与错误处理复用 [HuangerAccount]。
 * 分享前必须已有路书分享授权(由调用方查 [RouteConsent.granted];服务端也会按 consent 字段拒收)。
 * 网络与登录错误抛 [HuangerError];分享被拒收抛 [RoutebookRejected]。
 */
class RoutebookClient internal constructor(private val api: HuangerApi) {
    constructor(account: HuangerAccount) : this(account.routebookApi)

    /**
     * 上传一条路线的原始控件树(PUT /routebook/drafts,路书 v3)。[body] 是完整请求体 `{consent:'route-v3', task, session?, goal, tree, …}`。
     * 带 session 时同时放进 X-Huanger-Session 头(与模型调用同一会话号,服务端按它算返点)。
     * 格式不对(400 invalid_route)抛 [RoutebookRejected];限流(429 routebook_limit)、网络与登录错误抛 [HuangerError]。
     */
    suspend fun share(body: JsonObject): ShareResult {
        val session = (body["session"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
        val o = try {
            api.put("/routebook/drafts", body, session?.let { mapOf(HuangerAccount.SESSION_HEADER to it) }.orEmpty())
        } catch (e: HuangerError) {
            if (e.status == 400 || e.code == "invalid_route") {
                // 格式错误时服务器在 details.field 给第一处出错的字段路径:只进日志好查,不给用户看
                runCatching { Log.w(TAG, "draft rejected status=${e.status} code=${e.code} reason=${e.reason} field=${e.field}") }
                throw RoutebookRejected(e.message ?: "路书格式不对", e.code, e.reason, e.field)
            }
            throw e
        }
        return json.decodeFromJsonElement(o)
    }

    /**
     * 手动分享我的一条待分享(POST /me/routes/:shareId/share),返回分享后的那条。已经分享过的服务端回 409 `not_pending`,
     * 不在了(撤回、书已不在)回 404 `not_found`,都抛 [HuangerError] 由界面按码提示。
     */
    suspend fun shareMine(shareId: String): MyShare? {
        val o = api.post("/me/routes/${enc(shareId)}/share", JsonObject(emptyMap()))
        return runCatching { json.decodeFromJsonElement<ItemResponse>(o).item }.getOrNull()
    }

    /**
     * 按包名拉已发布的路书(服务器最多给 10 本);没有包名时不发请求。
     * [prefer] 是执行路书卡片时这一段的 knowledgeRefs(rp_…,最多 10 个,契约 §3.10):服务端把这些路径排在最前。
     */
    suspend fun download(packages: List<String>, prefer: List<String> = emptyList()): List<SharedBook> {
        val list = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (list.isEmpty()) return emptyList()
        val ids = prefer.filter { ai.xianhuang.agent.core.routebook.CardWire.PATH_ID.matches(it) }.distinct().take(MAX_PREFER)
        val q = "/routebook?packages=" + enc(list.joinToString(",")) + (if (ids.isEmpty()) "" else "&prefer=" + enc(ids.joinToString(",")))
        return json.decodeFromJsonElement<BooksResponse>(api.get(q)).books
    }

    // ---- 路书卡片执行侧(0.7.2,契约 §3.5、§3.6;列表、详情、「用这个」在 account/cardui) ----

    /** 执行回报。`useId` 不对 404,下架 410(调用方停掉这张卡的定时)。 */
    suspend fun reportCard(shareId: String, report: CardRunReport): CardReportResult {
        val body = json.encodeToJsonElement(CardRunReport.serializer(), report) as JsonObject
        return json.decodeFromJsonElement(api.post("/routebook/cards/${enc(shareId)}/result", body))
    }

    /** 批量查状态(定时 / 跟随触发前);最多 50 个,不合格的 id 不发。 */
    suspend fun cardStates(ids: List<String>): Map<String, String> {
        val list = ids.filter { ai.xianhuang.agent.core.routebook.CardWire.SHARE_ID.matches(it) }.distinct().take(50)
        if (list.isEmpty()) return emptyMap()
        val o = api.get("/routebook/cards/states?ids=" + list.joinToString(","))
        return (o["states"] as? JsonObject)?.mapValues { (_, v) -> (v as? kotlinx.serialization.json.JsonPrimitive)?.content ?: CardState.MISSING }.orEmpty()
    }


    /**
     * 回报按路书的某条路径执行的结果(POST /routebook/:bookId/paths/:pathId/result);[steps] 为实际步数(0..500,不知道给 null)。
     * 服务端已没有书级的回报接口:没有 [pathId] 的(老缓存里的路书)不报,返回 null。路书不存在抛 [HuangerError](404)。
     * 返回的概况按可选解析,读不出时为 null。
     */
    suspend fun report(bookId: String, pathId: String?, ok: Boolean, steps: Int?): PathView? {
        if (pathId.isNullOrBlank()) return null
        val body = buildJsonObject { put("ok", ok); steps?.let { put("steps", it) } }
        val id = enc(bookId)
        val path = enc(pathId)
        val reply = api.post("/routebook/$id/paths/$path/result", body)
        return runCatching { json.decodeFromJsonElement<BookResponse>(reply).path }.getOrNull()
    }

    suspend fun mine(): MyRoutes = json.decodeFromJsonElement(api.get("/me/routes"))

    /**
     * 上报一次本机没分享成(POST /routebook/client-rejections,后端 ADR 0037):只有原因码 [reason]、路线主 App 的包名 [pkg]
     * 和来源 [source](`auto` 自动分享 / `manual` 手动分享),不带原话、路线和个人信息。服务端开关关着时也回 200。
     * 失败抛 [HuangerError](后端还没部署这个接口时是 404),由调用方静默处理。
     */
    suspend fun reportRejection(reason: String, pkg: String?, source: String) {
        val body = buildJsonObject {
            // 这个统计接口的授权字样仍是 route-v1(后端 routebook-rules.ts ROUTE_CONSENT)
            put("consent", REJECTION_CONSENT)
            put("reason", reason)
            pkg?.takeIf { PACKAGE.matches(it) }?.let { put("package", it) }
            put("source", source)
        }
        api.post("/routebook/client-rejections", body)
    }

    /**
     * 「路书自动分享」开关(0.6.19.0,GET /routebook/settings,按账号存在服务端,后写赢,契约同 /records/settings)。
     * 返回 (autoShare, updatedAt);服务端没设过时 autoShare 为 null。
     */
    suspend fun autoShareSetting(): Pair<Boolean?, Long> = parseSetting(api.get("/routebook/settings"))

    /**
     * 改「路书自动分享」(PUT /routebook/settings)。关闭时账号还有进行中的大赛报名,服务端回 409 `enrollment_active`,
     * 抛 [HuangerError](code = enrollment_active);用户确认作废报名后带 [confirmVoid] 重发。
     */
    suspend fun putAutoShare(on: Boolean, updatedAt: Long?, confirmVoid: Boolean = false): Pair<Boolean?, Long> {
        val body = buildJsonObject {
            put("autoShare", on)
            updatedAt?.takeIf { it > 0 }?.let { put("updatedAt", it) }
            if (confirmVoid) put("confirmVoid", true)
        }
        return parseSetting(api.put("/routebook/settings", body))
    }

    private fun parseSetting(o: JsonObject): Pair<Boolean?, Long> {
        val p = { k: String -> o[k] as? kotlinx.serialization.json.JsonPrimitive }
        return p("autoShare")?.content?.toBooleanStrictOrNull() to (p("updatedAt")?.content?.toDoubleOrNull()?.toLong() ?: 0L)
    }


    /** 撤回一条分享;传 "*" 撤回全部。返回撤回了几条。 */
    suspend fun withdraw(shareId: String): Int {
        val shareRef = if (shareId == "*") "*" else enc(shareId)
        return (api.delete("/me/routes/$shareRef")["withdrawn"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()?.toInt() ?: 0
    }

    /** 路书广场。参数都可不给;[cursor] 用上一页的 [PlazaPage.next]。 */
    suspend fun plaza(packageName: String? = null, query: String? = null, sort: PlazaSort = PlazaSort.Hot, cursor: String? = null, brand: String? = null): PlazaPage {
        val q = buildList {
            packageName?.takeIf { it.isNotBlank() }?.let { add("package=" + enc(it)) }
            brand?.takeIf { it.isNotBlank() }?.let { add("brand=" + enc(it)) }
            query?.takeIf { it.isNotBlank() }?.let { add("q=" + enc(it)) }
            add("sort=" + sort.wire)
            cursor?.takeIf { it.isNotBlank() }?.let { add("cursor=" + enc(it)) }
        }.joinToString("&")
        return json.decodeFromJsonElement(api.get("/routebook/plaza?$q"))
    }

    /**
     * 广场可选品牌(0.6.15 服务端)。老服务端没有这个接口(404,或把 brands 当书号回 404)时返回 null,界面不显示品牌筛选。
     */
    suspend fun plazaBrands(): List<PlazaBrand>? = try {
        json.decodeFromJsonElement<BrandsResponse>(api.get("/routebook/plaza/brands")).brands
    } catch (e: HuangerError) {
        if (e.status == 404) null else throw e
    }

    /** 点赞 / 取消:幂等,返回最新计数。 */
    suspend fun like(id: String, on: Boolean): LikeState {
        val path = "/routebook/plaza/${enc(id)}/like"
        return json.decodeFromJsonElement(if (on) api.put(path, JsonObject(emptyMap())) else api.delete(path))
    }

    suspend fun plazaDetail(id: String): PlazaDetail {
        val bookId = enc(id)
        return json.decodeFromJsonElement(api.get("/routebook/plaza/$bookId"))
    }

    companion object {
        private const val TAG = "HuangerRoutebook"
        private const val REJECTION_CONSENT = "route-v1"
        /** prefer= 最多几个路径 id(契约 §3.10)。 */
        const val MAX_PREFER = 10
        /** 上报里的包名只收这种格式(与服务端一致),不合格就不带。 */
        private val PACKAGE = Regex("^[A-Za-z0-9_.]{2,120}$")
        internal val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }
        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        /** 把 [download] 的结果写回 `{books:[…]}`,给路书参考的缓存(SharedRouteStore / ReferenceBook.parseAll)用。 */
        fun booksJson(books: List<SharedBook>): JsonObject =
            JsonObject(mapOf("books" to json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(SharedBook.serializer()), books)))

        /** 某个对话的会话号(与模型调用的 X-Huanger-Session 相同),放进分享请求的 session 字段。 */
        fun sessionOf(conversationId: String): String = ModelSession.of(conversationId).id
    }
}

package ai.xianhuang.agent.ui.biz

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract

/** 系统日历账户来源归类:区分办公同步(钉钉/飞书/企微/Exchange)与系统/个人日历。 */
enum class SystemCalendarSource {
    DingTalk, Feishu, WeWork, Exchange, Google, SystemLocal
}

/** 从手机系统 `CalendarContract.Instances` 读出的一条日程实例(含重复日程按时间窗展开后的单次)。 */
data class SystemCalendarEvent(
    val instanceKey: String,
    val eventId: Long,
    val title: String,
    val beginMs: Long,
    val endMs: Long,
    val allDay: Boolean,
    val location: String? = null,
    val description: String? = null,
    val calendarDisplayName: String? = null,
    val accountName: String? = null,
    val calendarColor: Int? = null,
    val source: SystemCalendarSource = SystemCalendarSource.SystemLocal,
) {
    val isWorkLayer: Boolean
        get() = source in setOf(
            SystemCalendarSource.DingTalk,
            SystemCalendarSource.Feishu,
            SystemCalendarSource.WeWork,
            SystemCalendarSource.Exchange,
        )
}

/**
 * 安卓公开 `CalendarContract.Instances` 只读查询器:
 * - 不使用任何隐藏接口或 shell,无 `READ_CALENDAR` 权限时立即返回未授权状态、不崩溃;
 * - 只读取 `VISIBLE != 0` 且未取消(`STATUS != STATUS_CANCELED`)的日程实例;
 * - 根据日历名/账户类型纯函数识别钉钉、飞书、企业微信、Exchange 等同步源。
 */
object SystemCalendarReader {
    data class ReadResult(
        val granted: Boolean,
        val events: List<SystemCalendarEvent> = emptyList(),
    )

    fun hasReadPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun classifySource(
        accountType: String?,
        accountName: String?,
        calendarName: String?,
    ): SystemCalendarSource {
        val blob = listOfNotNull(accountType, accountName, calendarName).joinToString(" ").lowercase()
        return when {
            blob.contains("rimet") || blob.contains("dingtalk") || blob.contains("钉钉") -> SystemCalendarSource.DingTalk
            blob.contains("feishu") || blob.contains("lark") || blob.contains("飞书") -> SystemCalendarSource.Feishu
            blob.contains("wework") || blob.contains("企业微信") -> SystemCalendarSource.WeWork
            blob.contains("exchange") || blob.contains("ActiveSync".lowercase()) || blob.contains("outlook") || blob.contains("office365") -> SystemCalendarSource.Exchange
            blob.contains("com.google") || blob.contains("gmail") -> SystemCalendarSource.Google
            else -> SystemCalendarSource.SystemLocal
        }
    }

    fun queryWindow(context: Context, startMs: Long, endMs: Long): ReadResult {
        if (!hasReadPermission(context)) return ReadResult(granted = false)
        if (endMs <= startMs) return ReadResult(granted = true, events = emptyList())

        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, startMs)
        ContentUris.appendId(builder, endMs)

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Instances.DISPLAY_COLOR,
            CalendarContract.Instances.VISIBLE,
            CalendarContract.Instances.STATUS,
        )

        val list = ArrayList<SystemCalendarEvent>()
        try {
            context.contentResolver.query(
                builder.build(),
                projection,
                "${CalendarContract.Instances.VISIBLE} != 0",
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { c ->
                val iEventId = c.getColumnIndex(CalendarContract.Instances.EVENT_ID)
                val iTitle = c.getColumnIndex(CalendarContract.Instances.TITLE)
                val iBegin = c.getColumnIndex(CalendarContract.Instances.BEGIN)
                val iEnd = c.getColumnIndex(CalendarContract.Instances.END)
                val iAllDay = c.getColumnIndex(CalendarContract.Instances.ALL_DAY)
                val iLoc = c.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
                val iDesc = c.getColumnIndex(CalendarContract.Instances.DESCRIPTION)
                val iCalName = c.getColumnIndex(CalendarContract.Instances.CALENDAR_DISPLAY_NAME)
                val iAccName = c.getColumnIndex(CalendarContract.Calendars.ACCOUNT_NAME)
                val iAccType = c.getColumnIndex(CalendarContract.Calendars.ACCOUNT_TYPE)
                val iColor = c.getColumnIndex(CalendarContract.Instances.DISPLAY_COLOR)
                val iStatus = c.getColumnIndex(CalendarContract.Instances.STATUS)

                while (c.moveToNext()) {
                    if (iStatus >= 0 && !c.isNull(iStatus) && c.getInt(iStatus) == CalendarContract.Events.STATUS_CANCELED) {
                        continue
                    }
                    val eventId = if (iEventId >= 0) c.getLong(iEventId) else continue
                    val title = (if (iTitle >= 0 && !c.isNull(iTitle)) c.getString(iTitle) else null)?.trim().orEmpty()
                    if (title.isEmpty()) continue
                    val begin = if (iBegin >= 0) c.getLong(iBegin) else continue
                    val rawEnd = if (iEnd >= 0 && !c.isNull(iEnd)) c.getLong(iEnd) else begin + 3_600_000L
                    val end = rawEnd.coerceAtLeast(begin)
                    val allDay = iAllDay >= 0 && !c.isNull(iAllDay) && c.getInt(iAllDay) != 0
                    val loc = if (iLoc >= 0 && !c.isNull(iLoc)) c.getString(iLoc)?.trim()?.takeIf { it.isNotEmpty() } else null
                    val desc = if (iDesc >= 0 && !c.isNull(iDesc)) c.getString(iDesc)?.trim()?.takeIf { it.isNotEmpty() } else null
                    val calName = if (iCalName >= 0 && !c.isNull(iCalName)) c.getString(iCalName)?.trim()?.takeIf { it.isNotEmpty() } else null
                    val accName = if (iAccName >= 0 && !c.isNull(iAccName)) c.getString(iAccName)?.trim()?.takeIf { it.isNotEmpty() } else null
                    val accType = if (iAccType >= 0 && !c.isNull(iAccType)) c.getString(iAccType)?.trim()?.takeIf { it.isNotEmpty() } else null
                    val color = if (iColor >= 0 && !c.isNull(iColor)) c.getInt(iColor) else null

                    val src = classifySource(accType, accName, calName)
                    list += SystemCalendarEvent(
                        instanceKey = "sys:$eventId:$begin",
                        eventId = eventId,
                        title = title,
                        beginMs = begin,
                        endMs = end,
                        allDay = allDay,
                        location = loc,
                        description = desc,
                        calendarDisplayName = calName,
                        accountName = accName,
                        calendarColor = color,
                        source = src,
                    )
                }
            }
        } catch (_: SecurityException) {
            return ReadResult(granted = false)
        } catch (_: Exception) {
            return ReadResult(granted = true, events = emptyList())
        }
        return ReadResult(granted = true, events = list.distinctBy { it.instanceKey })
    }
}

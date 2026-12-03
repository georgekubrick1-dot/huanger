package ai.xianhuang.agent.ui.biz

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import java.util.TimeZone

/**
 * 超级日程经安卓公开 `CalendarContract` 写入系统日历(位于 `ui.biz`,不跨能力包引用 `cap.phone`):
 * 仅在已授予 `READ_CALENDAR` + `WRITE_CALENDAR` 时选择可见、可写日历一次 `applyBatch` 提交。
 */
object SystemCalendarWriter {
    sealed interface WriteResult {
        data class Saved(val eventUri: String) : WriteResult
        data object PermissionRequired : WriteResult
        data object NoWritableCalendar : WriteResult
        data object Failed : WriteResult
    }

    fun hasWritePermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun insertEvent(
        context: Context,
        title: String,
        beginMs: Long,
        endMs: Long? = null,
        allDay: Boolean = false,
        location: String? = null,
        description: String? = null,
    ): WriteResult {
        if (!hasWritePermission(context)) return WriteResult.PermissionRequired
        val calId = try {
            findWritableCalendar(context)
        } catch (_: SecurityException) {
            return WriteResult.PermissionRequired
        } catch (_: RuntimeException) {
            return WriteResult.Failed
        } ?: return WriteResult.NoWritableCalendar

        val zone = if (allDay) "UTC" else TimeZone.getDefault().id
        val finalEnd = (endMs ?: (beginMs + if (allDay) 86_400_000L else 3_600_000L)).coerceAtLeast(beginMs)
        val op = ContentProviderOperation.newInsert(CalendarContract.Events.CONTENT_URI)
            .withValue(CalendarContract.Events.CALENDAR_ID, calId)
            .withValue(CalendarContract.Events.TITLE, title.trim())
            .withValue(CalendarContract.Events.DTSTART, beginMs)
            .withValue(CalendarContract.Events.DTEND, finalEnd)
            .withValue(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
            .withValue(CalendarContract.Events.EVENT_TIMEZONE, zone)
            .withValue(CalendarContract.Events.EVENT_LOCATION, location?.takeIf { it.isNotBlank() })
            .withValue(CalendarContract.Events.DESCRIPTION, description?.takeIf { it.isNotBlank() })
            .build()

        return try {
            val res = context.contentResolver.applyBatch(CalendarContract.AUTHORITY, arrayListOf(op))
            val uri = res.firstOrNull()?.uri?.toString()
            if (uri != null && runCatching { ContentUris.parseId(android.net.Uri.parse(uri)) > 0 }.getOrDefault(false)) {
                WriteResult.Saved(uri)
            } else {
                WriteResult.Failed
            }
        } catch (_: SecurityException) {
            WriteResult.PermissionRequired
        } catch (_: Exception) {
            WriteResult.Failed
        }
    }

    private fun findWritableCalendar(context: Context): Long? {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
            CalendarContract.Calendars.VISIBLE,
        )
        val selection = "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR}"
        val order = "${CalendarContract.Calendars.IS_PRIMARY} DESC, ${CalendarContract.Calendars._ID} ASC"
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            selection,
            null,
            order,
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars._ID)
            val visIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars.VISIBLE)
            while (cursor.moveToNext()) {
                if (cursor.getInt(visIdx) != 0) return cursor.getLong(idIdx)
            }
        }
        return null
    }
}

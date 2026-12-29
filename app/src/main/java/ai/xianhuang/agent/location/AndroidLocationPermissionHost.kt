package ai.xianhuang.agent.location

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.task.TaskService
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** [LocationPermissionHost] 的安卓实现:前台判断用 [HuangerApp.foreground],通知走「需要你处理」频道。 */
internal class AndroidLocationPermissionHost(context: Context) : LocationPermissionHost {
    private val app = context.applicationContext

    override fun granted() = AndroidLocationSource.granted(app)

    override fun foreground() = (app as? HuangerApp)?.foreground?.visible?.value == true

    override fun launchPrompt() {
        app.startActivity(intent(app))
    }

    override fun showNotice() {
        TaskService.ensureChannels(app)
        val text = tr(R.string.location_permission_notif_text)
        val open = PendingIntent.getActivity(app, REQUEST_OPEN, intent(app), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(app, TaskService.CHANNEL_ATTENTION)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.location_permission_notif_title))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        app.getSystemService(NotificationManager::class.java)?.notify(TAG, ID, n)
    }

    override fun cancelNotice() {
        app.getSystemService(NotificationManager::class.java)?.cancel(TAG, ID)
    }

    override fun quiet(purpose: LocationPurpose) = LocationRationale.quiet(purpose, LocationPromptPrefs(app))

    private companion object {
        const val TAG = "location-permission"
        const val ID = 1
        const val REQUEST_OPEN = 0x10CA

        fun intent(context: Context) = Intent(context, LocationPermissionActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}

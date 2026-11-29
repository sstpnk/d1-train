package tech.stpnk.mcd

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.view.View
import android.widget.RemoteViews
import java.util.concurrent.Executors

class McdWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        updateAsync(context, appWidgetIds, goAsync())
        scheduleNextRefresh(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_SCHEDULED_REFRESH) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, McdWidgetProvider::class.java))
            updateAsync(context, ids, goAsync())
            scheduleNextRefresh(context)
            return
        }
        super.onReceive(context, intent)
    }

    override fun onDisabled(context: Context) {
        cancelScheduledRefresh(context)
        super.onDisabled(context)
    }

    companion object {
        private const val ACTION_SCHEDULED_REFRESH = "tech.stpnk.mcd.action.WIDGET_REFRESH"
        private const val REFRESH_INTERVAL_MS = 15 * 60 * 1000L
        private const val REFRESH_REQUEST_CODE = 15
        private val executor = Executors.newSingleThreadExecutor()

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, McdWidgetProvider::class.java))
            if (ids.isNotEmpty()) {
                updateAsync(context, ids, null)
                scheduleNextRefresh(context)
            }
        }

        private fun scheduleNextRefresh(context: Context) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            val ids = manager.getAppWidgetIds(ComponentName(appContext, McdWidgetProvider::class.java))
            if (ids.isEmpty()) {
                cancelScheduledRefresh(appContext)
                return
            }
            val alarmManager = appContext.getSystemService(AlarmManager::class.java)
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + REFRESH_INTERVAL_MS,
                refreshPendingIntent(appContext)
            )
        }

        private fun cancelScheduledRefresh(context: Context) {
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            alarmManager.cancel(refreshPendingIntent(context))
        }

        private fun refreshPendingIntent(context: Context): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                REFRESH_REQUEST_CODE,
                Intent(context, McdWidgetProvider::class.java).setAction(ACTION_SCHEDULED_REFRESH),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        private fun updateAsync(
            context: Context,
            appWidgetIds: IntArray,
            pendingResult: PendingResult?
        ) {
            if (appWidgetIds.isEmpty()) {
                pendingResult?.finish()
                return
            }
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            appWidgetIds.forEach { manager.updateAppWidget(it, loadingView(appContext)) }

            executor.execute {
                try {
                    val prefs = appContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
                    val route = savedRoute(prefs)?.let {
                        if (shouldReverseRouteByTime(prefs)) it.reversed() else it
                    }
                    val views = when (route) {
                        null -> setupView(appContext)
                        else -> {
                            val direction = RouteDirection(route.line, route.from, route.to)
                            val trains = runCatching { RaspApi().trains(direction).take(3) }
                            trains.fold(
                                onSuccess = { trainList -> timetableView(appContext, direction, trainList) },
                                onFailure = { errorView(appContext, direction) }
                            )
                        }
                    }
                    appWidgetIds.forEach { manager.updateAppWidget(it, views) }
                } finally {
                    pendingResult?.finish()
                }
            }
        }

        private fun loadingView(context: Context): RemoteViews =
            baseView(context, "МЦД", "Обновляю расписание").apply {
                showOnlyFirstRow()
                setTextViewText(R.id.widget_train_1_time, "…")
                setTextViewText(R.id.widget_train_1_status, "Загружаю")
                setTextViewText(R.id.widget_train_1_title, "")
            }

        private fun setupView(context: Context): RemoteViews =
            baseView(context, "МЦД", "Выбери станции в приложении").apply {
                showOnlyFirstRow()
                setTextViewText(R.id.widget_train_1_time, "Настроить")
                setTextViewText(R.id.widget_train_1_status, "Нажми, чтобы открыть МЦД")
                setTextViewText(R.id.widget_train_1_title, "")
                setTextColor(R.id.widget_train_1_time, ACCENT)
            }

        private fun errorView(context: Context, direction: RouteDirection): RemoteViews =
            baseView(context, direction.line.id, routeTitle(direction)).apply {
                showOnlyFirstRow()
                setTextViewText(R.id.widget_train_1_time, "Нет связи")
                setTextViewText(R.id.widget_train_1_status, "Нажми, чтобы обновить в приложении")
                setTextViewText(R.id.widget_train_1_title, "")
                setTextColor(R.id.widget_train_1_time, MUTED)
            }

        private fun timetableView(
            context: Context,
            direction: RouteDirection,
            trains: List<Train>
        ): RemoteViews = baseView(context, direction.line.id, routeTitle(direction)).apply {
            val rows = arrayOf(
                WidgetRow(R.id.widget_train_1_row, R.id.widget_train_1_time, R.id.widget_train_1_status, R.id.widget_train_1_title),
                WidgetRow(R.id.widget_train_2_row, R.id.widget_train_2_time, R.id.widget_train_2_status, R.id.widget_train_2_title),
                WidgetRow(R.id.widget_train_3_row, R.id.widget_train_3_time, R.id.widget_train_3_status, R.id.widget_train_3_title)
            )
            rows.forEachIndexed { index, row ->
                val train = trains.getOrNull(index)
                setViewVisibility(row.containerId, if (train == null) View.GONE else View.VISIBLE)
                if (train != null) {
                    setTextViewText(row.timeId, train.departureTime)
                    setTextViewText(row.statusId, train.minutesLabel)
                    setTextViewText(row.titleId, train.subtypeTitle.ifBlank { train.title })
                    setTextColor(row.timeId, TEXT)
                    setTextColor(row.statusId, train.badgeColor)
                    setTextColor(row.titleId, TEXT_SOFT)
                }
            }
            if (trains.isEmpty()) {
                showOnlyFirstRow()
                setTextViewText(R.id.widget_train_1_time, "Нет рейсов")
                setTextViewText(R.id.widget_train_1_status, "Ближайших поездов нет")
                setTextViewText(R.id.widget_train_1_title, "")
                setTextColor(R.id.widget_train_1_time, MUTED)
            }
        }

        private fun RemoteViews.showOnlyFirstRow() {
            setViewVisibility(R.id.widget_train_1_row, View.VISIBLE)
            setViewVisibility(R.id.widget_train_2_row, View.GONE)
            setViewVisibility(R.id.widget_train_3_row, View.GONE)
        }

        private fun baseView(context: Context, line: String, route: String): RemoteViews =
            RemoteViews(context.packageName, R.layout.mcd_widget).apply {
                setTextViewText(R.id.widget_line, line)
                setTextViewText(R.id.widget_route, route)
                val intent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                val pendingIntent = PendingIntent.getActivity(
                    context,
                    0,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                setOnClickPendingIntent(R.id.widget_root, pendingIntent)
            }

        private fun routeTitle(direction: RouteDirection): String =
            "${direction.from.cleanTitle()} → ${direction.to.cleanTitle()}"

        private data class WidgetRow(
            val containerId: Int,
            val timeId: Int,
            val statusId: Int,
            val titleId: Int
        )

        private val TEXT = Color.rgb(246, 247, 241)
        private val TEXT_SOFT = Color.rgb(219, 221, 214)
        private val MUTED = Color.rgb(150, 154, 160)
        private val ACCENT = Color.rgb(246, 200, 76)
    }
}

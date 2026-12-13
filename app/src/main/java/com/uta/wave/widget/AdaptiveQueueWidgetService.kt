package com.uta.wave.widget

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.uta.wave.R

/**
 * RemoteViewsService backing the scrollable upcoming queue list in [WaveAdaptiveWidgetReceiver].
 */
class AdaptiveQueueWidgetService : RemoteViewsService() {

    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        AdaptiveQueueViewsFactory(applicationContext)

    companion object {
        @Volatile
        var queueData: List<WidgetQueueItem> = emptyList()
    }
}

private class AdaptiveQueueViewsFactory(
    private val context: Context
) : RemoteViewsService.RemoteViewsFactory {

    private var items: List<WidgetQueueItem> = emptyList()

    override fun onCreate() {
        items = AdaptiveQueueWidgetService.queueData
    }

    override fun onDataSetChanged() {
        items = AdaptiveQueueWidgetService.queueData
    }

    override fun onDestroy() {
        items = emptyList()
    }

    override fun getCount(): Int = items.size

    override fun getViewAt(position: Int): RemoteViews? {
        val item = items.getOrNull(position) ?: return null
        val views = RemoteViews(context.packageName, R.layout.widget_queue_item)
        views.setTextViewText(R.id.widget_queue_item_title, item.title)
        views.setTextViewText(R.id.widget_queue_item_artist, item.artist)
        views.setTextColor(
            R.id.widget_queue_item_title,
            if (item.isCurrent) Color.parseColor("#C084FC") else Color.parseColor("#F5F5F7")
        )
        val fillIn = Intent().apply {
            putExtra(WidgetPolicy.EXTRA_QUEUE_INDEX, item.index)
        }
        views.setOnClickFillInIntent(R.id.widget_queue_item_root, fillIn)
        return views
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = false
}

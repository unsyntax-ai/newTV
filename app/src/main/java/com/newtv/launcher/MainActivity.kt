package com.newtv.launcher

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private class App(val name: String, val pkg: String, val intent: Intent, val icon: android.graphics.drawable.Drawable)

    private lateinit var grid: GridView
    private var apps = emptyList<App>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        grid = GridView(this).apply {
            numColumns = 6
            verticalSpacing = dp(24)
            horizontalSpacing = dp(16)
            setPadding(dp(48), dp(48), dp(48), dp(48))
            clipToPadding = false
            setBackgroundColor(Color.rgb(17, 24, 39))
            setSelector(android.R.drawable.list_selector_background)
            onItemClickListener = AdapterView.OnItemClickListener { _, _, i, _ -> startActivity(apps[i].intent) }
        }
        setContentView(grid)
    }

    override fun onResume() {
        super.onResume()
        apps = loadApps()
        grid.adapter = adapter
        grid.requestFocus()
    }

    // Home screen: Back does nothing.
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {}

    private fun loadApps(): List<App> =
        listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)
            .flatMap { category ->
                packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)
            }
            .distinctBy { it.activityInfo.packageName }
            .filter { it.activityInfo.packageName != packageName }
            .map {
                val info = it.activityInfo
                val intent = Intent(Intent.ACTION_MAIN)
                    .setClassName(info.packageName, info.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                App(it.loadLabel(packageManager).toString(), info.packageName, intent, it.loadIcon(packageManager))
            }
            .sortedBy { it.name.lowercase() } +
            App(
                "TV Settings", "settings", Intent(android.provider.Settings.ACTION_SETTINGS),
                getDrawable(android.R.drawable.ic_menu_preferences)!!
            )

    private val adapter = object : BaseAdapter() {
        override fun getCount() = apps.size
        override fun getItem(position: Int) = apps[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val tile = convertView as LinearLayout? ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(16), dp(8), dp(16))
                addView(ImageView(context), LinearLayout.LayoutParams(dp(64), dp(64)))
                addView(TextView(context).apply {
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setPadding(0, dp(8), 0, 0)
                })
            }
            (tile.getChildAt(0) as ImageView).setImageDrawable(apps[position].icon)
            (tile.getChildAt(1) as TextView).text = apps[position].name
            return tile
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}

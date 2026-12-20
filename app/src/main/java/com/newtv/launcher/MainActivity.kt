package com.newtv.launcher

import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore.Images.Media as Images
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private class App(val name: String, val pkg: String, val intent: Intent, val icon: android.graphics.drawable.Drawable)

    private lateinit var grid: GridView
    private var apps = emptyList<App>()
    private lateinit var frame: ImageView
    private lateinit var hint: TextView
    private var photo = 0
    private val handler = Handler(Looper.getMainLooper())
    private val nextPhoto = Runnable { showNextPhoto() }
    private val photoPermission =
        if (Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_IMAGES"
        else "android.permission.READ_EXTERNAL_STORAGE"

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
        frame = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(6), dp(6), dp(6), dp(6))
            setBackgroundColor(Color.WHITE)
            isFocusable = true
            contentDescription = "Photo frame"
            setOnClickListener {
                if (checkSelfPermission(photoPermission) == PackageManager.PERMISSION_GRANTED) showNextPhoto()
                else requestPermissions(arrayOf(photoPermission), 1)
            }
            setOnFocusChangeListener { v, focused -> v.setBackgroundColor(if (focused) Color.rgb(96, 165, 250) else Color.WHITE) }
        }
        hint = TextView(this).apply {
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.rgb(17, 24, 39))
            addView(frame, LinearLayout.LayoutParams(dp(420), dp(236)).apply { topMargin = dp(24) })
            addView(hint)
            addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
    }

    override fun onResume() {
        super.onResume()
        apps = loadApps()
        grid.adapter = adapter
        grid.requestFocus()
        showNextPhoto()
    }

    override fun onPause() {
        handler.removeCallbacks(nextPhoto)
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) =
        showNextPhoto()

    /** Shows the next of the 200 newest pictures on the TV or its USB drive, every 30 seconds. */
    private fun showNextPhoto() {
        handler.removeCallbacks(nextPhoto)
        if (checkSelfPermission(photoPermission) != PackageManager.PERMISSION_GRANTED) {
            hint.text = "Select the frame and press OK to allow photos"
            return
        }
        val ids = mutableListOf<Long>()
        contentResolver.query(
            Images.EXTERNAL_CONTENT_URI, arrayOf(Images._ID), null, null, "${Images.DATE_ADDED} DESC"
        )?.use { while (it.moveToNext() && ids.size < 200) ids.add(it.getLong(0)) }
        if (ids.isEmpty()) {
            hint.text = "No photos found. Plug in a USB drive with pictures."
            return
        }
        hint.text = ""
        val uri = ContentUris.withAppendedId(Images.EXTERNAL_CONTENT_URI, ids[photo++ % ids.size])
        thread {
            val bitmap = runCatching { decode(uri) }.getOrNull()
            runOnUiThread { if (bitmap != null) frame.setImageBitmap(bitmap) }
        }
        handler.postDelayed(nextPhoto, 30_000)
    }

    // Downsample so large photos do not run the TV out of memory.
    private fun decode(uri: Uri): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        var sample = 1
        while (options.outWidth / sample > 1280 || options.outHeight / sample > 1280) sample *= 2
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        return contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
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

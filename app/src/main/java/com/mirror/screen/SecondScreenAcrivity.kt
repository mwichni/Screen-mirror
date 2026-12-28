package com.mirror.screen

import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class SecondScreenActivity : AppCompatActivity() {

    private var appsList: List<ResolveInfo> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val currentDisplayId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.displayId ?: 0
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.displayId
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val topBar = TextView(this).apply {
            text = "Tryb Drugiego Ekranu (Ekran ID: $currentDisplayId) — Wybierz aplikację:"
            setTextColor(Color.WHITE)
            textSize = 18f
            setPadding(32, 24, 32, 16)
            setBackgroundColor(Color.parseColor("#1E1E1E"))
        }
        root.addView(topBar)

        val gridView = GridView(this).apply {
            numColumns = 6
            verticalSpacing = 28
            horizontalSpacing = 16
            setPadding(32, 24, 32, 24)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        loadInstalledApps()
        gridView.adapter = AppGridAdapter()
        gridView.setOnItemClickListener { _, _, position, _ ->
            launchAppOnThisDisplay(appsList[position], currentDisplayId)
        }
        root.addView(gridView)

        val navBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#1E1E1E"))
            setPadding(16, 12, 16, 12)
        }

        val btnBack = Button(this).apply {
            text = "◀ Wstecz (2. ekran)"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#333333"))
            setOnClickListener {
                RemoteControlService.instance?.triggerBackOnSecondaryDisplay()
            }
        }
        navBar.addView(btnBack)
        root.addView(navBar)

        setContentView(root)
    }

    private fun loadInstalledApps() {
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        appsList = packageManager.queryIntentActivities(mainIntent, 0)
            .filter { it.activityInfo.packageName != packageName }
            .sortedBy { it.loadLabel(packageManager).toString().lowercase() }
    }

    private fun launchAppOnThisDisplay(resolveInfo: ResolveInfo, targetDisplayId: Int) {
        val launchIntent = packageManager.getLaunchIntentForPackage(resolveInfo.activityInfo.packageName) ?: return
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && targetDisplayId > 0) {
            val options = ActivityOptions.makeBasic().apply {
                launchDisplayId = targetDisplayId
            }
            startActivity(launchIntent, options.toBundle())
        } else {
            startActivity(launchIntent)
        }
    }

    private inner class AppGridAdapter : BaseAdapter() {
        override fun getCount(): Int = appsList.size
        override fun getItem(position: Int): Any = appsList[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val info = appsList[position]
            val itemLayout = LinearLayout(this@SecondScreenActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(12, 16, 12, 16)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1E1E1E"))
                    cornerRadius = 20f
                }
            }

            val iconView = ImageView(this@SecondScreenActivity).apply {
                layoutParams = LinearLayout.LayoutParams(96, 96)
                setImageDrawable(info.loadIcon(packageManager))
            }

            val labelView = TextView(this@SecondScreenActivity).apply {
                text = info.loadLabel(packageManager)
                setTextColor(Color.WHITE)
                textSize = 13f
                maxLines = 1
                gravity = Gravity.CENTER
                setPadding(0, 10, 0, 0)
            }

            itemLayout.addView(iconView)
            itemLayout.addView(labelView)
            return itemLayout
        }
    }
}

package com.mirror.screen

import android.app.ActivityOptions
import android.app.Presentation
import android.content.Context
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Display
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

class SecondScreenPresentation(
    outerContext: Context,
    private val targetDisplay: Display,
    private val onBackPressedAction: () -> Unit
) : Presentation(outerContext, targetDisplay) {

    private var appsList: List<ResolveInfo> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        }
        super.onCreate(savedInstanceState)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Górny pasek informacyjny
        val topBar = TextView(context).apply {
            text = "Tryb Drugiego Ekranu (ID: ${targetDisplay.displayId}) — Wybierz aplikację:"
            setTextColor(Color.WHITE)
            textSize = 18f
            setPadding(32, 24, 32, 16)
            setBackgroundColor(Color.parseColor("#1E1E1E"))
        }
        root.addView(topBar)

        // Siatka aplikacji zainstalowanych na telefonie
        val gridView = GridView(context).apply {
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
            val appInfo = appsList[position]
            launchAppOnThisDisplay(appInfo)
        }
        root.addView(gridView)

        // Dolny pasek nawigacji (Wstecz)
        val navBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#1E1E1E"))
            setPadding(16, 12, 16, 12)
        }

        val btnBack = Button(context).apply {
            text = "◀ Wstecz (2. ekran)"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#333333"))
            setOnClickListener { onBackPressedAction() }
        }
        navBar.addView(btnBack)
        root.addView(navBar)

        setContentView(root)
    }

    private fun loadInstalledApps() {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        appsList = pm.queryIntentActivities(mainIntent, 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .sortedBy { it.loadLabel(pm).toString().lowercase() }
    }

    private fun launchAppOnThisDisplay(resolveInfo: ResolveInfo) {
        val pm = context.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(resolveInfo.activityInfo.packageName) ?: return
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val options = ActivityOptions.makeBasic().apply {
                launchDisplayId = targetDisplay.displayId
            }
            context.startActivity(launchIntent, options.toBundle())
        } else {
            context.startActivity(launchIntent)
        }
    }

    private inner class AppGridAdapter : BaseAdapter() {
        override fun getCount(): Int = appsList.size
        override fun getItem(position: Int): Any = appsList[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val pm = context.packageManager
            val info = appsList[position]

            val itemLayout = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(12, 16, 12, 16)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1E1E1E"))
                    cornerRadius = 20f
                }
            }

            val iconView = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(96, 96)
                setImageDrawable(info.loadIcon(pm))
            }

            val labelView = TextView(context).apply {
                text = info.loadLabel(pm)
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

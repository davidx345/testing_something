package com.ambient.android.ui

import android.app.Activity
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

object ScreenUi {
    fun column(activity: Activity): LinearLayout {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val padding = (16 * activity.resources.displayMetrics.density).toInt()
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            view.setPadding(padding + bars.left, padding + bars.top, padding + bars.right, padding + bars.bottom)
            insets
        }
        activity.setContentView(ScrollView(activity).apply { addView(root) })
        return root
    }
    fun text(root: LinearLayout, value: String): TextView = TextView(root.context).also {
        it.text = value; it.setPadding(0, 8, 0, 8); root.addView(it)
    }
    fun input(root: LinearLayout, label: String, secret: Boolean = false): EditText = EditText(root.context).also {
        it.hint = label
        it.inputType = InputType.TYPE_CLASS_TEXT or if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        it.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        it.isSaveEnabled = false
        root.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    fun button(root: LinearLayout, label: String, action: () -> Unit): Button = Button(root.context).also {
        it.text = label; it.setOnClickListener { action() }; root.addView(it)
    }
}

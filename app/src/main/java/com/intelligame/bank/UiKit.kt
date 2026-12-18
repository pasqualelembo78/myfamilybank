package com.intelligame.bank

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView

object UiKit {

    const val BG = "#0D0620"
    const val BG_CARD = "#1A1030"
    const val ACCENT = "#A78BFA"
    const val GREEN = "#00FF88"
    const val TEXT_DIM = "#6B5B95"

    fun themed(c: Context, res: Int) = ContextCompat.getColor(c, res)

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun applyWindowInsets(view: View) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, systemBars.bottom + dp(v.context, 8))
            insets
        }
    }

    fun scroll(c: Context, vararg children: View): NestedScrollView {
        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 16))
        }
        children.forEach { root.addView(it) }
        return NestedScrollView(c).apply {
            setBackgroundColor(themed(c, R.color.bank_bg))
            addView(root)
            applyWindowInsets(this)
        }
    }

    fun title(c: Context, text: String, emoji: String = "🏦"): TextView = TextView(c).apply {
        this.text = "$emoji  $text"
        textSize = 22f
        setTextColor(Color.WHITE)
        typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
        setPadding(0, 0, 0, dp(c, 12))
    }

    fun subtitle(c: Context, text: String): TextView = TextView(c).apply {
        this.text = text
        textSize = 12f
        setTextColor(themed(c, R.color.bank_text_dim))
        setPadding(0, 0, 0, dp(c, 12))
    }

    fun card(c: Context, vararg children: View): LinearLayout {
        val inner = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(c, 14).toFloat()
                setColor(themed(c, R.color.bank_surface))
            }
            setPadding(dp(c, 14), dp(c, 14), dp(c, 14), dp(c, 14))
        }
        children.forEach { inner.addView(it) }
        return inner.also {
            (it.layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = dp(c, 12)
        }
    }

    fun section(c: Context, text: String): TextView = TextView(c).apply {
        this.text = text
        textSize = 13f
        setTextColor(themed(c, R.color.bank_accent))
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(c, 6), 0, dp(c, 6))
    }

    fun row(c: Context, label: String, value: String = ""): LinearLayout =
        LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(c, 8) }
            addView(TextView(c).apply {
                text = label; textSize = 13f; setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (value.isNotBlank()) {
                addView(TextView(c).apply {
                    text = value; textSize = 13f; setTextColor(themed(c, R.color.bank_accent))
                    typeface = Typeface.DEFAULT_BOLD
                })
            }
        }

    fun parseColorSafe(hex: String, fallback: Int = Color.parseColor(ACCENT)): Int =
        try { Color.parseColor(hex) } catch (_: Exception) { fallback }

    fun button(c: Context, label: String, color: String = ACCENT, onClick: () -> Unit): LinearLayout =
        LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(c, 12).toFloat(); setColor(parseColorSafe(color))
            }
            setPadding(dp(c, 12), dp(c, 12), dp(c, 12), dp(c, 12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(c, 10) }
            isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
            addView(TextView(c).apply {
                text = label; textSize = 14f; setTextColor(Color.WHITE)
                typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            })
        }

    fun comingSoon(c: Context, feature: String, desc: String): LinearLayout =
        LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(c, 20), dp(c, 28), dp(c, 20), dp(c, 28))
            background = GradientDrawable().apply {
                cornerRadius = dp(c, 14).toFloat(); setColor(themed(c, R.color.bank_surface))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(c, 12) }
            addView(TextView(c).apply { text = "🏦"; textSize = 40f; gravity = Gravity.CENTER })
            addView(TextView(c).apply {
                text = feature; textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(c, 8), 0, 0)
            })
            addView(TextView(c).apply {
                text = desc; textSize = 12f; setTextColor(themed(c, R.color.bank_text_dim))
                gravity = Gravity.CENTER; setPadding(dp(c, 8), dp(c, 6), dp(c, 8), 0)
            })
            addView(TextView(c).apply {
                text = "⚙️ In preparazione"; textSize = 11f; setTextColor(themed(c, R.color.bank_accent))
                gravity = Gravity.CENTER; setPadding(0, dp(c, 10), 0, 0)
            })
        }

    fun topBar(c: Context, title: String, onBack: (() -> Unit)? = null,
               vararg actions: View): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(themed(c, R.color.bank_surface))
        setPadding(dp(c, 10), dp(c, 8), dp(c, 10), dp(c, 8))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        if (onBack != null) {
            addView(backButton(c, "←", onBack).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT)
            })
        }
        addView(TextView(c).apply {
            text = "🏦  $title"
            textSize = 18f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(c, 8), 0, dp(c, 8), 0)
        })
        actions.forEach { addView(it) }
    }

    fun backButton(c: Context, label: String = "← Indietro",
                   onBack: () -> Unit): TextView = TextView(c).apply {
        text = label
        textSize = 13f
        setTextColor(themed(c, R.color.bank_accent))
        setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10))
        isClickable = true
        isFocusable = true
        setOnClickListener { onBack() }
    }

    fun chip(c: Context, label: String, onClick: () -> Unit): TextView = TextView(c).apply {
        text = label
        textSize = 12f
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            cornerRadius = dp(c, 10).toFloat()
            setColor(themed(c, R.color.bank_accent))
        }
        setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(c, 6) }
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }
}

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

/** Shared pastel family design system used by both Admin and Kids screens. */
object UiKit {
    const val BG = "#F7F0FF"
    const val BG_CARD = "#FFFFFF"
    const val ACCENT = "#A322B8"
    const val GREEN = "#43A653"
    const val TEXT_DIM = "#77758B"

    private val ink = Color.parseColor("#303047")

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
            setPadding(dp(c, 18), dp(c, 16), dp(c, 18), dp(c, 22))
        }
        children.forEach { child ->
            val lp = child.layoutParams
            if (lp == null) root.addView(child) else root.addView(child, lp)
        }
        return NestedScrollView(c).apply {
            setFillViewport(true)
            setBackgroundColor(Color.parseColor(BG))
            addView(root)
            applyWindowInsets(this)
        }
    }

    fun title(c: Context, text: String, emoji: String = "🏡"): TextView = TextView(c).apply {
        this.text = "$emoji  $text"
        textSize = 25f
        setTextColor(ink)
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        setPadding(0, dp(c, 4), 0, dp(c, 7))
    }

    fun subtitle(c: Context, text: String): TextView = TextView(c).apply {
        this.text = text
        textSize = 13f
        setTextColor(Color.parseColor(TEXT_DIM))
        setPadding(0, 0, 0, dp(c, 16))
    }

    fun card(c: Context, vararg children: View): LinearLayout {
        val inner = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(c, 22).toFloat()
                setColor(Color.WHITE)
            }
            elevation = dp(c, 3).toFloat()
            setPadding(dp(c, 16), dp(c, 15), dp(c, 16), dp(c, 15))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(c, 13) }
        }
        children.forEach { inner.addView(it) }
        return inner
    }

    fun section(c: Context, text: String): TextView = TextView(c).apply {
        this.text = text
        textSize = 18f
        setTextColor(ink)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(c, 8), 0, dp(c, 8))
    }

    fun row(c: Context, label: String, value: String = ""): LinearLayout =
        LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(c, 8) }
            addView(TextView(c).apply {
                text = label; textSize = 13f; setTextColor(ink)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (value.isNotBlank()) {
                addView(TextView(c).apply {
                    text = value; textSize = 13f; setTextColor(Color.parseColor(ACCENT))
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
                cornerRadius = dp(c, 18).toFloat(); setColor(parseColorSafe(color))
            }
            setPadding(dp(c, 15), dp(c, 14), dp(c, 15), dp(c, 14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(c, 11) }
            isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
            addView(TextView(c).apply {
                text = label; textSize = 14f; setTextColor(Color.WHITE)
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
            })
        }

    fun comingSoon(c: Context, feature: String, desc: String): LinearLayout =
        LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(c, 20), dp(c, 28), dp(c, 20), dp(c, 28))
            background = GradientDrawable().apply {
                cornerRadius = dp(c, 22).toFloat(); setColor(Color.WHITE)
            }
            elevation = dp(c, 3).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(c, 13) }
            addView(TextView(c).apply { text = "✨"; textSize = 40f; gravity = Gravity.CENTER })
            addView(TextView(c).apply {
                text = feature; textSize = 17f; setTextColor(ink); gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(c, 8), 0, 0)
            })
            addView(TextView(c).apply {
                text = desc; textSize = 12f; setTextColor(Color.parseColor(TEXT_DIM))
                gravity = Gravity.CENTER; setPadding(dp(c, 8), dp(c, 6), dp(c, 8), 0)
            })
            addView(TextView(c).apply {
                text = "In preparazione"; textSize = 11f; setTextColor(Color.parseColor(ACCENT))
                gravity = Gravity.CENTER; setPadding(0, dp(c, 10), 0, 0)
            })
        }

    fun topBar(c: Context, title: String, onBack: (() -> Unit)? = null,
               vararg actions: View): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(c, 20).toFloat()
            setColor(Color.WHITE)
        }
        elevation = dp(c, 2).toFloat()
        setPadding(dp(c, 10), dp(c, 9), dp(c, 10), dp(c, 9))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(c, 14) }
        if (onBack != null) addView(backButton(c, "←", onBack))
        addView(TextView(c).apply {
            text = title
            textSize = 18f
            setTextColor(ink)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(c, 8), 0, dp(c, 8), 0)
        })
        actions.forEach { addView(it) }
    }

    fun backButton(c: Context, label: String = "← Indietro",
                   onBack: () -> Unit): TextView = TextView(c).apply {
        text = label; textSize = 13f
        setTextColor(Color.parseColor(ACCENT))
        setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10))
        isClickable = true; isFocusable = true
        setOnClickListener { onBack() }
    }

    fun chip(c: Context, label: String, onClick: () -> Unit): TextView = TextView(c).apply {
        text = label; textSize = 12f; setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            cornerRadius = dp(c, 14).toFloat(); setColor(Color.parseColor("#55B7B0"))
        }
        setPadding(dp(c, 12), dp(c, 8), dp(c, 12), dp(c, 8))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { rightMargin = dp(c, 6) }
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
    }
}

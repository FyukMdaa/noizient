package dev.noizient

import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.text.InputType
import android.widget.FrameLayout
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var selected: Mode
    private lateinit var page: LinearLayout
    private lateinit var status: TextView
    private lateinit var play: IconButton
    private lateinit var like: LinearLayout
    private lateinit var dislike: LinearLayout
    private enum class Screen { HISTORY, SESSION, PLAYER, QUICK, MIX }
    private var screen = Screen.PLAYER
    private val expandedLayers = mutableSetOf<Int>()
    private lateinit var root: FrameLayout
    private var touchX = 0f
    private var touchY = 0f
    private var sliderTouch = false
    private var displayedSession: PlaybackService? = null
    private var feedback: String? = null
    private var ratingFeedback: Runnable? = null
    private var visualizer: SoundVisualization? = null
    private var moving = false
    private var shownMode = Mode.Focus
    private val motion get() = ValueAnimator.areAnimatorsEnabled()
    private var feedbackView: TextView? = null
    private var pending: Mode? = null
    private var waitingUntil = 0L
    private var resumeRecord: JSONObject? = null
    private val handler = Handler(Looper.getMainLooper())
    private val dark get() = true
    private val canvas get() = rgb(if (dark) "#101517" else "#E8EBED")
    private val surface get() = rgb(if (dark) "#1B2429" else "#F6F7F8")
    private val ink get() = rgb(if (dark) "#E0E8ED" else "#192124")
    private val quiet get() = rgb(if (dark) "#A0B4BE" else "#506064")
    private val border get() = rgb(if (dark) "#35444C" else "#CBD2D6")
    private val accent get() = rgb(if (dark) "#A8C5D4" else "#245E60")

    private val ticker = object : Runnable {
        override fun run() {
            val service = PlaybackService.current
            val live = service?.takeIf { it.active }
            if (service == null && pending != null) {
                val mode = pending ?: selected
                pending = null
                launch(mode, resumeRecord)
                resumeRecord = null
            }
            if (displayedSession !== live) {
                displayedSession = live
                if (!moving) rebuildMixer()
            }
            if (live != null) waitingUntil = 0
            val busy = pending != null || android.os.SystemClock.uptimeMillis() < waitingUntil
            play.isEnabled = !busy
            val active = live?.takeIf { it.mode == selected }
            updateRatingButtons(active != null)
            play.update(if (active?.playing == true) "stop" else "play",
                if (busy) "準備中" else if (active?.playing == true) "停止" else if (active != null) "再開" else "再生")
            visualizer?.refresh(active?.playing == true, values())
            status.text = when {
                active != null -> {
                    val state = when {
                        !active.playing -> "一時停止"
                        active.mode == Mode.Focus -> "再生中"
                        active.inIntro -> "導入"
                        else -> "安定"
                    }
                    val timer = active.remaining?.let { "  ·  残り ${clock(it)}" }.orEmpty()
                    "$state  ·  ${clock(active.elapsed)}$timer"
                }
                busy -> "音声を準備中"
                else -> PlaybackService.error ?: "停止中"
            }
            handler.postDelayed(this, 180)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC
        store = Store(this)
        selected = PlaybackService.current?.takeIf { it.active }?.mode ?: store.mode
        screen = savedInstanceState?.getString("screen")?.let { runCatching { Screen.valueOf(it) }.getOrNull() } ?: Screen.PLAYER
        shownMode = selected
        buildPage()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("screen", screen.name)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        handler.post(ticker)
    }

    override fun onStop() {
        handler.removeCallbacks(ticker)
        visualizer?.refresh(false, values())
        super.onStop()
    }

    private fun rgb(value: String) = Color.parseColor(value)
    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
    private fun clock(seconds: Double): String {
        val s = seconds.toInt()
        return String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60)
    }

    private fun background(fill: Int, radius: Int = 12, stroke: Int? = null) =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radius).toFloat()
            stroke?.let { setStroke(dp(1), it) }
        }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun text(value: String, size: Float = 15f, color: Int = ink) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
    }

    private fun heading(value: String) = text(value, 19f).apply {
        setTypeface(null, Typeface.NORMAL)
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        setPadding(0, 0, 0, dp(10))
    }

    private fun button(label: String, primary: Boolean = false, click: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        minHeight = dp(48)
        minimumWidth = 0
        setPadding(dp(10), 0, dp(10), 0)
        background = android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(if (dark) 0x30FFFFFF else 0x22000000),
            this@MainActivity.background(if (primary) accent else surface, 9, if (primary) null else border), null
        )
        setTextColor(if (primary) if (dark) Color.BLACK else Color.WHITE else ink)
        setOnClickListener { click() }
        isSoundEffectsEnabled = false
    }

    private fun LinearLayout.weighted(vararg views: View) {
        views.forEachIndexed { index, view ->
            addView(view, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (index > 0) marginStart = dp(8)
            })
        }
    }

    private fun LinearLayout.divider() {
        addView(View(this@MainActivity).apply { setBackgroundColor(border) },
            LinearLayout.LayoutParams(-1, dp(1)))
    }

    private fun LinearLayout.card(content: LinearLayout) {
        content.background = this@MainActivity.background(surface, 14, border)
        content.setPadding(dp(20), dp(18), dp(20), dp(18))
        addView(content, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }

    private fun flat(label: String, action: () -> Unit) = button(label, false, action).apply {
        background = null
        setTextColor(accent)
        minHeight = dp(48)
    }

    private fun navigate(next: Screen) {
        if (next == screen || moving) return
        val direction = if (next.ordinal > screen.ordinal) 1 else -1
        screen = Screen.entries[screen.ordinal + direction]
        render(direction) { if (screen != next) navigate(next) }
    }

    @Suppress("DEPRECATION")
    private fun buildPage() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        root = FrameLayout(this).apply {
            setBackgroundColor(canvas)
            setOnApplyWindowInsetsListener { view, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                } else {
                    view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                        insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                }
                insets
            }
        }
        setContentView(root)
        render(0)
    }

    private fun render(direction: Int, finished: () -> Unit = {}) {
        val previous = root.getChildAt(root.childCount - 1)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(canvas)
            isVerticalScrollBarEnabled = false
        }
        page = column().apply { setPadding(dp(24), dp(8), dp(24), dp(24)) }
        scroll.addView(page, FrameLayout.LayoutParams(-1, -2))
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        visualizer = null
        feedbackView = null
        val header = row()
        if (screen.ordinal > 0 && screen != Screen.PLAYER) {
            header.addView(icon("left", screenName(Screen.entries[screen.ordinal - 1])) {
                navigate(Screen.entries[screen.ordinal - 1])
            }, square(48))
        }
        header.addView(text(screenName(screen), 22f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (screen == Screen.PLAYER) header.addView(icon("history", "履歴") { navigate(Screen.HISTORY) }, square(48))
        else if (screen.ordinal < Screen.entries.lastIndex) {
            header.addView(icon("right", screenName(Screen.entries[screen.ordinal + 1])) {
                navigate(Screen.entries[screen.ordinal + 1])
            }, square(48))
        }
        page.addView(header)
        status = text("停止中", 14f, quiet).apply { fontFeatureSettings = "tnum" }
        play = transport()
        like = auxiliary("like", "好き") { rate(1) }
        dislike = auxiliary("dislike", "苦手") { rate(-1) }
        val active = PlaybackService.current?.takeIf { it.active && it.mode == selected }
        updateRatingButtons(active != null)
        play.update(if (active?.playing == true) "stop" else "play",
            if (active?.playing == true) "停止" else if (active != null) "再開" else "再生")
        if (screen != Screen.PLAYER) {
            page.addView(row().apply {
                addView(status, LinearLayout.LayoutParams(0, -2, 1f))
                addView(play, square(48))
            })
        }
        when (screen) {
            Screen.PLAYER -> playerPage()
            Screen.SESSION -> sessionPage()
            Screen.QUICK -> quickPage()
            Screen.MIX -> mixPage()
            Screen.HISTORY -> historyPage()
        }
        if (direction == 0 && previous is ScrollView && previous.scrollY != 0) {
            val offset = previous.scrollY
            scroll.post { scroll.scrollTo(0, offset) }
        }
        if (previous != null && direction != 0 && motion && root.width > 0) {
            moving = true
            previous.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            val distance = (root.width - root.paddingLeft - root.paddingRight).toFloat()
            scroll.translationX = direction * distance
            scroll.animate().translationX(0f).setDuration(260).withEndAction {
                root.removeView(previous)
                moving = false
                finished()
            }.start()
            previous.animate().translationX(-direction * distance).setDuration(260).start()
        } else {
            if (previous != null) root.removeView(previous)
            finished()
        }
    }

    private fun screenName(screen: Screen) = when (screen) {
        Screen.HISTORY -> "History"
        Screen.SESSION -> "Session"
        Screen.PLAYER -> "noizient"
        Screen.QUICK -> "Quick Mix"
        Screen.MIX -> "Sound Mix"
    }

    private fun values() = PlaybackService.current?.takeIf { it.active && it.mode == selected }?.values ?: store.values(selected)
    private fun labels() = mixLabels(selected)
    private fun mixLabels(mode: Mode) = if (mode == Mode.Focus) listOf("持続音", "ざわめき", "脈動") else listOf("低い響き", "背景の質感", "チャイム")
    private fun updateRatingButtons(enabled: Boolean) {
        if (like.isEnabled == enabled && dislike.isEnabled == enabled) return
        like.isEnabled = enabled
        dislike.isEnabled = enabled
        like.alpha = if (enabled) 1f else .64f
        dislike.alpha = like.alpha
    }

    private fun rate(sign: Int) {
        if (PlaybackService.current?.takeIf { it.mode == selected }?.rating(sign) == true) {
            feedback = if (sign > 0) "「好き」を記録しました" else "「苦手」を記録しました"
            feedbackView?.text = feedback
            val button = (if (sign > 0) like else dislike).getChildAt(0) as IconButton
            val label = if (sign > 0) "好き" else "苦手"
            val glyph = if (sign > 0) "like" else "dislike"
            button.update("check", label)
            ratingFeedback?.let(handler::removeCallbacks)
            ratingFeedback = Runnable {
                feedback = null
                feedbackView?.text = ""
            }.also { handler.postDelayed(it, 1200) }
            handler.postDelayed({ button.update(glyph, label) }, 1200)
        }
    }

    private fun square(size: Int) = LinearLayout.LayoutParams(dp(size), dp(size))

    private inner class IconButton(private var glyph: String, label: String, private val color: Int) :
        android.widget.ImageButton(this@MainActivity) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()

        init {
            contentDescription = label
            isSoundEffectsEnabled = false
        }

        fun update(next: String, label: String) {
            if (contentDescription != label) contentDescription = label
            if (glyph == next) return
            glyph = next
            invalidate()
            if (motion && isShown) {
                scaleX = .92f
                scaleY = .92f
                animate().scaleX(1f).scaleY(1f).setDuration(150).start()
            }
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            val size = dp(if (width >= dp(70) && (glyph == "play" || glyph == "stop")) 32 else 22).toFloat()
            canvas.save()
            canvas.translate((width-size)/2, (height-size)/2)
            canvas.scale(size/24, size/24)
            pen.color = color
            pen.alpha = if (isEnabled) 255 else 105
            pen.strokeWidth = 1.65f
            pen.strokeCap = Paint.Cap.ROUND
            pen.strokeJoin = Paint.Join.ROUND
            pen.style = Paint.Style.STROKE
            fun line(x: Float, y: Float, endX: Float, endY: Float) = canvas.drawLine(x, y, endX, endY, pen)
            fun polygon(vararg coordinates: Float) {
                path.rewind()
                path.moveTo(coordinates[0], coordinates[1])
                for (i in 2 until coordinates.size step 2) path.lineTo(coordinates[i], coordinates[i+1])
                path.close()
                canvas.drawPath(path, pen)
            }
            when (glyph) {
                "play" -> {
                    pen.style = Paint.Style.FILL
                    polygon(8f, 4f, 21f, 12f, 8f, 20f)
                }
                "stop" -> {
                    pen.style = Paint.Style.FILL
                    canvas.drawRoundRect(5f, 5f, 19f, 19f, 1.5f, 1.5f, pen)
                }
                "left", "right", "down", "up" -> {
                    canvas.rotate(when (glyph) { "left" -> 180f; "down" -> 90f; "up" -> -90f; else -> 0f }, 12f, 12f)
                    line(9f, 6f, 15f, 12f)
                    line(15f, 12f, 9f, 18f)
                }
                "like", "dislike" -> {
                    canvas.drawCircle(12f, 12f, 9f, pen)
                    line(9f, 9f, 9f, 10f)
                    line(15f, 9f, 15f, 10f)
                    if (glyph == "like") canvas.drawArc(8f, 11f, 16f, 17f, 10f, 160f, false, pen)
                    else canvas.drawArc(8f, 14f, 16f, 20f, 200f, 140f, false, pen)
                }
                "history", "timer" -> {
                    canvas.drawArc(4f, 4f, 21f, 21f, if (glyph == "history") 210f else 0f,
                        if (glyph == "history") 315f else 360f, false, pen)
                    line(12f, 7f, 12f, 12f)
                    line(12f, 12f, 16f, 14f)
                    if (glyph == "history") {
                        line(3f, 5f, 3f, 10f)
                        line(3f, 10f, 8f, 10f)
                    } else line(9f, 1f, 15f, 1f)
                }
                "volume" -> {
                    polygon(3f, 9f, 7f, 9f, 12f, 5f, 12f, 19f, 7f, 15f, 3f, 15f)
                    canvas.drawArc(9f, 5f, 21f, 19f, -54f, 108f, false, pen)
                }
                "mix" -> for (i in 0..2) {
                    val y = 5f + i * 7
                    val x = if (i == 1) 15f else 8f
                    line(3f, y, x-2f, y)
                    line(x+2f, y, 21f, y)
                    canvas.drawCircle(x, y, 2f, pen)
                }
                "check" -> {
                    line(5f, 12f, 10f, 17f)
                    line(10f, 17f, 19f, 7f)
                }
            }
            canvas.restore()
        }
    }

    private fun ripple(fill: Int, radius: Int) = android.graphics.drawable.RippleDrawable(
        ColorStateList.valueOf(0x30FFFFFF), background(fill, radius), background(Color.WHITE, radius)
    )

    private fun icon(glyph: String, label: String, action: () -> Unit = {}) = IconButton(glyph, label, accent).apply {
        background = ripple(surface, 40)
        setOnClickListener { action() }
    }

    private fun transport() = IconButton("play", "再生", canvas).apply {
        background = ripple(accent, 80)
        setOnClickListener { togglePlayback() }
    }

    private fun auxiliary(glyph: String, label: String, action: () -> Unit) = column().apply {
        gravity = Gravity.CENTER
        minimumHeight = dp(64)
        minimumWidth = dp(64)
        background = ripple(Color.TRANSPARENT, 12)
        isFocusable = true
        contentDescription = label
        addView(IconButton(glyph, label, accent).apply {
            background = this@MainActivity.background(surface, 28)
            isFocusable = false
            isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, square(42))
        addView(text(label, 12f, quiet).apply {
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
        setOnClickListener {
            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            action()
        }
    }

    private fun playerPage() {
        val tabs = FrameLayout(this)
        val choices = row()
        Mode.entries.forEach { mode ->
            choices.addView(flat(mode.title) { changeMode(mode) }.apply {
                isSelected = selected == mode
                setTextColor(if (isSelected) ink else quiet)
            }, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        tabs.addView(choices)
        val underline = View(this).apply { setBackgroundColor(accent) }
        tabs.addView(underline, FrameLayout.LayoutParams(dp(42), dp(2), Gravity.BOTTOM or Gravity.LEFT))
        val oldMode = shownMode
        shownMode = selected
        tabs.post {
            fun offset(mode: Mode) = tabs.width * (if (mode == Mode.Focus) .25f else .75f) - dp(21)
            underline.translationX = offset(oldMode)
            if (motion && oldMode != selected) underline.animate().translationX(offset(selected)).setDuration(220).start()
            else underline.translationX = offset(selected)
        }
        page.addView(tabs, LinearLayout.LayoutParams(dp(200), dp(50)).apply { gravity = Gravity.CENTER })
        val visual = FrameLayout(this)
        val rings = SoundVisualization()
        visualizer = rings
        rings.refresh(PlaybackService.current?.takeIf { it.active && it.mode == selected }?.playing == true, values())
        visual.addView(rings, FrameLayout.LayoutParams(-1, -1))
        visual.addView(play, FrameLayout.LayoutParams(dp(84), dp(84), Gravity.CENTER))
        page.addView(visual, LinearLayout.LayoutParams(-1, dp(208)).apply { topMargin = dp(4) })
        status.gravity = Gravity.CENTER
        page.addView(status)
        page.addView(row().apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
            weighted(dislike, auxiliary("timer", "タイマー") { navigate(Screen.SESSION) }, like)
        })
        feedbackView = text(feedback.orEmpty(), 12f, quiet).apply {
            gravity = Gravity.CENTER
            minHeight = dp(22)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        page.addView(feedbackView)
        val volume = values()[15].toInt()
        val amount = number("$volume%")
        page.addView(row().apply {
            addView(IconButton("volume", "", quiet).apply {
                background = null
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, square(36))
            addView(seek("マスター音量", 15, volume, 0) { amount.text = "$it%" },
                LinearLayout.LayoutParams(0, dp(48), 1f))
            amount.gravity = Gravity.END
            addView(amount, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        })
        val mix = column().apply {
            setPadding(dp(16), dp(8), dp(16), dp(16))
            background = ripple(surface, 14)
            isFocusable = true
            setOnClickListener { navigate(Screen.QUICK) }
            addView(row().apply {
                addView(text("Sound Mix", 17f), LinearLayout.LayoutParams(0, -2, 1f))
                addView(IconButton("mix", "", accent).apply {
                    background = null
                    isClickable = false
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, square(40))
            })
            addView(row().apply {
                gravity = Gravity.TOP
                labels().forEachIndexed { i, label ->
                    val v = values()[i].toInt()
                    addView(column().apply {
                        addView(text(label, 13f, quiet)); addView(number("$v%", 18f))
                        addView(android.widget.ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                            progressDrawable = track()
                            max = 100
                            progress = v
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        }, LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(8) })
                    }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = dp(12) })
                }
            })
            contentDescription = "Sound Mix、Quick Mixを開く。 " +
                labels().mapIndexed { i, label -> "$label ${values()[i].toInt()}%" }.joinToString("、")
        }
        page.addView(mix, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }

    private inner class SoundVisualization : View(this@MainActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val contour = Path()
        private val mix = FloatArray(4)
        private var running = false
        private var phase = 0.0

        fun refresh(playing: Boolean, values: DoubleArray) {
            var changed = running != playing
            running = playing
            for (i in mix.indices) {
                val value = (values[if (i == 3) 15 else i] / 100).toFloat()
                changed = changed || value != mix[i]
                mix[i] = value
            }
            if (changed) invalidate()
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            val radius = minOf(width, height) * .46
            if (radius <= 0) return
            paint.strokeWidth = resources.displayMetrics.density
            if (running && motion) phase += if (selected == Mode.Sleep) .014 else .023
            for (i in 0..4) {
                val level = mix[i % 3]
                val amplitude = (1.25 + level * 3.2) * resources.displayMetrics.density
                val base = radius * (.53 + i * .115)
                contour.rewind()
                for (j in 0..72) {
                    val angle = j * (2 * Math.PI / 72)
                    val drift = phase * mix[3]
                    val r = base + amplitude * (.68 * kotlin.math.sin(3 * angle + i * .67 + drift) +
                        .32 * kotlin.math.sin(5 * angle - drift * .7 + i))
                    val x = (width / 2.0 + r * kotlin.math.cos(angle)).toFloat()
                    val y = (height / 2.0 + r * kotlin.math.sin(angle)).toFloat()
                    if (j == 0) contour.moveTo(x, y) else contour.lineTo(x, y)
                }
                contour.close()
                paint.color = accent
                paint.alpha = ((91 - 14 * i) * (.5 + level * .5) * if (running) 1.0 else .65).toInt()
                canvas.drawPath(contour, paint)
            }
            if (running && mix[3] > 0f && isShown && windowVisibility == VISIBLE && motion) postInvalidateDelayed(66)
        }
    }

    private fun sessionPage() {
        group("終了タイマー")
        val timer = store.timer(selected)
        page.addView(number(if (timer == 0) "なし" else "${timer}分", 23f))
        timerOptions.chunked(3).forEach { times ->
            page.addView(row().apply {
                weighted(*times.map { minutes ->
                    button(if (minutes == 0) "なし" else "${minutes}分", timer == minutes) {
                        setTimer(minutes)
                    }.apply { isSelected = timer == minutes }
                }.toTypedArray())
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        page.addView(flat("任意の時間を設定") {
            val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; hint = "分（1〜1440）" }
            val dialog = AlertDialog.Builder(this).setTitle("任意の終了時間").setView(input)
                .setNegativeButton("キャンセル", null).setPositiveButton("設定", null).show()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val minutes = input.text.toString().toIntOrNull()
                if (minutes != null && minutes in 1..1440) {
                    dialog.dismiss()
                    setTimer(minutes)
                } else input.error = "1〜1440分で入力してください"
            }
        })
        if (selected == Mode.Sleep) {
            group("導入時間")
            page.addView(button("${store.intro}分　›") {
                choose("導入時間（次回の再生から）", introOptions.map { "${it}分" }, introOptions.indexOf(store.intro)) {
                    store.intro = introOptions[it]
                    render(0)
                }
            })
        }
    }

    private fun setTimer(minutes: Int) {
        store.timer(selected, minutes)
        PlaybackService.current?.takeIf { it.mode == selected }?.timer(minutes)
        render(0)
    }

    private fun isOverSlider(view: View, x: Int, y: Int): Boolean {
        if (view.visibility != View.VISIBLE) return false
        val rect = android.graphics.Rect()
        if (!view.getGlobalVisibleRect(rect) || !rect.contains(x, y)) return false
        if (view is SeekBar || view is EditText) return true
        return view is ViewGroup && (0 until view.childCount).any { isOverSlider(view.getChildAt(it), x, y) }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (moving) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchX = event.rawX; touchY = event.rawY
                sliderTouch = isOverSlider(root, event.rawX.toInt(), event.rawY.toInt())
            }
            MotionEvent.ACTION_UP -> {
                val dx = event.rawX - touchX
                val dy = event.rawY - touchY
                if (!sliderTouch && kotlin.math.abs(dx) > dp(90) && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f) {
                    val next = (screen.ordinal + if (dx < 0) 1 else -1).coerceIn(0, Screen.entries.lastIndex)
                    if (next != screen.ordinal) {
                        event.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(event)
                        navigate(Screen.entries[next])
                        return true
                    }
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    @Deprecated("Platform back navigation")
    override fun onBackPressed() {
        if (screen != Screen.PLAYER) navigate(Screen.entries[screen.ordinal + if (screen.ordinal < Screen.PLAYER.ordinal) 1 else -1]) else super.onBackPressed()
    }

    private fun quickPage() {
        group("主要レイヤー")
        labels().forEachIndexed { i, label -> layer(label, i) }

    }

    private fun group(title: String) {
        page.addView(heading(title).apply { setPadding(0, dp(24), 0, dp(8)) })
    }

    private fun layer(title: String, index: Int, details: (LinearLayout.() -> Unit)? = null) {
        val container = column()
        page.addView(container)
        val detailPanel = details?.let { content ->
            column().apply {
                setPadding(dp(14), 0, dp(8), dp(8))
                background = this@MainActivity.background(surface, 8)
                content()
                visibility = if (index in expandedLayers) View.VISIBLE else View.GONE
            }
        }
        val toggle = detailPanel?.let { panel ->
            icon(if (index in expandedLayers) "up" else "down", "$title の詳細").apply {
                setOnClickListener {
                    val expanded = expandedLayers.add(index)
                    if (!expanded) expandedLayers.remove(index)
                    if (motion) android.transition.TransitionManager.beginDelayedTransition(
                        container, android.transition.AutoTransition().setDuration(170)
                    )
                    panel.visibility = if (expanded) View.VISIBLE else View.GONE
                    update(if (expanded) "up" else "down",
                        if (expanded) "$title の詳細を閉じる" else "$title の詳細を開く")
                }
            }
        }
        slider(container, title, index, values()[index].toInt(), trailing = toggle)
        if (detailPanel != null) container.addView(detailPanel)
    }

    private fun mixPage() {
        group("主要レイヤー")
        labels().forEachIndexed { i, title -> layer(title, i) }
        group("追加レイヤー")
        layer("低音ビート", 3) {
            slider(this, "テンポ", 4, values()[4].toInt(), 6, " BPM")
            slider(this, "アタック", 5, values()[5].toInt())
            slider(this, "タイトさ", 6, values()[6].toInt())
            addView(flat("パターン　${patterns[values()[16].toInt()]}　›") {
                choose("ビートパターン", patterns, values()[16].toInt()) { update(16, it.toDouble()); render(0) }
            })
        }
        layer("さざなみ", 7)
        layer("Lo-fiクラックル", 8) { slider(this, "柔らかさ", 14, values()[14].toInt()) }
        layer("鳥のさえずり", 9)
        layer("ざわつき", 10)
        group("空間・時間変化")
        slider(page, "イベントの多動度", 11, values()[11].toInt())
        slider(page, "左右の揺れ幅", 12, values()[12].toInt())
        slider(page, "左右移動の速さ", 13, values()[13].toInt())
        page.addView(flat("実験モード　${if (values()[17] > 0) "オン" else "オフ"}") {
            update(17, if (values()[17] > 0) 0.0 else 1.0)
            render(0)
        })
    }

    private fun historyPage() {
        val records = store.history().asReversed()
        if (records.isEmpty()) page.addView(column().apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(42), 0, dp(24))
            addView(IconButton("history", "", accent).apply {
                background = this@MainActivity.background(surface, 32)
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, square(58))
            addView(text("まだ評価の記録がありません", 17f).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(16), 0, dp(6))
            })
            addView(text("再生中に「好き」「苦手」を選ぶと、ここに記録されます。", 14f, quiet).apply { gravity = Gravity.CENTER })
        })
        records.forEach { record ->
            val mode = Mode.from(record.optString("mode"))
            val mix = record.optJSONArray("mix")
            val date = record.optString("time").take(16).replace('T', ' ')
            val rating = if (record.optInt("sign") > 0) "好き" else "苦手"
            page.addView(column().apply {
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = ripple(surface, 10)
                isFocusable = true
                setOnClickListener { editRating(record) }
                addView(text("${mode.title}　$rating", 16f))
                addView(text(date, 13f, quiet))
                val recordedPhase = when (record.optString("phase")) {
                    "intro" -> "導入"
                    "background" -> "安定"
                    "continuous" -> "連続"
                    else -> ""
                }
                val levels = mixLabels(mode).mapIndexed { i, label -> "$label ${mix?.optInt(i) ?: 0}%" }
                addView(text((listOf(recordedPhase).filter(String::isNotEmpty) + levels).joinToString("　"), 13f, quiet))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        page.addView(flat(if (records.isEmpty()) "設定をJSONで書き出す" else "JSONを書き出す") {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "noizient.json")
            }, 1)
        })
    }

    private fun rebuildMixer() { if (::root.isInitialized && !moving) render(0) }

    private fun number(value: String, size: Float = 15f) = text(value, size).apply {
        fontFeatureSettings = "tnum"
    }

    private fun track() = LayerDrawable(arrayOf(
        background(border, 2), ClipDrawable(background(accent, 2), Gravity.START, ClipDrawable.HORIZONTAL)
    )).apply {
        setId(0, android.R.id.background)
        setId(1, android.R.id.progress)
        for (layer in 0..1) {
            setLayerHeight(layer, dp(3))
            setLayerGravity(layer, Gravity.FILL_HORIZONTAL or Gravity.CENTER_VERTICAL)
        }
    }

    private fun slider(container: LinearLayout, title: String, index: Int, value: Int, min: Int = 0,
                       unit: String = "%", trailing: View? = null) {
        val amount = number("$value$unit")
        val name = text(title, color = if (value == 0) quiet else ink)
        container.addView(row().apply {
            addView(name, LinearLayout.LayoutParams(0, -2, 1f))
            addView(amount)
            if (trailing != null) addView(trailing, square(48).apply { marginStart = dp(4) })
        })
        val slider = seek(title, index, value, min) {
            amount.text = "$it$unit"
            name.setTextColor(if (it == 0) quiet else ink)
        }
        container.addView(slider, LinearLayout.LayoutParams(-1, dp(48)))
    }

    private fun seek(title: String, index: Int, value: Int, minimum: Int, onValue: (Int) -> Unit) = SeekBar(this).apply {
        min = minimum
        max = 100
        keyProgressIncrement = 1
        thumb = this@MainActivity.background(accent, 6).apply { setSize(dp(11), dp(11)) }
        thumbOffset = dp(5)
        splitTrack = false
        tickMark = null
        background = ripple(Color.TRANSPARENT, 8)
        setPadding(dp(6), 0, dp(6), 0)
        minimumHeight = dp(48)
        progressDrawable = track()
        progress = value
        contentDescription = title
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                onValue(progress)
                if (fromUser) update(index, progress.toDouble())
            }
        })
    }

    private fun update(index: Int, value: Double) {
        store.value(selected, index, value)
        PlaybackService.current?.takeIf { it.mode == selected }?.adjust(index, value)
    }

    private fun choose(title: String, items: List<String>, selected: Int, action: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(items.toTypedArray(), selected) { dialog, choice ->
            dialog.dismiss()
            action(choice)
        }.setNegativeButton("閉じる", null).show()
    }

    private fun changeMode(mode: Mode) {
        if (mode == selected) return
        val wasPlaying = PlaybackService.current?.playing == true
        selected = mode
        store.mode = mode
        feedback = null
        render(0)
        if (wasPlaying) queue(mode) else PlaybackService.current?.end()
    }

    private fun togglePlayback() {
        val service = PlaybackService.current
        when {
            service?.active == true && service.mode == selected && service.playing -> service.end()
            service?.active == true && service.mode == selected -> service.resumePlayback()
            else -> queue(selected)
        }
    }

    private fun queue(mode: Mode, record: JSONObject? = null) {
        waitingUntil = android.os.SystemClock.uptimeMillis() + 1600
        val service = PlaybackService.current
        if (service != null) {
            pending = mode
            resumeRecord = record
            service.end()
        } else launch(mode, record)
    }

    private fun launch(mode: Mode, record: JSONObject? = null) {
        val intent = Intent(this, PlaybackService::class.java).setAction(PlaybackService.PLAY).putExtra("mode", mode.key)
        if (record != null) {
            val values = store.values(mode)
            val mix = record.getJSONArray("mix")
            val addons = record.getJSONObject("addons")
            (0..2).forEach { values[it] = mix.optDouble(it, values[it]) }
            layerKeys.forEachIndexed { i, key -> values[i+3] = addons.optDouble(key, values[i+3]) }
            values[15] = record.optDouble("volume", values[15])
            values[16] = patterns.indexOf(addons.optString("pattern")).coerceAtLeast(0).toDouble()
            values[17] = if (addons.optBoolean("experimental")) 1.0 else 0.0
            intent.putExtra("values", values).putExtra("seed", record.getLong("seed"))
                .putExtra("intro", record.optInt("introSeconds") / 60)
        }
        startForegroundService(intent)
    }

    private fun editRating(record: JSONObject) {
        val form = column().apply { setPadding(dp(20), 0, dp(20), dp(16)) }
        val reason = EditText(this).apply { hint = "理由"; setText(record.optString("reason")) }
        val memo = EditText(this).apply { hint = "メモ"; setText(record.optString("memo")) }
        form.addView(reason)
        form.addView(memo)
        val scopes = listOf("recent", "now", "session")
        var scope = scopes.indexOf(record.optString("scope")).coerceAtLeast(0)
        val scopeNames = listOf("直近120秒", "現在", "セッション全体")
        val scopeButton = button(scopeNames[scope]) {}
        scopeButton.setOnClickListener {
            choose("評価対象", scopeNames, scope) { choice ->
                scope = choice
                scopeButton.text = scopeNames[choice]
            }
        }
        form.addView(scopeButton)
        form.addView(text("経過 ${clock(record.optDouble("elapsed", 0.0))}　·　シード ${record.optLong("seed")}", 14f))
        val mix = record.optJSONArray("mix")
        val recordedMode = Mode.from(record.optString("mode"))
        val names = if (recordedMode == Mode.Focus) listOf("持続音", "ざわめき", "脈動") else listOf("低い響き", "背景の質感", "チャイム")
        names.forEachIndexed { i, name -> form.addView(text("$name　${mix?.optInt(i) ?: 0}%", 14f)) }
        val addons = record.optJSONObject("addons")
        val titles = listOf("低音ビート", "テンポ", "アタック", "タイトさ", "さざなみ", "Lo-fiクラックル", "鳥のさえずり", "ざわつき", "イベントの多動度", "左右の揺れ幅", "左右移動の速さ", "柔らかさ")
        layerKeys.forEachIndexed { i, key -> form.addView(text("${titles[i]}　${addons?.optInt(key) ?: 0}${if (i == 1) " BPM" else "%"}", 14f)) }
        form.addView(text("パターン　${addons?.optString("pattern").orEmpty()}", 14f))
        form.addView(button("同じ配合・シードで再生") {
            selected = Mode.from(record.optString("mode"))
            store.mode = selected
            buildPage()
            queue(selected, record)
        })
        val id = record.optString("id")
        AlertDialog.Builder(this).setTitle(if (record.optInt("sign") > 0) "好き" else "苦手")
            .setView(ScrollView(this).apply { addView(form) })
            .setNegativeButton("閉じる", null)
            .setNeutralButton("削除") { _, _ ->
                AlertDialog.Builder(this).setMessage("この評価を削除しますか？").setNegativeButton("キャンセル", null)
                    .setPositiveButton("削除") { _, _ -> store.saveHistory(store.history().filter { it.optString("id") != id }); render(0) }.show()
            }
            .setPositiveButton("保存") { _, _ ->
                record.put("reason", reason.text.toString().trim()).put("memo", memo.text.toString().trim()).put("scope", scopes[scope])
                store.saveHistory(store.history().map { if (it.optString("id") == id) record else it })
            }.show()
    }

    @Deprecated("Uses the platform document picker callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        runCatching {
            checkNotNull(contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(store.export().toString(2)) }
        }.onFailure {
            AlertDialog.Builder(this).setMessage("JSONを書き出せませんでした。").setPositiveButton("閉じる", null).show()
        }
    }
}

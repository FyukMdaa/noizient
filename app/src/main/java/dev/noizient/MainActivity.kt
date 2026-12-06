package dev.noizient

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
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
    private lateinit var play: Button
    private lateinit var stop: Button
    private lateinit var like: Button
    private lateinit var dislike: Button
    private enum class Screen { HISTORY, SESSION, PLAYER, QUICK, MIX }
    private var screen = Screen.PLAYER
    private val expandedLayers = mutableSetOf<Int>()
    private lateinit var root: FrameLayout
    private var touchX = 0f
    private var touchY = 0f
    private var sliderTouch = false
    private var displayedSession: PlaybackService? = null
    private var feedback: String? = null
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
                rebuildMixer()
            }
            if (live != null) waitingUntil = 0
            val busy = pending != null || android.os.SystemClock.uptimeMillis() < waitingUntil
            play.isEnabled = !busy
            if (::stop.isInitialized) stop.isEnabled = live != null
            val active = live?.takeIf { it.mode == selected }
            like.isEnabled = active != null
            dislike.isEnabled = active != null
            play.text = when {
                busy -> "準備中"
                active?.playing == true -> "停止"
                else -> "再生"
            }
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
        setTypeface(null, Typeface.BOLD)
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
        if (next == screen) return
        val direction = if (next.ordinal > screen.ordinal) 1 else -1
        screen = next
        render(direction)
    }

    private fun buildPage() {
        window.statusBarColor = canvas
        window.navigationBarColor = canvas
        window.decorView.systemUiVisibility = 0
        root = FrameLayout(this).apply {
            setBackgroundColor(canvas)
            if (Build.VERSION.SDK_INT >= 35) setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        setContentView(root)
        render(0)
    }

    private fun render(direction: Int) {
        val previous = if (root.childCount > 0) root.getChildAt(root.childCount - 1) else null
        val scroll = ScrollView(this).apply { isFillViewport = true; setBackgroundColor(canvas) }
        page = column().apply { setPadding(dp(24), dp(8), dp(24), dp(24)) }
        scroll.addView(page, FrameLayout.LayoutParams(-1, -2))
        root.addView(scroll)
        if (previous != null && direction != 0) {
            val distance = resources.displayMetrics.widthPixels.toFloat()
            scroll.translationX = direction * distance
            scroll.animate().translationX(0f).setDuration(260).start()
            previous.animate().translationX(-direction * distance).setDuration(260).withEndAction { root.removeView(previous) }.start()
        } else if (previous != null) root.removeView(previous)
        val header = row()
        header.addView(text(if (screen == Screen.PLAYER) "noizient" else when (screen) {
            Screen.HISTORY -> "History"; Screen.SESSION -> "Session"; Screen.QUICK -> "Quick Mix"; Screen.MIX -> "Sound Mix"; else -> "noizient"
        }, 21f).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }, LinearLayout.LayoutParams(0, -2, 1f))
        if (screen != Screen.PLAYER) header.addView(flat("‹ Player") { navigate(Screen.PLAYER) })
        else header.addView(flat("履歴") { navigate(Screen.HISTORY) })
        page.addView(header)
        // Keep transport references available on every screen; the service owns audio state.
        status = text("停止中", 14f, quiet)
        play = flat("再生") { togglePlayback() }
        stop = flat("停止") { PlaybackService.current?.end() }
        like = flat("好き") { rate(1) }
        dislike = flat("苦手") { rate(-1) }
        if (screen != Screen.PLAYER) {
            page.addView(row().apply {
                addView(status, LinearLayout.LayoutParams(0, -2, 1f))
                addView(play)
            })
        }
        when (screen) {
            Screen.PLAYER -> playerPage()
            Screen.SESSION -> sessionPage()
            Screen.QUICK -> quickPage()
            Screen.MIX -> mixPage()
            Screen.HISTORY -> historyPage()
        }
    }

    private fun values() = PlaybackService.current?.takeIf { it.active && it.mode == selected }?.values ?: store.values(selected)
    private fun labels() = if (selected == Mode.Focus) listOf("持続音", "ざわめき", "脈動") else listOf("低い響き", "背景の質感", "チャイム")
    private fun rate(sign: Int) {
        if (PlaybackService.current?.takeIf { it.mode == selected }?.rating(sign) == true) {
            feedback = if (sign > 0) "「好き」を記録しました" else "「苦手」を記録しました"
            feedbackView?.text = feedback
            status.announceForAccessibility(feedback)
        }
    }

    private fun playerPage() {
        page.addView(row().apply {
            gravity = Gravity.CENTER
            addView(flat(if (selected == Mode.Focus) "Focus  ━" else "Focus") { changeMode(Mode.Focus) })
            addView(flat(if (selected == Mode.Sleep) "Sleep  ━" else "Sleep") { changeMode(Mode.Sleep) })
        })
        val visual = FrameLayout(this).apply {
            background = background(surface, 180)
            contentDescription = "音響レイヤーの配合を表す静かな波紋"
        }
        val rings = SoundVisualization(this)
        visual.addView(rings, FrameLayout.LayoutParams(-1, -1))
        play = button("再生", true) { togglePlayback() }.apply {
            background = background(accent, 80)
            textSize = 17f
        }
        visual.addView(play, FrameLayout.LayoutParams(dp(92), dp(92), Gravity.CENTER))
        page.addView(visual, LinearLayout.LayoutParams(dp(240), dp(240)).apply { gravity = Gravity.CENTER; topMargin = dp(8) })
        page.addView(text(if (selected == Mode.Focus) "集中のための持続音" else "入眠前の静けさ", 22f).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(4))
        })
        status.gravity = Gravity.CENTER
        page.addView(status)
        page.addView(row().apply {
            gravity = Gravity.CENTER
            addView(dislike); addView(flat("タイマー") { navigate(Screen.SESSION) }); addView(like)
        })
        feedbackView = text(feedback.orEmpty(), 12f, quiet).apply { gravity = Gravity.CENTER; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        page.addView(feedbackView)
        slider(page, "マスター音量", 15, values()[15].toInt())
        page.addView(row().apply {
            addView(text("SOUND MIX", 13f, quiet).apply { letterSpacing = .1f }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(flat("調整 ›") { navigate(Screen.QUICK) })
            addView(flat("編集 ›") { navigate(Screen.MIX) })
        })
        page.addView(row().apply {
            labels().forEachIndexed { i, label ->
                val v = values()[i].toInt()
                addView(column().apply {
                    addView(text(label, 13f, quiet)); addView(text("$v%", 18f).apply { setPadding(0, dp(5), 0, dp(5)) })
                    addView(View(this@MainActivity).apply { setBackgroundColor(accent); alpha = .25f + .75f * v / 100f }, LinearLayout.LayoutParams(-1, dp(3)))
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = dp(16) })
            }
        })
    }

    private inner class SoundVisualization(context: android.content.Context) : View(context) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            val v = values()
            paint.style = android.graphics.Paint.Style.STROKE
            paint.strokeWidth = dp(1).toFloat()
            for (i in 0..2) {
                paint.color = accent
                paint.alpha = (30 + v[i] * .55).toInt().coerceIn(0, 110)
                canvas.drawCircle(width / 2f, height / 2f, dp(57 + i * 18).toFloat(), paint)
            }
        }
    }

    private fun sessionPage() {
        page.addView(text("現在の再生セッション", 14f, quiet).apply { setPadding(0, dp(20), 0, dp(12)) })
        if (selected == Mode.Sleep) page.addView(flat("導入時間　${store.intro}分　›") {
            choose("導入時間（次回の再生から）", introOptions.map { "${it}分" }, introOptions.indexOf(store.intro)) { store.intro = introOptions[it]; render(0) }
        })
        val timer = store.timer(selected)
        page.addView(flat("終了タイマー　${if (timer == 0) "なし" else "${timer}分"}　›") {
            choose("終了タイマー", timerOptions.map { if (it == 0) "なし" else "${it}分" } + "任意の時間", timerOptions.indexOf(timer)) {
                if (it == timerOptions.size) {
                    val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; hint = "分（1〜1440）" }
                    AlertDialog.Builder(this).setTitle("任意の終了時間").setView(input).setNegativeButton("キャンセル", null)
                        .setPositiveButton("設定") { _, _ ->
                            input.text.toString().toIntOrNull()?.takeIf { minutes -> minutes in 1..1440 }?.let { minutes -> setTimer(minutes) }
                        }.show()
                } else setTimer(timerOptions[it])
            }
        })
        page.addView(text("タイマーは最後の20秒でフェードアウトします。", 14f, quiet).apply { setPadding(0, dp(12), 0, dp(24)) })
        page.addView(flat("‹ 履歴") { navigate(Screen.HISTORY) })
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
        if (screen != Screen.PLAYER) navigate(Screen.PLAYER) else super.onBackPressed()
    }

    private fun quickPage() {
        page.addView(text("主要レイヤーの配合", 14f, quiet).apply { setPadding(0, dp(20), 0, dp(12)) })
        labels().forEachIndexed { i, label -> slider(page, label, i, values()[i].toInt()) }
        page.addView(flat("すべてのレイヤーを編集　›") { navigate(Screen.MIX) })
    }

    private fun group(title: String) { page.addView(heading(title).apply { setPadding(0, dp(24), 0, dp(8)) }) }
    private fun layer(title: String, description: String, index: Int, details: (() -> Unit)? = null) {
        val value = values()[index].toInt()
        val line = row()
        line.addView(column().apply {
            alpha = if (value == 0) .55f else 1f
            addView(text(title, 16f)); addView(text(description, 13f, quiet))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (details != null) line.addView(flat(if (index in expandedLayers) "詳細 ∧" else "詳細 ∨") {
            if (!expandedLayers.add(index)) expandedLayers.remove(index)
            render(0)
        })
        page.addView(line)
        slider(page, "配合", index, value)
        if (index in expandedLayers) details?.invoke()
    }
    private fun mixPage() {
        group("主要レイヤー")
        labels().forEachIndexed { i, title -> layer(title, "音の基礎となるレイヤー", i) }
        group("追加レイヤー")
        layer("低音ビート", "周期的な低音", 3) {
            slider(page, "テンポ", 4, values()[4].toInt(), 6, " BPM")
            slider(page, "アタック", 5, values()[5].toInt())
            slider(page, "タイトさ", 6, values()[6].toInt())
            page.addView(flat("パターン　${patterns[values()[16].toInt()]}　›") {
                choose("ビートパターン", patterns, values()[16].toInt()) { update(16, it.toDouble()); render(0) }
            })
        }
        layer("さざなみ", "緩やかな波の質感", 7)
        layer("Lo-fiクラックル", "柔らかな粒の質感", 8) { slider(page, "柔らかさ", 14, values()[14].toInt()) }
        layer("鳥のさえずり", "散発的な鳥の声", 9)
        layer("ざわつき", "背景の動き", 10)
        group("空間・時間変化")
        slider(page, "イベントの多動度", 11, values()[11].toInt())
        slider(page, "左右の揺れ幅", 12, values()[12].toInt())
        slider(page, "左右移動の速さ", 13, values()[13].toInt())
        page.addView(flat("実験モード　${if (values()[17] > 0) "オン" else "オフ"}") { update(17, if (values()[17] > 0) 0.0 else 1.0); render(0) })
    }
    private fun historyPage() {
        val records = store.history().asReversed()
        page.addView(text("評価の記録", 14f, quiet).apply { setPadding(0, dp(24), 0, dp(8)) })
        if (records.isEmpty()) page.addView(text("評価はまだありません。", 16f, quiet))
        records.forEach { record ->
            page.addView(flat("${Mode.from(record.optString("mode")).title}　${if (record.optInt("sign") > 0) "好き" else "苦手"}　${record.optString("time").take(16).replace('T', ' ')}　›") { editRating(record) })
        }
        page.addView(flat("JSONを書き出す") {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"; putExtra(Intent.EXTRA_TITLE, "noizient.json") }, 1)
        })
        page.addView(flat("Session　›") { navigate(Screen.SESSION) })
    }
    private fun rebuildMixer() { if (::root.isInitialized) render(0) }

    private fun slider(container: LinearLayout, title: String, index: Int, value: Int, min: Int = 0, unit: String = "%") {
        val amount = text("$value$unit", 15f, quiet)
        container.addView(row().apply {
            setPadding(0, dp(8), 0, 0)
            addView(text(title), LinearLayout.LayoutParams(0, -2, 1f))
            addView(amount)
        })
        val bar = SeekBar(this).apply {
            this.min = min
            max = 100
            progress = value
            keyProgressIncrement = 1
            thumb = null
            splitTrack = false
            tickMark = null
            background = null
            setPadding(0, 0, 0, 0)
            minimumHeight = dp(48)
            val track = this@MainActivity.background(border, 1).apply { setSize(dp(1), dp(4)) }
            val fill = this@MainActivity.background(accent, 1).apply { setSize(dp(1), dp(4)) }
            progressDrawable = LayerDrawable(arrayOf(track, ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL))).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
                for (layer in 0..1) {
                    setLayerHeight(layer, dp(4))
                    setLayerGravity(layer, Gravity.FILL_HORIZONTAL or Gravity.CENTER_VERTICAL)
                }
            }
            progress = min
            progress = value
            contentDescription = title
            setOnFocusChangeListener { view, focused ->
                view.background = if (focused) this@MainActivity.background(Color.TRANSPARENT, 6, accent) else null
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    amount.text = "$progress$unit"
                    if (fromUser) update(index, progress.toDouble())
                }
            })
        }
        container.addView(bar, LinearLayout.LayoutParams(-1, dp(48)))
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
        buildPage()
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

    private fun showHistory() {
        val records = store.history().asReversed()
        val positive = records.count { it.optInt("sign") > 0 }
        val title = "履歴　好き $positive 件・苦手 ${records.size - positive} 件"
        val labels = records.map {
            val mode = Mode.from(it.optString("mode"))
            val rating = if (it.optInt("sign") > 0) "好き" else "苦手"
            "${mode.title}　$rating　${it.optString("time").take(16).replace('T', ' ')}"
        }
        val dialog = AlertDialog.Builder(this).setTitle(title)
            .setNeutralButton("JSONを書き出す") { _, _ ->
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "noizient.json")
                }, 1)
            }.setNegativeButton("閉じる", null)
        if (records.isEmpty()) dialog.setMessage("評価はまだありません。")
        else dialog.setItems(labels.toTypedArray()) { _, index -> editRating(records[index]) }
        dialog.show()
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

package nya.nekomi.music.tv

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Nightingale Music TV — Ultra-smooth pure native Android 4.4+ (API 19 - API 36) TV Edition.
 * Built without Compose overhead for locked 60 FPS D-pad navigation on smart TVs & set-top boxes.
 */
class TvMainActivity : AppCompatActivity(), TvPlaybackListener {

    private enum class TvSection(val title: String, val iconGlyph: String) {
        HOME("首页推荐", "♪"),
        EXPLORE("探索发现", "✦"),
        CHARTS("热歌榜单", "★"),
        SEARCH("全网搜索", "⌕"),
        LIBRARY("我的歌单", "♫"),
        LOGIN("扫码登录", "⊞"),
        ABOUT("关于应用", "ⓘ"),
    }

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var player: TvPlayerManager

    private lateinit var rootFrame: FrameLayout
    private lateinit var auroraView: TvAuroraView
    private lateinit var mainRow: LinearLayout
    private lateinit var contentContainer: FrameLayout
    private lateinit var nowPlayingOverlay: FrameLayout

    private val navViews = mutableMapOf<TvSection, TextView>()
    private var currentSection: TvSection = TvSection.HOME
    private var activePlaylistTitle: String? = null
    private var lastBackPressMs: Long = 0L

    // Sidebar mini player views
    private lateinit var miniCard: LinearLayout
    private lateinit var miniCover: ImageView
    private lateinit var miniTitle: TextView
    private lateinit var miniArtist: TextView

    // Fullscreen Now Playing views
    private lateinit var npCover: ImageView
    private lateinit var npTitle: TextView
    private lateinit var npArtist: TextView
    private lateinit var npQualityBadge: TextView
    private lateinit var npProgress: ProgressBar
    private lateinit var npTimeLeft: TextView
    private lateinit var npTimeRight: TextView
    private lateinit var npPlayBtn: TextView
    private lateinit var npLikeBtn: TextView
    private lateinit var npRepeatBtn: TextView
    private lateinit var npLyricsList: RecyclerView
    private lateinit var npLyricsAdapter: TvLyricsAdapter
    private var lastActiveLyricIdx = -1

    // QR login polling job
    private var qrPollJob: Job? = null

    // Cached home & explore data so switching tabs is instantaneous
    private var cachedRecPlaylists: List<TvPlaylist> = emptyList()
    private var cachedHotTracks: List<TvTrack> = emptyList()
    private val cachedExploreTracks = mutableListOf<TvTrack>()
    private var explorePage: Int = 1
    private var exploreLoadingMore: Boolean = false
    private var selectedChartIdx: Int = 0
    private var lastSearchQuery: String = ""
    private var lastSearchResults: List<TvTrack> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        player = TvPlayerManager(this).apply { listener = this@TvMainActivity }

        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        auroraView = TvAuroraView(this)
        rootFrame.addView(auroraView, FrameLayout.LayoutParams(MATCH, MATCH))

        mainRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        mainRow.addView(buildSidebar(), LinearLayout.LayoutParams(dp(212), MATCH))

        contentContainer = FrameLayout(this).apply {
            setPadding(dp(28), dp(22), dp(28), dp(22))
        }
        mainRow.addView(contentContainer, LinearLayout.LayoutParams(0, MATCH, 1f))
        rootFrame.addView(mainRow, FrameLayout.LayoutParams(MATCH, MATCH))

        nowPlayingOverlay = buildNowPlayingOverlay().apply {
            visibility = View.GONE
        }
        rootFrame.addView(nowPlayingOverlay, FrameLayout.LayoutParams(MATCH, MATCH))

        setContentView(rootFrame)

        if (TvSessionStore.isLoggedIn && TvSessionStore.neteaseUid <= 0L) {
            uiScope.launch { TvDomesticBackend.refreshAccountProfile() }
        }

        switchSection(TvSection.HOME)
        navViews[TvSection.HOME]?.requestFocus()
        showDistributionCourtesyNoticeIfNeeded()
    }

    private fun showDistributionCourtesyNoticeIfNeeded() {
        val prefs = getSharedPreferences("nightingale_tv_prefs", MODE_PRIVATE)
        if (prefs.getBoolean("distribution_notice_v1_seen", false)) return
        runCatching {
            android.app.AlertDialog.Builder(this)
                .setTitle("🔴 重要提示：分发与宣传联系建议（GPL-3.0）")
                .setMessage(
                    "任何分发和宣传建议先通过 support@7319520.xyz 支持邮箱发送，之后再宣传和分发。\n\n" +
                        "（注：本提示仅为社区礼仪与协作建议，不构成 GPL-3.0 协议第 7 条之外的附加限制，亦不影响您依法享有的 GPL-3.0 全部自由权利。）",
                )
                .setPositiveButton("我知道了") { _, _ ->
                    prefs.edit().putBoolean("distribution_notice_v1_seen", true).apply()
                }
                .setCancelable(true)
                .show()
        }
    }

    override fun onDestroy() {
        qrPollJob?.cancel()
        player.destroy()
        uiScope.cancel()
        super.onDestroy()
    }

    // ---- Sidebar ----

    private fun buildSidebar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(170, 14, 16, 22))
            setPadding(dp(14), dp(22), dp(14), dp(18))
        }

        // Brand header
        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), dp(18))
        }
        val logo = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        brandRow.addView(logo, LinearLayout.LayoutParams(dp(38), dp(38)))
        val brandCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, 0, 0)
        }
        brandCol.addView(
            makeText("夜莺音乐", 17f, Color.WHITE, bold = true),
        )
        brandCol.addView(
            makeText("TV · 4.4+", 11f, Color.argb(180, 250, 45, 72), bold = true),
        )
        brandRow.addView(brandCol)
        bar.addView(brandRow)

        // Navigation buttons
        TvSection.values().forEach { section ->
            val btn = TextView(this).apply {
                text = "${section.iconGlyph}   ${section.title}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.argb(210, 235, 238, 245))
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(11), dp(14), dp(11))
                isFocusable = true
                isFocusableInTouchMode = false
                isClickable = true
                setOnClickListener { switchSection(section) }
                setOnFocusChangeListener { v, hasFocus ->
                    styleNavItem(v as TextView, section, hasFocus)
                }
            }
            val lp = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(6) }
            bar.addView(btn, lp)
            navViews[section] = btn
        }

        // Push mini player to bottom
        bar.addView(View(this), LinearLayout.LayoutParams(MATCH, 0, 1f))

        // Docked Mini Player card
        miniCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            isFocusable = true
            isClickable = true
            background = roundRect(Color.argb(190, 28, 30, 38), dp(12).toFloat())
            setOnClickListener {
                if (player.currentTrack != null) {
                    openNowPlaying()
                } else {
                    toast("请先选择一首歌曲播放")
                }
            }
            setOnFocusChangeListener { v, focused ->
                v.background = roundRect(
                    if (focused) Color.argb(235, 44, 24, 34) else Color.argb(190, 28, 30, 38),
                    dp(12).toFloat(),
                    strokeColor = if (focused) ACCENT_RED else Color.argb(40, 255, 255, 255),
                    strokePx = if (focused) dp(2) else dp(1),
                )
                scaleOnFocus(v, focused, 1.04f)
            }
        }
        miniCover = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        miniCard.addView(miniCover, LinearLayout.LayoutParams(dp(42), dp(42)))

        val miniTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, 0, 0)
        }
        miniTitle = makeText("未在播放", 13f, Color.WHITE, bold = true, singleLine = true)
        miniArtist = makeText("按确认展开播放页", 11f, Color.argb(170, 220, 224, 232), singleLine = true)
        miniTextCol.addView(miniTitle)
        miniTextCol.addView(miniArtist)
        miniCard.addView(miniTextCol, LinearLayout.LayoutParams(0, WRAP, 1f))

        bar.addView(miniCard, LinearLayout.LayoutParams(MATCH, WRAP))
        return bar
    }

    private fun styleNavItem(tv: TextView, section: TvSection, hasFocus: Boolean) {
        val active = section == currentSection
        val bg = when {
            hasFocus -> ACCENT_RED
            active -> Color.argb(54, 250, 45, 72)
            else -> Color.TRANSPARENT
        }
        val fg = when {
            hasFocus -> Color.WHITE
            active -> Color.rgb(255, 118, 136)
            else -> Color.argb(210, 226, 230, 238)
        }
        tv.background = roundRect(bg, dp(10).toFloat())
        tv.setTextColor(fg)
        scaleOnFocus(tv, hasFocus, 1.04f)
    }

    private fun refreshSidebarStyles() {
        navViews.forEach { (sec, tv) -> styleNavItem(tv, sec, tv.hasFocus()) }
    }

    // ---- Section Switching ----

    private fun switchSection(section: TvSection) {
        qrPollJob?.cancel()
        currentSection = section
        activePlaylistTitle = null
        refreshSidebarStyles()

        contentContainer.removeAllViews()
        when (section) {
            TvSection.HOME -> showHomeSection()
            TvSection.EXPLORE -> showExploreSection()
            TvSection.CHARTS -> showChartsSection()
            TvSection.SEARCH -> showSearchSection()
            TvSection.LIBRARY -> showLibrarySection()
            TvSection.LOGIN -> showLoginSection()
            TvSection.ABOUT -> showAboutSection()
        }
    }

    // ---- 1. Home Section (100% Lazy RecyclerView) ----

    private fun showHomeSection() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(makePageHeader("首页推荐", "网易云 · 酷狗 · Bilibili 多源高解析直连（无 YouTube 残留 · 懒加载）"))

        root.addView(makeSectionLabel("精选推荐歌单"))
        val playlistRv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@TvMainActivity, LinearLayoutManager.HORIZONTAL, false)
            clipToPadding = false
            setHasFixedSize(true)
            setItemViewCacheSize(6)
            setPadding(dp(4), dp(6), dp(24), dp(12))
        }
        val playlistAdapter = TvPlaylistCardAdapter { playlist -> openPlaylistDetail(playlist) }
        playlistRv.adapter = playlistAdapter
        root.addView(playlistRv, LinearLayout.LayoutParams(MATCH, dp(212)))

        root.addView(makeSectionLabel("热歌速递"))
        val status = makeText("正在懒加载精选曲库…", 14f, Color.argb(170, 220, 224, 235))
        root.addView(status)

        val tracksRv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@TvMainActivity)
            setItemViewCacheSize(8)
        }
        val trackAdapter = TvTrackListAdapter { tracks, idx ->
            player.playQueue(tracks, idx)
            openNowPlaying()
        }
        tracksRv.adapter = trackAdapter
        root.addView(tracksRv, LinearLayout.LayoutParams(MATCH, 0, 1f))
        contentContainer.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))

        if (cachedRecPlaylists.isNotEmpty()) {
            playlistAdapter.submit(cachedRecPlaylists)
        }
        if (cachedHotTracks.isNotEmpty()) {
            status.visibility = View.GONE
            trackAdapter.submit(cachedHotTracks)
        }

        uiScope.launch {
            if (cachedRecPlaylists.isEmpty()) {
                cachedRecPlaylists = TvDomesticBackend.fetchRecommendedPlaylists()
                if (currentSection == TvSection.HOME && activePlaylistTitle == null) {
                    playlistAdapter.submit(cachedRecPlaylists)
                }
            }
            if (cachedHotTracks.isEmpty()) {
                cachedHotTracks = TvDomesticBackend.fetchPlaylistTracks("3778678")
            }
            if (currentSection != TvSection.HOME || activePlaylistTitle != null) return@launch
            if (cachedHotTracks.isEmpty()) {
                status.visibility = View.VISIBLE
                status.text = "暂未拉取到曲库，请检查网络连接"
            } else {
                status.visibility = View.GONE
                trackAdapter.submit(cachedHotTracks)
            }
        }
    }

    // ---- 1.5 Explore Section (Infinite Lazy-Loaded Multi-Source Feed) ----

    private fun showExploreSection() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(makeText("探索发现", 26f, Color.WHITE, bold = true))
        titleCol.addView(
            makeText("多源智能推荐流 · 滚动到底自动无限懒加载下一批", 13f, Color.argb(170, 215, 220, 232))
                .apply { setPadding(0, dp(4), 0, 0) },
        )
        headerRow.addView(titleCol, LinearLayout.LayoutParams(0, WRAP, 1f))

        val statusLabel = makeText("", 13f, Color.argb(175, 220, 224, 235))
        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@TvMainActivity)
            setItemViewCacheSize(10)
        }
        val adapter = TvTrackListAdapter { tracks, idx ->
            player.playQueue(tracks, idx)
            openNowPlaying()
        }
        rv.adapter = adapter

        fun loadNextExplorePage(reset: Boolean) {
            if (exploreLoadingMore) return
            exploreLoadingMore = true
            if (reset) {
                cachedExploreTracks.clear()
                explorePage = 1
                adapter.submit(emptyList())
            }
            statusLabel.visibility = View.VISIBLE
            statusLabel.text = if (cachedExploreTracks.isEmpty()) "正在加载探索推荐流…" else "正在懒加载更多推荐…"
            uiScope.launch {
                try {
                    val seen = cachedExploreTracks.mapTo(HashSet()) { it.id }
                    val more = TvDomesticBackend.fetchExploreBatch(explorePage, seen)
                    explorePage++
                    if (currentSection != TvSection.EXPLORE) return@launch
                    if (more.isNotEmpty()) {
                        cachedExploreTracks.addAll(more)
                        adapter.submit(cachedExploreTracks.toList())
                        if (player.queue.isNotEmpty() && player.currentTrack != null &&
                            cachedExploreTracks.any { it.id == player.currentTrack?.id }
                        ) {
                            player.appendQueue(more)
                        }
                        statusLabel.text = "已加载 ${cachedExploreTracks.size} 首推荐 · 继续向下自动追加"
                    } else if (cachedExploreTracks.isEmpty()) {
                        statusLabel.text = "暂未获取到推荐流，请按右侧刷新重试"
                    }
                } finally {
                    exploreLoadingMore = false
                }
            }
        }

        val refreshBtn = makePillButton("换一批", accent = true) { loadNextExplorePage(reset = true) }
        headerRow.addView(refreshBtn)
        root.addView(headerRow)
        root.addView(statusLabel.apply { setPadding(dp(4), 0, 0, dp(8)) })

        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
                val lastVisible = lm.findLastVisibleItemPosition()
                if (!exploreLoadingMore && cachedExploreTracks.isNotEmpty() && lastVisible >= cachedExploreTracks.size - 5) {
                    loadNextExplorePage(reset = false)
                }
            }
        })
        root.addView(rv, LinearLayout.LayoutParams(MATCH, 0, 1f))
        contentContainer.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))

        if (cachedExploreTracks.isNotEmpty()) {
            adapter.submit(cachedExploreTracks.toList())
            statusLabel.text = "已加载 ${cachedExploreTracks.size} 首推荐 · 继续向下自动追加"
        } else {
            loadNextExplorePage(reset = false)
        }
    }

    private fun openPlaylistDetail(playlist: TvPlaylist) {
        activePlaylistTitle = playlist.title
        contentContainer.removeAllViews()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(14))
        }
        val backBtn = makePillButton("← 返回", accent = false) {
            switchSection(currentSection)
        }
        topRow.addView(backBtn)
        val titleView = makeText(playlist.title, 22f, Color.WHITE, bold = true, singleLine = true).apply {
            setPadding(dp(16), 0, 0, 0)
        }
        topRow.addView(titleView, LinearLayout.LayoutParams(0, WRAP, 1f))
        root.addView(topRow)

        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@TvMainActivity)
        }
        val adapter = TvTrackListAdapter { tracks, idx ->
            player.playQueue(tracks, idx)
            openNowPlaying()
        }
        rv.adapter = adapter
        root.addView(rv, LinearLayout.LayoutParams(MATCH, 0, 1f))
        contentContainer.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))

        uiScope.launch {
            val tracks = TvDomesticBackend.fetchPlaylistTracks(playlist.id)
            if (activePlaylistTitle == playlist.title) {
                adapter.submit(tracks)
                if (tracks.isNotEmpty()) rv.post { rv.getChildAt(0)?.requestFocus() }
            }
        }
    }

    // ---- 2. Charts Section ----

    private fun showChartsSection() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(makePageHeader("热歌榜单", "按左右键切换榜单，按确认键立即全屏播放"))

        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(14))
        }
        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@TvMainActivity)
        }
        val adapter = TvTrackListAdapter { tracks, idx ->
            player.playQueue(tracks, idx)
            openNowPlaying()
        }
        rv.adapter = adapter

        val loadingText = makeText("正在加载榜单…", 14f, Color.argb(175, 220, 224, 232))

        fun loadChart(idx: Int) {
            selectedChartIdx = idx
            val (_, id) = TvDomesticBackend.CHARTS[idx]
            loadingText.visibility = View.VISIBLE
            adapter.submit(emptyList())
            uiScope.launch {
                val tracks = TvDomesticBackend.fetchPlaylistTracks(id)
                if (currentSection == TvSection.CHARTS && selectedChartIdx == idx) {
                    loadingText.visibility = View.GONE
                    adapter.submit(tracks)
                }
            }
        }

        TvDomesticBackend.CHARTS.forEachIndexed { idx, (name, _) ->
            val pill = makePillButton(name, accent = idx == selectedChartIdx) {
                loadChart(idx)
            }
            val lp = LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(10) }
            chipRow.addView(pill, lp)
        }

        root.addView(chipRow)
        root.addView(loadingText)
        root.addView(rv, LinearLayout.LayoutParams(MATCH, 0, 1f))
        contentContainer.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))
        loadChart(selectedChartIdx)
    }

    // ---- 3. Search Section ----

    private fun showSearchSection() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(makePageHeader("全网搜索", "支持遥控器软键盘、语音输入与外接键盘"))

        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        val input = EditText(this).apply {
            setText(lastSearchQuery)
            hint = "输入歌名、歌手或专辑名…"
            setHintTextColor(Color.argb(130, 210, 214, 225))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(16), dp(11), dp(16), dp(11))
            background = roundRect(Color.argb(170, 28, 30, 40), dp(10).toFloat(), Color.argb(60, 255, 255, 255), dp(1))
            setOnFocusChangeListener { v, f ->
                v.background = roundRect(
                    Color.argb(200, 34, 36, 48),
                    dp(10).toFloat(),
                    if (f) ACCENT_RED else Color.argb(60, 255, 255, 255),
                    if (f) dp(2) else dp(1),
                )
            }
        }
        searchRow.addView(input, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(12) })

        val statusLabel = makeText("", 13f, Color.argb(170, 210, 215, 225))
        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@TvMainActivity)
        }
        val adapter = TvTrackListAdapter { tracks, idx ->
            player.playQueue(tracks, idx)
            openNowPlaying()
        }
        rv.adapter = adapter
        adapter.submit(lastSearchResults)

        fun runSearch(keyword: String) {
            val q = keyword.trim()
            if (q.isBlank()) return
            lastSearchQuery = q
            input.setText(q)
            statusLabel.text = "正在搜索“$q”…"
            uiScope.launch {
                val list = TvDomesticBackend.searchTracks(q)
                if (currentSection == TvSection.SEARCH) {
                    lastSearchResults = list
                    statusLabel.text = if (list.isEmpty()) "未找到与“$q”相关的歌曲" else "共找到 ${list.size} 首歌曲"
                    adapter.submit(list)
                }
            }
        }

        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                runSearch(input.text.toString())
                true
            } else false
        }

        val searchBtn = makePillButton("搜索", accent = true) { runSearch(input.text.toString()) }
        searchRow.addView(searchBtn)
        root.addView(searchRow)

        // Hot search quick chips
        val hotRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(10))
        }
        TvDomesticBackend.HOT_SEARCH_TAGS.forEach { tag ->
            val chip = makePillButton(tag, accent = false) { runSearch(tag) }
            hotRow.addView(chip, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(8) })
        }
        root.addView(hotRow)
        root.addView(statusLabel.apply { setPadding(dp(4), 0, 0, dp(8)) })
        root.addView(rv, LinearLayout.LayoutParams(MATCH, 0, 1f))

        contentContainer.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    // ---- 4. Library / My Playlists Section (100% Lazy RecyclerView) ----

    private fun showLibrarySection() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(
            makePageHeader(
                "我的歌单与收藏",
                if (TvSessionStore.isLoggedIn) "已登录网易云：${TvSessionStore.neteaseNickname} · 喜欢歌曲自动同步云端" else "本地红心收藏 · 扫码登录后自动同步云端歌单与喜欢",
            ),
        )

        if (TvSessionStore.isLoggedIn) {
            root.addView(makeSectionLabel("我的网易云歌单"))
            val rv = RecyclerView(this).apply {
                layoutManager = LinearLayoutManager(this@TvMainActivity, LinearLayoutManager.HORIZONTAL, false)
                clipToPadding = false
                setHasFixedSize(true)
                setItemViewCacheSize(6)
                setPadding(dp(4), dp(6), dp(24), dp(12))
            }
            val plAdapter = TvPlaylistCardAdapter { openPlaylistDetail(it) }
            rv.adapter = plAdapter
            root.addView(rv, LinearLayout.LayoutParams(MATCH, dp(212)))
            uiScope.launch {
                val mine = TvDomesticBackend.fetchUserPlaylists()
                if (currentSection == TvSection.LIBRARY && activePlaylistTitle == null) {
                    plAdapter.submit(mine)
                }
            }
        }

        val favs = TvSessionStore.getFavorites()
        root.addView(makeSectionLabel("本地喜欢（${favs.size} 首）"))
        if (favs.isEmpty()) {
            root.addView(makeText("暂无红心收藏歌曲，在播放页点击“喜欢”即可添加", 14f, Color.argb(170, 210, 214, 224)))
        } else {
            val favRv = RecyclerView(this).apply {
                layoutManager = LinearLayoutManager(this@TvMainActivity)
                setItemViewCacheSize(8)
            }
            val favAdapter = TvTrackListAdapter { tracks, idx ->
                player.playQueue(tracks, idx)
                openNowPlaying()
            }
            favRv.adapter = favAdapter
            favAdapter.submit(favs)
            root.addView(favRv, LinearLayout.LayoutParams(MATCH, 0, 1f))
        }

        contentContainer.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    // ---- 5. QR Scan Login Section ----

    private fun showLoginSection() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        root.addView(makePageHeader("网易云音乐扫码登录", "无需遥控器输入密码，使用手机网易云音乐 App 扫码即可同步歌单与高清音质"))

        if (TvSessionStore.isLoggedIn) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(32), dp(28), dp(32), dp(28))
                background = roundRect(Color.argb(170, 22, 24, 34), dp(16).toFloat())
            }
            card.addView(makeText("已登录账号", 14f, Color.argb(170, 210, 215, 226)))
            card.addView(
                makeText(TvSessionStore.neteaseNickname.ifBlank { "网易云音乐用户" }, 24f, Color.WHITE, bold = true).apply {
                    setPadding(0, dp(8), 0, dp(18))
                },
            )
            card.addView(
                makePillButton("退出登录", accent = true) {
                    TvSessionStore.clearAccount()
                    toast("已退出登录")
                    switchSection(TvSection.LOGIN)
                },
            )
            root.addView(card, LinearLayout.LayoutParams(dp(420), WRAP).apply { topMargin = dp(24) })
            contentContainer.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))
            return
        }

        val qrBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(22), dp(24), dp(22))
            background = roundRect(Color.argb(175, 22, 24, 34), dp(18).toFloat())
        }
        val qrWrap = FrameLayout(this).apply {
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = roundRect(Color.WHITE, dp(14).toFloat())
        }
        val qrImg = ImageView(this)
        qrWrap.addView(qrImg, FrameLayout.LayoutParams(dp(220), dp(220)))
        qrBox.addView(qrWrap, LinearLayout.LayoutParams(WRAP, WRAP))

        val statusTv = makeText("正在生成登录二维码…", 15f, Color.WHITE, bold = true).apply {
            setPadding(0, dp(16), 0, dp(12))
        }
        qrBox.addView(statusTv)
        val refreshBtn = makePillButton("刷新二维码", accent = false) {
            switchSection(TvSection.LOGIN)
        }
        qrBox.addView(refreshBtn)

        root.addView(qrBox, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(12) })
        contentContainer.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))

        qrPollJob = uiScope.launch {
            val key = TvDomesticBackend.createNeteaseQrKey()
            if (key == null) {
                statusTv.text = "二维码生成失败，请点击刷新重试"
                return@launch
            }
            val qrUrl = "https://music.163.com/login?codekey=$key"
            val bmp = TvImageLoader.generateQrBitmap(qrUrl, 360)
            if (bmp != null) qrImg.setImageBitmap(bmp)
            statusTv.text = "请打开手机网易云音乐 App 扫一扫"

            while (isActive && currentSection == TvSection.LOGIN) {
                delay(2200L)
                val (code, msg) = TvDomesticBackend.pollNeteaseQr(key)
                when (code) {
                    800 -> {
                        statusTv.text = "二维码已过期，请点击下方刷新"
                        break
                    }
                    801 -> statusTv.text = "等待扫码中…"
                    802 -> statusTv.text = "已扫码，请在手机端点击确认登录"
                    803 -> {
                        statusTv.text = "登录成功！"
                        toast("网易云音乐登录成功")
                        switchSection(TvSection.LIBRARY)
                        break
                    }
                    else -> if (msg.isNotBlank()) statusTv.text = msg
                }
            }
        }
    }

    // ---- 6. About Section ----

    private fun showAboutSection() {
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(makePageHeader("关于 Nightingale Music TV", "极简流畅的原生大屏音乐体验"))

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(22), dp(24), dp(22))
            background = roundRect(Color.argb(175, 22, 24, 34), dp(16).toFloat())
        }
        card.addView(makeText("Nightingale Music TV（夜莺音乐电视版）", 20f, Color.WHITE, bold = true))
        card.addView(
            makeText(
                "版本：v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})  ·  开发者：Nekomi  ·  开源协议：GNU GPL v3.0",
                14f,
                Color.rgb(255, 118, 136),
                bold = true,
            ).apply { setPadding(0, dp(8), 0, dp(14)) },
        )
        card.addView(
            makeText(
                "• 运行环境：Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})，原生最低兼容 Android 4.4 KitKat (API 19)\n" +
                    "• 极速架构：纯原生 Android View + 全页面 RecyclerView 懒加载 + 硬件加速流光引擎，低内存老电视盒子亦可保持 60 FPS 丝滑遥控\n" +
                    "• 完整曲库：网易云音乐、酷狗音乐与 Bilibili 多源解析（彻底移除 YouTube 残留），支持手机扫码同步歌单、红心云同步、探索无限推荐流与全屏同步翻译歌词\n" +
                    "• 加速更新：内置 Cloudflare 边缘加速直链（https://music.7319520.xyz/dl/tv）与 GitHub 备选\n" +
                    "• 代码仓库：https://github.com/nekomi66/Nightingale-Music",
                14f,
                Color.argb(215, 226, 230, 240),
            ).apply { setLineSpacing(dp(6).toFloat(), 1f) },
        )
        val updateStatus = makeText("", 13f, Color.argb(200, 140, 220, 255)).apply {
            setPadding(0, dp(12), 0, dp(8))
            visibility = View.GONE
        }
        card.addView(updateStatus)
        val checkBtn = makePillButton("检查更新（Cloudflare 加速）", accent = true) {
            updateStatus.visibility = View.VISIBLE
            updateStatus.text = "正在检查最新版本…"
            uiScope.launch {
                val res = TvDomesticBackend.checkLatestTvRelease()
                if (currentSection != TvSection.ABOUT) return@launch
                if (res == null) {
                    updateStatus.text = "检查更新失败，请检查网络连接"
                } else {
                    val (latest, dlUrl) = res
                    updateStatus.text = if (latest == BuildConfig.VERSION_NAME) {
                        "当前已是最新版本 v$latest"
                    } else {
                        "发现新版本 v$latest！加速直链：$dlUrl"
                    }
                }
            }
        }
        card.addView(checkBtn, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(6) })
        col.addView(card, LinearLayout.LayoutParams(MATCH, WRAP))
        scroll.addView(col, ViewGroup.LayoutParams(MATCH, WRAP))
        contentContainer.addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    // ---- Fullscreen Now-Playing Overlay ----

    private fun buildNowPlayingOverlay(): FrameLayout {
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(215, 8, 9, 14))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(44), dp(34), dp(44), dp(34))
        }

        // Left: Cover + Title/Artist + Scrubber + Transport
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, dp(32), 0)
        }
        npCover = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        left.addView(npCover, LinearLayout.LayoutParams(dp(256), dp(256)))

        npTitle = makeText("夜莺音乐", 22f, Color.WHITE, bold = true, singleLine = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(4))
        }
        npArtist = makeText("—", 15f, Color.argb(180, 220, 225, 235), singleLine = true).apply {
            gravity = Gravity.CENTER
        }
        npQualityBadge = makeText("", 11f, Color.rgb(255, 130, 148), bold = true, singleLine = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
            visibility = View.GONE
        }
        left.addView(npTitle, LinearLayout.LayoutParams(MATCH, WRAP))
        left.addView(npArtist, LinearLayout.LayoutParams(MATCH, WRAP))
        left.addView(npQualityBadge, LinearLayout.LayoutParams(MATCH, WRAP))

        npProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
        }
        left.addView(npProgress, LinearLayout.LayoutParams(dp(340), dp(8)).apply { topMargin = dp(16) })

        val timeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        npTimeLeft = makeText("0:00", 12f, Color.argb(170, 220, 225, 235))
        npTimeRight = makeText("0:00", 12f, Color.argb(170, 220, 225, 235)).apply { gravity = Gravity.END }
        timeRow.addView(npTimeLeft, LinearLayout.LayoutParams(0, WRAP, 1f))
        timeRow.addView(npTimeRight, LinearLayout.LayoutParams(0, WRAP, 1f))
        left.addView(timeRow, LinearLayout.LayoutParams(dp(340), WRAP).apply { topMargin = dp(4) })

        // Primary transport row
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        }
        val prevBtn = makePillButton("⏮ 上一首", accent = false) { player.previous() }
        npPlayBtn = makePillButton("⏸ 暂停", accent = true) { player.togglePlayPause() }
        val nextBtn = makePillButton("⏭ 下一首", accent = false) { player.next() }
        controls.addView(prevBtn, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(10) })
        controls.addView(npPlayBtn, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(10) })
        controls.addView(nextBtn)
        left.addView(controls)

        // Secondary action row
        val subControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        }
        npLikeBtn = makePillButton("♡ 喜欢", accent = false) {
            player.currentTrack?.let { t ->
                val liked = TvSessionStore.toggleFavorite(t)
                updateLikeButton(liked)
                if (TvSessionStore.isLoggedIn) {
                    uiScope.launch {
                        val synced = TvDomesticBackend.syncNeteaseFavorite(t, liked)
                        toast(
                            if (synced) {
                                if (liked) "已喜欢并同步至网易云" else "已取消喜欢并同步至网易云"
                            } else {
                                if (liked) "已加入本地喜欢" else "已取消喜欢"
                            },
                        )
                    }
                } else {
                    toast(if (liked) "已加入本地喜欢" else "已取消喜欢")
                }
            }
        }
        npRepeatBtn = makePillButton(player.repeatMode.label, accent = false) {
            val m = player.cycleRepeatMode()
            npRepeatBtn.text = m.label
        }
        val backBtn = makePillButton("返回列表", accent = false) { closeNowPlaying() }
        subControls.addView(npLikeBtn, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(10) })
        subControls.addView(npRepeatBtn, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(10) })
        subControls.addView(backBtn)
        left.addView(subControls)

        row.addView(left, LinearLayout.LayoutParams(0, MATCH, 0.45f))

        // Right: Big Synced Lyrics Column
        npLyricsList = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@TvMainActivity)
            isFocusable = false
            clipToPadding = false
            setPadding(dp(12), dp(110), dp(12), dp(160))
        }
        npLyricsAdapter = TvLyricsAdapter()
        npLyricsList.adapter = npLyricsAdapter
        row.addView(npLyricsList, LinearLayout.LayoutParams(0, MATCH, 0.55f))

        overlay.addView(row, FrameLayout.LayoutParams(MATCH, MATCH))
        return overlay
    }

    private fun openNowPlaying() {
        mainRow.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        nowPlayingOverlay.visibility = View.VISIBLE
        npPlayBtn.requestFocus()
    }

    private fun closeNowPlaying() {
        nowPlayingOverlay.visibility = View.GONE
        mainRow.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        miniCard.requestFocus()
    }

    private fun updateLikeButton(liked: Boolean) {
        npLikeBtn.text = if (liked) "♥ 已喜欢" else "♡ 喜欢"
    }

    // ---- TvPlaybackListener ----

    override fun onTrackChanged(track: TvTrack?) {
        if (track == null) return
        lastActiveLyricIdx = -1
        miniTitle.text = track.title
        miniArtist.text = track.artist
        npTitle.text = track.title
        npArtist.text = if (track.album.isNotBlank()) "${track.artist} · ${track.album}" else track.artist
        npQualityBadge.visibility = View.GONE
        npTimeLeft.text = "0:00"
        npTimeRight.text = formatClock(track.durationMs)
        npProgress.progress = 0
        updateLikeButton(TvSessionStore.isFavorite(track.id))

        TvImageLoader.load(track.coverUrl, miniCover, sizePx = 120, cornerRadiusPx = 12f)
        TvImageLoader.load(track.coverUrl, npCover, sizePx = 420, cornerRadiusPx = 26f) { bmp ->
            auroraView.transitionToColor(TvImageLoader.extractAuroraColor(bmp))
        }
    }

    override fun onPlaybackStateChanged(isPlaying: Boolean, isBuffering: Boolean) {
        npPlayBtn.text = when {
            isBuffering -> "⏳ 缓冲中"
            isPlaying -> "⏸ 暂停"
            else -> "▶ 播放"
        }
        val label = player.currentStreamLabel
        if (label.isNotBlank()) {
            npQualityBadge.text = label
            npQualityBadge.visibility = View.VISIBLE
        }
    }

    override fun onProgressChanged(positionMs: Long, durationMs: Long, activeLyricIndex: Int) {
        npTimeLeft.text = formatClock(positionMs)
        if (durationMs > 0) {
            npTimeRight.text = formatClock(durationMs)
            npProgress.progress = ((positionMs * 1000L) / durationMs).toInt().coerceIn(0, 1000)
        }
        if (activeLyricIndex != lastActiveLyricIdx && activeLyricIndex >= 0) {
            lastActiveLyricIdx = activeLyricIndex
            npLyricsAdapter.setActiveIndex(activeLyricIndex)
            val lm = npLyricsList.layoutManager as? LinearLayoutManager
            lm?.scrollToPositionWithOffset(activeLyricIndex, dp(130))
        }
    }

    override fun onLyricsLoaded(lines: List<TvLyricLine>) {
        lastActiveLyricIdx = -1
        npLyricsAdapter.submit(lines)
    }

    override fun onError(message: String) {
        toast(message)
    }

    // ---- Hardware Remote Key Handling ----

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                player.togglePlayPause()
                true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                player.next()
                true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                player.previous()
                true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                player.seekBy(15_000L)
                true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                player.seekBy(-15_000L)
                true
            }
            KeyEvent.KEYCODE_BACK -> {
                when {
                    nowPlayingOverlay.visibility == View.VISIBLE -> closeNowPlaying()
                    activePlaylistTitle != null -> switchSection(currentSection)
                    currentSection != TvSection.HOME -> {
                        switchSection(TvSection.HOME)
                        navViews[TvSection.HOME]?.requestFocus()
                    }
                    else -> {
                        val now = System.currentTimeMillis()
                        if (now - lastBackPressMs < 2000L) {
                            finish()
                        } else {
                            lastBackPressMs = now
                            toast("再按一次返回键退出夜莺音乐 TV")
                        }
                    }
                }
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    // ---- Adapters & View Builders ----

    private fun populateTrackRows(container: LinearLayout, tracks: List<TvTrack>) {
        tracks.forEachIndexed { idx, track ->
            val row = buildTrackRowView(idx + 1, track) {
                player.playQueue(tracks, idx)
                openNowPlaying()
            }
            container.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(6) })
        }
    }

    private fun buildTrackRowView(number: Int, track: TvTrack, onClick: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(16), dp(10))
            isFocusable = true
            isClickable = true
            background = roundRect(Color.argb(110, 22, 24, 34), dp(12).toFloat())
            setOnClickListener { onClick() }
            setOnFocusChangeListener { v, focused ->
                v.background = roundRect(
                    if (focused) Color.argb(230, 48, 22, 34) else Color.argb(110, 22, 24, 34),
                    dp(12).toFloat(),
                    strokeColor = if (focused) ACCENT_RED else Color.TRANSPARENT,
                    strokePx = if (focused) dp(2) else 0,
                )
                scaleOnFocus(v, focused, 1.02f)
            }
        }
        val numTv = makeText(number.toString().padStart(2, '0'), 14f, Color.argb(150, 200, 205, 220), bold = true).apply {
            gravity = Gravity.CENTER
        }
        row.addView(numTv, LinearLayout.LayoutParams(dp(34), WRAP))

        val cover = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        TvImageLoader.load(track.coverUrl, cover, sizePx = 110, cornerRadiusPx = 12f)
        row.addView(cover, LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(14) })

        val meta = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        meta.addView(makeText(track.title, 15f, Color.WHITE, bold = true, singleLine = true))
        meta.addView(
            makeText(
                if (track.album.isNotBlank()) "${track.artist} · ${track.album}" else track.artist,
                12f,
                Color.argb(170, 210, 215, 226),
                singleLine = true,
            ),
        )
        row.addView(meta, LinearLayout.LayoutParams(0, WRAP, 1f))

        row.addView(makeText(formatClock(track.durationMs), 13f, Color.argb(155, 210, 215, 226)))
        return row
    }

    private inner class TvPlaylistCardAdapter(
        private val onClick: (TvPlaylist) -> Unit,
    ) : RecyclerView.Adapter<TvPlaylistCardAdapter.VH>() {

        private var items: List<TvPlaylist> = emptyList()

        fun submit(list: List<TvPlaylist>) {
            items = list
            notifyDataSetChanged()
        }

        inner class VH(
            val root: LinearLayout,
            val cover: ImageView,
            val title: TextView,
            val sub: TextView,
        ) : RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(10))
                isFocusable = true
                isClickable = true
                background = roundRect(Color.argb(135, 22, 24, 34), dp(14).toFloat())
                layoutParams = RecyclerView.LayoutParams(dp(166), dp(204)).apply {
                    rightMargin = dp(14)
                }
                setOnFocusChangeListener { v, focused ->
                    v.background = roundRect(
                        if (focused) Color.argb(235, 48, 22, 34) else Color.argb(135, 22, 24, 34),
                        dp(14).toFloat(),
                        strokeColor = if (focused) ACCENT_RED else Color.TRANSPARENT,
                        strokePx = if (focused) dp(2) else 0,
                    )
                    scaleOnFocus(v, focused, 1.06f)
                }
            }
            val cover = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            card.addView(cover, LinearLayout.LayoutParams(dp(146), dp(136)))
            val title = makeText("", 13f, Color.WHITE, bold = true, singleLine = true).apply {
                setPadding(dp(2), dp(8), dp(2), 0)
            }
            val sub = makeText("", 11f, Color.argb(165, 210, 215, 226), singleLine = true).apply {
                setPadding(dp(2), dp(2), dp(2), 0)
            }
            card.addView(title)
            card.addView(sub)
            return VH(card, cover, title, sub)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.title.text = item.title
            holder.sub.text = item.subtitle
            TvImageLoader.load(item.coverUrl, holder.cover, sizePx = 240, cornerRadiusPx = 18f)
            holder.root.setOnClickListener { onClick(item) }
        }
    }

    private inner class TvTrackListAdapter(
        private val onPick: (List<TvTrack>, Int) -> Unit,
    ) : RecyclerView.Adapter<TvTrackListAdapter.VH>() {

        private var items: List<TvTrack> = emptyList()

        fun submit(list: List<TvTrack>) {
            items = list
            notifyDataSetChanged()
        }

        inner class VH(
            val root: LinearLayout,
            val num: TextView,
            val cover: ImageView,
            val title: TextView,
            val sub: TextView,
            val dur: TextView,
        ) : RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(16), dp(10))
                isFocusable = true
                isClickable = true
                background = roundRect(Color.argb(115, 22, 24, 34), dp(12).toFloat())
                layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(6) }
                setOnFocusChangeListener { v, focused ->
                    v.background = roundRect(
                        if (focused) Color.argb(235, 48, 22, 34) else Color.argb(115, 22, 24, 34),
                        dp(12).toFloat(),
                        strokeColor = if (focused) ACCENT_RED else Color.TRANSPARENT,
                        strokePx = if (focused) dp(2) else 0,
                    )
                    scaleOnFocus(v, focused, 1.02f)
                }
            }
            val num = makeText("", 14f, Color.argb(150, 200, 205, 220), bold = true).apply { gravity = Gravity.CENTER }
            row.addView(num, LinearLayout.LayoutParams(dp(34), WRAP))
            val cover = ImageView(parent.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            row.addView(cover, LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(14) })
            val meta = LinearLayout(parent.context).apply { orientation = LinearLayout.VERTICAL }
            val title = makeText("", 15f, Color.WHITE, bold = true, singleLine = true)
            val sub = makeText("", 12f, Color.argb(170, 210, 215, 226), singleLine = true)
            meta.addView(title)
            meta.addView(sub)
            row.addView(meta, LinearLayout.LayoutParams(0, WRAP, 1f))
            val dur = makeText("", 13f, Color.argb(155, 210, 215, 226))
            row.addView(dur)
            return VH(row, num, cover, title, sub, dur)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val t = items[position]
            holder.num.text = (position + 1).toString().padStart(2, '0')
            holder.title.text = t.title
            holder.sub.text = if (t.album.isNotBlank()) "${t.artist} · ${t.album}" else t.artist
            holder.dur.text = formatClock(t.durationMs)
            TvImageLoader.load(t.coverUrl, holder.cover, sizePx = 110, cornerRadiusPx = 12f)
            holder.root.setOnClickListener { onPick(items, position) }
        }
    }

    private inner class TvLyricsAdapter : RecyclerView.Adapter<TvLyricsAdapter.VH>() {
        private var lines: List<TvLyricLine> = emptyList()
        private var activeIdx: Int = -1

        fun submit(newLines: List<TvLyricLine>) {
            lines = if (newLines.isEmpty()) listOf(TvLyricLine(0L, "纯音乐或暂无同步歌词", "")) else newLines
            activeIdx = 0
            notifyDataSetChanged()
        }

        fun setActiveIndex(idx: Int) {
            val old = activeIdx
            activeIdx = idx
            if (old in lines.indices) notifyItemChanged(old)
            if (idx in lines.indices) notifyItemChanged(idx)
        }

        inner class VH(val box: LinearLayout, val main: TextView, val trans: TextView) : RecyclerView.ViewHolder(box)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val box = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(12), dp(8), dp(12))
                layoutParams = RecyclerView.LayoutParams(MATCH, WRAP)
            }
            val main = TextView(parent.context)
            val trans = TextView(parent.context).apply { setPadding(0, dp(4), 0, 0) }
            box.addView(main)
            box.addView(trans)
            return VH(box, main, trans)
        }

        override fun getItemCount(): Int = lines.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = lines[position]
            val active = position == activeIdx
            holder.main.text = item.text
            holder.main.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (active) 25f else 18f)
            holder.main.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            holder.main.setTextColor(if (active) Color.WHITE else Color.argb(115, 225, 228, 238))

            if (item.translation.isNotBlank()) {
                holder.trans.visibility = View.VISIBLE
                holder.trans.text = item.translation
                holder.trans.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (active) 16f else 13f)
                holder.trans.setTextColor(if (active) Color.argb(215, 255, 190, 200) else Color.argb(85, 210, 214, 224))
            } else {
                holder.trans.visibility = View.GONE
            }
        }
    }

    // ---- Small UI Helpers ----

    private fun makePageHeader(title: String, subtitle: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(16))
            addView(makeText(title, 26f, Color.WHITE, bold = true))
            addView(makeText(subtitle, 13f, Color.argb(170, 215, 220, 232)).apply { setPadding(0, dp(4), 0, 0) })
        }
    }

    private fun makeSectionLabel(text: String): TextView =
        makeText(text, 16f, Color.argb(235, 240, 242, 250), bold = true).apply {
            setPadding(dp(4), dp(8), 0, dp(8))
        }

    private fun makePillButton(label: String, accent: Boolean, onClick: () -> Unit): TextView {
        val baseBg = if (accent) ACCENT_RED else Color.argb(160, 34, 36, 48)
        return TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(10), dp(18), dp(10))
            isFocusable = true
            isClickable = true
            background = roundRect(baseBg, dp(22).toFloat())
            setOnClickListener { onClick() }
            setOnFocusChangeListener { v, focused ->
                v.background = roundRect(
                    if (focused) ACCENT_RED else baseBg,
                    dp(22).toFloat(),
                    strokeColor = if (focused) Color.WHITE else Color.TRANSPARENT,
                    strokePx = if (focused) dp(2) else 0,
                )
                scaleOnFocus(v, focused, 1.07f)
            }
        }
    }

    private fun makeText(
        text: String,
        sp: Float,
        color: Int,
        bold: Boolean = false,
        singleLine: Boolean = false,
    ): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        if (bold) setTypeface(null, Typeface.BOLD)
        if (singleLine) {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
    }

    private fun roundRect(
        fillColor: Int,
        radiusPx: Float,
        strokeColor: Int = Color.TRANSPARENT,
        strokePx: Int = 0,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
        if (strokePx > 0) setStroke(strokePx, strokeColor)
    }

    private fun scaleOnFocus(v: View, focused: Boolean, factor: Float) {
        val target = if (focused) factor else 1f
        v.animate().scaleX(target).scaleY(target).setDuration(130L).start()
    }

    private fun formatClock(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        return "%d:%02d".format(sec / 60L, sec % 60L)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private val ACCENT_RED = Color.rgb(250, 45, 72)
    }
}

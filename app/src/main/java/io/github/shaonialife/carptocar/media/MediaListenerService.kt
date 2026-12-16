package io.github.shaonialife.carptocar.media

import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import io.github.shaonialife.carptocar.carplay.SessionController
import io.github.shaonialife.carptocar.carplay.iap2.ArtworkProtocolOption
import io.github.shaonialife.carptocar.media.lyric.PlayerLyricIdentity
import io.github.shaonialife.carptocar.media.lyric.PlayerLyricNotification
import io.github.shaonialife.carptocar.media.lyric.PlayerLyricState

/**
 * 通知监听服务：借通知使用权枚举系统活跃媒体会话，向应用提供「正在播放」状态
 * （歌名/歌手/播放中）。音乐卡片（仪表盘）据此渲染与控制。
 *
 * **为什么必须有通知使用权**：`MediaSessionManager.getActiveSessions()` 在未授权时
 * 仍会返回会话（所以播放状态拿得到），但 `metadata` 恒为 null——表现为「播放状态在变、
 * 歌名歌手却始终为空」。这个组合最容易误判成解析 bug，实际是权限没给（2026-10-18 实测）。
 *
 * 授权路径：系统设置「通知使用权」，或 Shizuku（shell）执行
 * `cmd notification allow_listener <本组件>`（见 [NotificationAccess]）。
 */
class MediaListenerService : NotificationListenerService() {
    companion object {
        fun componentName(context: android.content.Context): ComponentName = ComponentName(context, MediaListenerService::class.java)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        // 已连上即代表系统认可本应用的通知使用权（此时 metadata 才会可读）。
        // 两个状态都置位：NotificationAccess 供「是否要再试授权」判断，
        // MediaSessionsState 供 UI 文案区分「没在播放」与「读不到信息」。
        NotificationAccess.markGranted()
        NotificationAccess.markConnected()
        MediaSessionsState.accessGranted = true
        try {
            manager.addOnActiveSessionsChangedListener(
                sessionListener,
                componentName(this),
            )
            MediaSessionsState.resyncHook = { mainHandler.post { refresh() } }
            update(activeSessions())
            // 重绑（disallow/allow 自愈、系统重连）会再走一遍 onListenerConnected：
            // 先摘掉上一条轮询，否则 1Hz 刷新会按重连次数叠加，永不退出。
            mainHandler.removeCallbacks(periodicRefresh)
            mainHandler.post(periodicRefresh)
        } catch (_: SecurityException) {
            // 通知使用权被撤销：静默（授权后系统会重新绑定本服务）
            MediaSessionsState.accessGranted = false
            NotificationAccess.markDisconnected()
            MediaSessionsState.activeController = null
            MediaSessionsState.publish(null)
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        MediaSessionsState.accessGranted = false
        NotificationAccess.markDisconnected()
        MediaSessionsState.activeController = null
        // 必须清空：否则卡片会保留断开前的歌名/播放状态，出现「正在播放 + 未在播放」
        // 甚至「正在播放 + 无法读取播放信息」的自相矛盾显示（2026-10-19 实测：
        // 重装后监听器未被系统绑定，卡片长时间停在旧状态）。
        MediaSessionsState.publish(null)
        // 注销回调再清集合：只 clear() 会让 MediaController 侧的回调一直挂着（重绑后叠加）。
        lyricState.clear()
        unregisterAll()
    }

    /**
     * 播放器通知更新：从通知里取逐行歌词。
     *
     * 这条回调每条通知都会来（微信、天气、下载进度…），所以第一件事是快速否掉：
     * 包名不是当前正在播的那个就直接返回，一次字符串比较的开销。
     *
     * 判定与取词全部在 [io.github.shaonialife.carptocar.media.lyric.PlayerLyricNotification]
     * 里，这里只负责「用当前曲目作为基准」和「把结果发出去」。
     */
    override fun onNotificationPosted(sbn: android.service.notification.StatusBarNotification?) {
        val posted = sbn ?: return
        if (posted.packageName == packageName) return
        val np = MediaSessionsState.nowPlaying ?: return
        // 不是当前在播的那个 App 发的通知：与本曲无关（可能是上一个播放器残留的通知）。
        if (np.pkg != null && np.pkg != posted.packageName) return
        val value =
            PlayerLyricNotification.read(
                packageName = posted.packageName,
                notification = posted.notification,
                targetToken = MediaSessionsState.activeController?.sessionToken,
                targetTitle = np.title,
                targetArtist = np.artist,
            ) ?: return
        val accepted =
            lyricState.accept(
                packageName = posted.packageName,
                notificationKey = posted.key,
                // postTime 是墙钟，与 select() 的时间基准一致；到达时刻另用单调钟。
                postedAtMs = posted.postTime,
                receivedAtMs = android.os.SystemClock.elapsedRealtime(),
                text = value.text,
                live = value.live,
                titleHint = value.titleHint,
            )
        if (accepted) publishCurrentLyric()
    }

    /** 通知被撤销：只清掉属于该通知的那一份，别的通知的歌词不受影响。 */
    override fun onNotificationRemoved(sbn: android.service.notification.StatusBarNotification?) {
        val removed = sbn ?: return
        if (lyricState.remove(removed.key, removed.postTime)) publishCurrentLyric()
    }

    /**
     * 把「此刻该显示哪句歌词」发出去。
     *
     * 取 [PlayerLyricState.current] 而不是直接取最后一条：实时句停更超过窗口会作废，
     * 此时应回落到整份全文，而不是继续挂着那句已经过时的词。
     */
    private fun publishCurrentLyric() {
        val np = MediaSessionsState.nowPlaying
        val current = lyricState.current(android.os.SystemClock.elapsedRealtime(), np?.playing == true)
        MediaSessionsState.publishLyric(
            current?.let {
                MediaSessionsState.Lyric(
                    text = it.text,
                    live = it.live,
                    pkg = np?.pkg,
                    atMs = android.os.SystemClock.elapsedRealtime(),
                )
            },
        )
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(periodicRefresh)
        NotificationAccess.markDisconnected()
        MediaSessionsState.accessGranted = false
        MediaSessionsState.activeController = null
        runCatching { manager.removeOnActiveSessionsChangedListener(sessionListener) }
        unregisterAll()
        // 静态钩子/线程池都在 object 与实例之间互相持有：不复位就会把已销毁的服务、
        // Handler 和封面位图一直留在内存里（每次重绑新增一个 media-art 线程）。
        if (MediaSessionsState.resyncHook != null) MediaSessionsState.resyncHook = null
        runCatching { artExecutor.shutdownNow() }
        cachedArt = null
        lyricState.clear()
        MediaSessionsState.publish(null)
        super.onDestroy()
    }

    private val manager by lazy {
        getSystemService(android.content.Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    }

    /**
     * 活跃媒体会话（**已剔除本应用自己**）。
     *
     * 2026-11-17 起前台服务会维持一条保活 MediaSession（防系统冻结，见
     * `CarPlayService.syncKeepAliveSession`）。它同样出现在活跃会话列表里，而
     * [refresh] 取的是「第一条 STATE_PLAYING」——不过滤的话车机上的歌名会被
     * 我们自己的「车机音频直通」顶掉。保活是保活，不能污染播放信息。
     */
    private fun activeSessions(): List<android.media.session.MediaController> =
        manager.getActiveSessions(componentName(this)).filterNot { it.packageName == packageName }

    private val sessionListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            update(controllers ?: emptyList())
        }

    /** 已注册播放回调的会话（避免重复注册）：token → 回调，断开时按句柄注销。 */
    private val watched = HashMap<android.media.session.MediaSession.Token, MediaController.Callback>()

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * 通知歌词状态机（`media/lyric`）。
     *
     * 只在**本服务实例**内保留：歌词与当前曲目强绑定，服务重绑后必须从零开始，
     * 否则重连会把上一次会话的歌词当成新曲的。
     */
    private val lyricState =
        io.github.shaonialife.carptocar.media.lyric
            .PlayerLyricState()

    /** 兜底轮询：部分播放器不触发回调/回调丢失时保证卡片信息更新。 */
    private val periodicRefresh =
        object : Runnable {
            override fun run() {
                refresh()
                mainHandler.postDelayed(this, 1_000)
            }
        }

    /** 上次封面提取键（会话+歌名+封面 uri）——getBitmap 每次反序列化，1s 轮询不能重复做。 */
    private var lastArtKey: String? = null

    /** 封面位图缓存（键不变时复用同一实例，保证 NowPlaying 的 equals 判稳）。 */
    private var cachedArt: android.graphics.Bitmap? = null

    /** 上次「键匹配但封面为空」的时刻：切歌瞬间 metadata 常不完整（歌名先到、
     *  封面字段滞后），空结果只保持 2 秒，之后重试直到封面就绪。 */
    private var artEmptyAt = 0L

    /** 黏性选台：记住上次选中的控制器，列表重排时不轻易切走。 */
    private var preferredControllerToken: android.media.session.MediaSession.Token? = null

    /** 封面 uri 解码专用单线程（串行；主线程不能做 IO/解码）。 */
    private val artExecutor =
        java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "media-art").apply { isDaemon = true }
        }

    private fun update(controllers: List<android.media.session.MediaController>) {
        controllers.forEach { controller ->
            val token = controller.sessionToken
            if (watched[token] == null) {
                val callback =
                    object : android.media.session.MediaController.Callback() {
                        override fun onPlaybackStateChanged(state: PlaybackState?) {
                            refresh()
                        }

                        override fun onMetadataChanged(metadata: MediaMetadata?) {
                            refresh()
                        }
                    }
                // 回调必须留句柄：`watched.clear()` 只是把集合清了，MediaController 那边
                // 仍然挂着回调 —— 监听器重绑（NotificationAccess 的 disallow/allow 自愈）
                // 后会给同一批会话再注册一个，之后每次播放状态变化触发 N 次 refresh()，
                // 且旧回调强引用旧 Service 实例与封面位图。
                watched[token] = callback
                runCatching {
                    controller.registerCallback(callback, mainHandler)
                }.onFailure { watched.remove(token) }
            }
        }
        refresh()
    }

    /** 注销所有播放回调（断开/销毁时）。 */
    private fun unregisterAll() {
        watched.forEach { (token, callback) ->
            runCatching {
                manager
                    .getActiveSessions(componentName(this))
                    .firstOrNull { it.sessionToken == token }
                    ?.unregisterCallback(callback)
            }
        }
        watched.clear()
    }

    /** 从活跃会话提取正在播放态：优先 PLAYING 的会话，否则保留第一个有元数据的。 */
    private fun refresh() {
        if (!NotificationAccess.isConnected || !NotificationAccess.isGranted(this)) return
        val controllers =
            try {
                activeSessions()
            } catch (_: SecurityException) {
                NotificationAccess.markDisconnected()
                MediaSessionsState.accessGranted = false
                MediaSessionsState.activeController = null
                MediaSessionsState.publish(null)
                return
            }
        // 黏性选台：优先保持上次正在播放的会话，避免播放器列表重排时被另一条
        // 保活/缓存会话顶掉；其次才是首个 PLAYING / 上次选中的暂停会话 / 首个有元数据。
        val previous = preferredControllerToken
        val previousController = controllers.firstOrNull { it.sessionToken == previous }
        val picked =
            when {
                previousController?.playbackState?.state == PlaybackState.STATE_PLAYING -> previousController
                else ->
                    controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
                        ?: previousController
                        ?: controllers.firstOrNull { it.metadata != null }
            }
        preferredControllerToken = picked?.sessionToken
        // 保存活跃会话控制器：供车机媒体键直投（transportControls）使用，
        // 不依赖 AudioManager 焦点路由（避免被 CarPToCarL 自身 AudioTrack 抢占）。
        MediaSessionsState.activeController = picked
        val now =
            picked?.let { controller ->
                val meta = controller.metadata
                val state = controller.playbackState
                val playing = state?.state == PlaybackState.STATE_PLAYING
                val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
                MediaSessionsState.NowPlaying(
                    title = title,
                    artist =
                        meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
                    playing = playing,
                    art = artFor(controller, meta, title),
                    pkg = controller.packageName,
                    positionMs = state?.position ?: 0L,
                    playbackSpeed = if (playing) (state?.playbackSpeed ?: 1f) else 0f,
                    durationMs = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L,
                    anchoredAtMs = android.os.SystemClock.elapsedRealtime(),
                    album = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM),
                    trackNumber =
                        meta?.getLong(MediaMetadata.METADATA_KEY_TRACK_NUMBER)?.takeIf { it > 0 }?.toInt(),
                    trackCount =
                        meta?.getLong(MediaMetadata.METADATA_KEY_NUM_TRACKS)?.takeIf { it > 0 }?.toInt(),
                    discNumber =
                        meta?.getLong(MediaMetadata.METADATA_KEY_DISC_NUMBER)?.takeIf { it > 0 }?.toInt(),
                    genre = meta?.getString(MediaMetadata.METADATA_KEY_GENRE),
                    composer = meta?.getString(MediaMetadata.METADATA_KEY_COMPOSER),
                )
            }
        MediaSessionsState.publish(now)
        syncLyricTrack(picked, now)
        publishCurrentLyric()
    }

    /**
     * 曲目变化时重置歌词状态机。
     *
     * 换曲必须立刻作废旧歌词：播放器的通知更新有延迟，新曲的通知往往还没到，
     * 不作废就会把上一首的最后一句挂到新歌上。
     */
    private fun syncLyricTrack(
        controller: android.media.session.MediaController?,
        np: MediaSessionsState.NowPlaying?,
    ) {
        val identity =
            if (controller == null || np == null) {
                null
            } else {
                PlayerLyricIdentity(
                    packageName = controller.packageName,
                    mediaId = controller.metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID),
                    title = np.title.orEmpty(),
                    artist = np.artist.orEmpty(),
                    album = np.album.orEmpty(),
                )
            }
        // 返回 true = 换曲（含从「无」到「有」）。内部状态已清，外部那份由
        // publishCurrentLyric() 统一发空，不在这里重复通知一次。
        lyricState.select(identity, System.currentTimeMillis())
    }

    /**
     * 封面提取（带缓存）：仅「会话+歌名+封面 uri」变化时重新提取——位图键直接从
     * metadata 取；uri 型封面（content:// 等）经后台线程解码，完成前先给无封面态。
     */
    private fun artFor(
        controller: android.media.session.MediaController,
        meta: MediaMetadata?,
        title: String?,
    ): android.graphics.Bitmap? {
        val artUri =
            meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_ART_URI)
        val key = "${controller.sessionToken}/$title/$artUri"
        val now = android.os.SystemClock.elapsedRealtime()
        if (key == lastArtKey) {
            if (cachedArt != null) return cachedArt
            // 键没变但封面为空：2 秒内不重试（getBitmap 有成本），超后重提取——
            // app 在切歌后补封面（bitmap 键从无到有）靠这条路兜住
            if (now - artEmptyAt < ArtworkDownloader.FAILURE_COOLDOWN_MILLIS) return null
        }
        lastArtKey = key
        cachedArt = null
        val direct =
            meta
                ?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        if (direct != null) {
            cachedArt = scaleArt(direct)
            return cachedArt
        }
        artEmptyAt = now
        if (artUri != null) {
            // 解码在专用线程；就绪后不主动 refresh——periodicRefresh 下一轮（≤1s）拉取
            artExecutor.execute {
                val bytes = loadArtBytes(artUri)
                if (bytes == null && key == lastArtKey) {
                    artEmptyAt = android.os.SystemClock.elapsedRealtime()
                }
                val bmp = bytes?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
                if (bmp != null && key == lastArtKey) {
                    cachedArt = scaleArt(bmp)
                }
            }
        }
        return null
    }

    /**
     * 找一条真正能上网的网络（通常是蜂窝）。
     *
     * 车机 AP 自己声明了「无公网」（`WifiCarPlayConnector` 会 remove INTERNET），
     * 所以 http(s) 封面绝不能走默认网络——`URL.openStream()` 在投屏时必失败。
     */
    private fun validatedNetwork(): android.net.Network? {
        val manager =
            getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
                as? android.net.ConnectivityManager ?: return null
        return runCatching {
            manager.allNetworks.firstOrNull { network ->
                manager.getNetworkCapabilities(network)?.let { caps ->
                    caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                } == true
            }
        }.getOrNull()
    }

    /** 封面字节：http(s) 走 validated 网络 + 5s 超时，其它 scheme 走 ContentResolver。 */
    private fun loadArtBytes(artUri: String): ByteArray? {
        if (!artUri.startsWith("http", ignoreCase = true)) {
            return ArtworkDownloader.read(artUri) { source ->
                contentResolver.openInputStream(android.net.Uri.parse(source))
            }
        }
        val network = validatedNetwork() ?: return null
        return ArtworkDownloader.read(artUri) { source ->
            val connection =
                network.openConnection(java.net.URL(source)) as java.net.HttpURLConnection
            connection.connectTimeout = ArtworkDownloader.TIMEOUT_MILLIS
            connection.readTimeout = ArtworkDownloader.TIMEOUT_MILLIS
            connection.inputStream
        }
    }

    /** 封面缩到 ≤512px（卡片显示 ~120dp，控制内存）；v2 下先做中心正方形裁剪。 */
    private fun scaleArt(input: android.graphics.Bitmap): android.graphics.Bitmap {
        val src =
            if (ArtworkProtocolOption.enabled &&
                input.config == android.graphics.Bitmap.Config.HARDWARE
            ) {
                input.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
            } else {
                input
            }
        val source =
            if (ArtworkProtocolOption.enabled) {
                val side = minOf(src.width, src.height)
                if (src.width == side && src.height == side) {
                    src
                } else {
                    android.graphics.Bitmap.createBitmap(
                        src,
                        (src.width - side) / 2,
                        (src.height - side) / 2,
                        side,
                        side,
                    )
                }
            } else {
                src
            }
        val maxSide = maxOf(source.width, source.height)
        if (maxSide <= 512) return source
        val sample =
            generateSequence(1) { it * 2 }.first { maxSide / it <= 512 }
        return android.graphics.Bitmap
            .createScaledBitmap(source, source.width / sample, source.height / sample, true)
    }
}

/** 全局「正在播放」状态（本进程内共享；界面与仪表「正在播放」展示的数据源）。 */
object MediaSessionsState {
    data class NowPlaying(
        val title: String?,
        val artist: String?,
        val playing: Boolean,
        val art: android.graphics.Bitmap? = null,
        /** 媒体会话所属应用（点击封面拉回正在播放的应用）。 */
        val pkg: String? = null,
        /** 采样时刻的播放位置（ms）。 */
        val positionMs: Long = 0L,
        /** 播放速度（暂停时 0——不外推）。 */
        val playbackSpeed: Float = 1f,
        val durationMs: Long = 0L,
        /** 位置采样的 SystemClock.elapsedRealtime 锚点。 */
        val anchoredAtMs: Long = 0L,
        /**
         * 车机 `0x5000` 可能点名订阅的组 0 字段：专辑、曲目号/总数、碟号、流派、作曲者。
         *
         * 此前 `0x5001` 把专辑直接写成 null、其余字段压根不存在——车机订阅了却一条
         * 不给，很容易判定「数据不完整」而整张卡片不重绘。这里如实抓，由编码层
         * 按订阅掩码决定发不发。
         */
        val album: String? = null,
        val trackNumber: Int? = null,
        val trackCount: Int? = null,
        val discNumber: Int? = null,
        val genre: String? = null,
        val composer: String? = null,
    ) {
        /** 渲染时刻的推算播放位置（播放中按速度外推，钳制在时长内）。 */
        fun displayPositionAt(elapsedRealtimeMs: Long): Long {
            if (durationMs <= 0) return 0
            val base =
                if (playing && anchoredAtMs > 0) {
                    positionMs + ((elapsedRealtimeMs - anchoredAtMs) * playbackSpeed).toLong()
                } else {
                    positionMs
                }
            return base.coerceIn(0, durationMs)
        }
    }

    @Volatile
    var nowPlaying: NowPlaying? = null
        private set

    /**
     * 播放器通知里取到的歌词（通知使用权那条路，见 `media/lyric`）。
     *
     * 与 [nowPlaying] 分开：歌词是**逐行变化**的高频数据，混进 NowPlaying 会让每次
     * 换行都触发整张卡片重绘，也会把 CarPlay 的 `0x5001` 去重键打乱。
     *
     * 目前只有 AA 侧消费（`AapNowPlaying` 用它顶掉 metadata 的 song 字段）。
     */
    data class Lyric(
        val text: String,
        /** true = 当前这一行；false = 整份歌词全文（部分播放器只推全文）。 */
        val live: Boolean,
        /** 歌词来源包名（QQ 音乐 / 网易云 …），null = 来源未知。 */
        val pkg: String?,
        /** 采样时刻（`SystemClock.elapsedRealtime()`），供上层判新鲜度。 */
        val atMs: Long,
    )

    @Volatile
    var lyric: Lyric? = null
        private set

    /**
     * 当前活跃音乐会话的控制器（refresh 时由服务更新）。
     *
     * 用于「车机媒体键 → 手机音乐 App」的直投：`AudioManager.dispatchMediaKeyEvent`
     * 依赖系统焦点路由（可能被 CarPToCarL 自身 AudioTrack 或其它会话干扰），直投
     * transportControls 则**不依赖焦点**、精确命中当前正在播的 App。
     */
    @Volatile
    var activeController: android.media.session.MediaController? = null
        internal set

    /**
     * 向当前活跃音乐会话直投一次媒体控制（pause/play/next/prev/seek）。
     * 返回 true = 已投递到某个活跃会话的 transportControls。
     *
     * 这是「媒体控制中转」的落点：车机媒体键 → 这里 → 手机音乐 App 真正暂停/切歌，
     * 不经过系统焦点路由，避开 CarPToCarL 自身 AudioTrack 抢占焦点导致的误投。
     */
    fun dispatchTransport(action: Int): Boolean {
        val controller = activeController ?: return false
        val controls = controller.transportControls ?: return false
        return runCatching {
            when (action) {
                // 切换键：按当前播放状态决定暂停还是播放
                ACTION_PLAY_PAUSE -> {
                    val playing =
                        controller.playbackState?.state == PlaybackState.STATE_PLAYING
                    if (playing) controls.pause() else controls.play()
                }
                ACTION_PLAY -> controls.play()
                ACTION_PAUSE -> controls.pause()
                ACTION_NEXT -> controls.skipToNext()
                ACTION_PREV -> controls.skipToPrevious()
                ACTION_SEEK_FORWARD -> controls.fastForward()
                ACTION_SEEK_BACK -> controls.rewind()
                else -> return false
            }
            true
        }.getOrDefault(false)
    }

    /** 供 SessionController 把 Android 键码映射成这里能处理的动作。 */
    fun transportActionFor(keyCode: Int): Int =
        when (keyCode) {
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> ACTION_PLAY_PAUSE
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> ACTION_PLAY
            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> ACTION_PAUSE
            android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> ACTION_NEXT
            android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> ACTION_PREV
            android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> ACTION_SEEK_FORWARD
            android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> ACTION_SEEK_BACK
            else -> ACTION_NONE
        }

    private const val ACTION_NONE = -1
    private const val ACTION_PLAY_PAUSE = 1
    private const val ACTION_PLAY = 2
    private const val ACTION_PAUSE = 3
    private const val ACTION_NEXT = 4
    private const val ACTION_PREV = 5
    private const val ACTION_SEEK_FORWARD = 6
    private const val ACTION_SEEK_BACK = 7

    /**
     * 通知使用权是否已授予。
     *
     * **未授权时 `metadata` 恒为 null**（会话本身仍可见、播放状态照常变化），
     * 卡片必须据此区分「真的没在播放」与「有播放但读不到信息」，
     * 否则文案会误导成「媒体信息未连接」。
     */
    @Volatile
    var accessGranted: Boolean = false

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun publish(value: NowPlaying?) {
        val old = nowPlaying
        nowPlaying = value
        // 没有活跃会话时必须连带清掉歌词：否则切到别的播放器后，旧歌的歌词会继续
        // 挂在仪表上（歌词更新频率远低于元数据，等它自己过期要 20 秒）。
        if (value == null && lyric != null) publishLyric(null)
        // 位置每秒都在变（1s 兜底轮询）——日志只看内容键，避免刷屏；
        // listeners 仍每次通知（UI 据此刷新进度文本）
        val contentChanged =
            old?.title != value?.title ||
                old?.artist != value?.artist ||
                old?.playing != value?.playing ||
                old?.art !== value?.art
        if (contentChanged) {
            SessionController.appendLog(
                "MEDIA: " + (
                    value?.let { "${it.title ?: "?"} - ${it.artist ?: "?"} playing=${it.playing}" }
                        ?: "无活跃会话"
                ),
            )
        }
        // 内容未变（仅位置锚点随轮询更新）不通知：进度走秒由 UI 侧 mediaTick 每秒自刷新
        // ——此前 anchoredAtMs 恒变导致每秒全量通知监听者，与 mediaTick 形成双路重复渲染
        if (!contentChanged) return
        listeners.forEach { runCatching { it() } }
    }

    /**
     * 发布一条歌词行。
     *
     * 只有**文本或形态**变化才通知监听者：播放器每秒可能重发同一条通知，逐条通知会让
     * AA 侧每秒重建一次 metadata（车机卡片闪烁）。时间戳仍每次都更新，[lyric] 的
     * `atMs` 因此始终代表「最后一次确认这行还在」，新鲜度判断不受影响。
     */
    fun publishLyric(value: Lyric?) {
        val old = lyric
        lyric = value
        if (old?.text == value?.text && old?.live == value?.live) return
        listeners.forEach { runCatching { it() } }
    }

    /** 重同步钩子（服务连接时安装）：UI 乐观更新后调用以拉取真实状态。 */
    @Volatile
    var resyncHook: (() -> Unit)? = null

    fun requestResync() {
        resyncHook?.invoke()
    }
}

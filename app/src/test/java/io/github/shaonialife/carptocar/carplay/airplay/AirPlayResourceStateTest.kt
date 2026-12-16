package io.github.shaonialife.carptocar.carplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 资源归属状态机：`/info.modes` 是初始值、`changeModes` 按转移语义改、回报的是实际归属。
 *
 * 为什么锁这些：旧实现每次 `modesChanged` 都发同一段写死的常量（手机永久持有主屏+主音频），
 * 车机说「我接管」「我还给你」「我借一下」，我们一律回「屏永远是我的」。真车会发这两条——
 * 奥迪 4260 在 2026-11-09 09:38/09:42/09:43 共 7 次 `changeModes` + 1 次 `requestUI`，
 * 且 `/info.modes` 里就写着 `resourceID=1 transferType=1 takeConstraint=100`。
 */
class AirPlayResourceStateTest {
    /** 奥迪 4260 的 /info.modes 原文形态（截取 resources 部分，值取自 11-09 09:38 日志）。 */
    private fun audiModes() =
        mapOf<Any?, Any?>(
            "appStates" to
                listOf(
                    mapOf<Any?, Any?>("appStateID" to 2, "state" to false),
                    mapOf<Any?, Any?>("speechMode" to -1, "appStateID" to 1),
                    mapOf<Any?, Any?>("appStateID" to 3, "state" to false),
                ),
            "resources" to
                listOf(
                    mapOf<Any?, Any?>(
                        "transferPriority" to 100,
                        "takeConstraint" to 100,
                        "resourceID" to 1,
                        "transferType" to 1,
                    ),
                    mapOf<Any?, Any?>(
                        "takeConstraint" to 100,
                        "resourceID" to 2,
                        "transferType" to 1,
                    ),
                ),
        )

    @Test
    fun `车机没给 modes 时保持手机持有，与改动前的常量一致`() {
        val state = AirPlayResourceState()
        state.initialize(null)
        assertTrue("没有 modes 就必须是手机持屏", state.phoneOwnsScreen)
        assertTrue(state.phoneOwnsAudio)
        val body = state.command().toString()
        // 旧常量的形状：主屏/主音频 entity=1 permanentEntity=1，speechMode=-1
        assertTrue(body, body.contains("resourceID=1, entity=1, permanentEntity=1"))
        assertTrue(body, body.contains("resourceID=2, entity=1, permanentEntity=1"))
        assertTrue(body, body.contains("speechMode=-1"))
    }

    @Test
    fun `奥迪 modes 里 transferType=1 表示主屏已被车机接管`() {
        val state = AirPlayResourceState()
        state.initialize(audiModes())
        assertFalse("transferType=1 = 车机接管，此时不该声称手机持屏", state.phoneOwnsScreen)
    }

    @Test
    fun `takeConstraint 允许时要得回主屏，不允许时不能硬抢`() {
        val allowed = AirPlayResourceState()
        allowed.initialize(audiModes()) // takeConstraint=100 在白名单里
        assertTrue(allowed.acquireScreen(fromRequestUi = false) { true })
        assertTrue("takeConstraint=100 允许申请主屏", allowed.phoneOwnsScreen)

        val blocked = AirPlayResourceState()
        blocked.initialize(
            mapOf<Any?, Any?>(
                "resources" to
                    listOf(mapOf<Any?, Any?>("resourceID" to 1, "transferType" to 1, "takeConstraint" to 300)),
            ),
        )
        assertFalse(blocked.acquireScreen(fromRequestUi = false) { throw AssertionError("约束不允许时不该发布") })
        assertFalse("takeConstraint=300 表示暂不允许，不能硬声明持有", blocked.phoneOwnsScreen)
    }

    @Test
    fun `changeModes 的四种转移语义分别生效`() {
        val state = AirPlayResourceState()
        state.initialize(null)
        // 1 接管
        state.applyCarChange(mapOf<Any?, Any?>("resources" to listOf(mapOf<Any?, Any?>("resourceID" to 1, "transferType" to 1))))
        assertFalse("车机接管后主屏不归手机", state.phoneOwnsScreen)
        // 2 归还
        state.applyCarChange(mapOf<Any?, Any?>("resources" to listOf(mapOf<Any?, Any?>("resourceID" to 1, "transferType" to 2))))
        assertTrue("车机归还后主屏归手机", state.phoneOwnsScreen)
        // 3 借用 → 当前归属车机，但永久归属不变
        state.applyCarChange(
            mapOf<Any?, Any?>("resources" to listOf(mapOf<Any?, Any?>("resourceID" to 1, "transferType" to 3, "borrowID" to "b1"))),
        )
        assertFalse("借用期间主屏在车机手里", state.phoneOwnsScreen)
        // 4 结束借用 → 回到永久归属（手机）
        state.applyCarChange(
            mapOf<Any?, Any?>("resources" to listOf(mapOf<Any?, Any?>("resourceID" to 1, "transferType" to 4, "borrowID" to "b1"))),
        )
        assertTrue("借用结束后回到永久归属", state.phoneOwnsScreen)
    }

    @Test
    fun `未知 transferType 不改变任何状态`() {
        val state = AirPlayResourceState()
        state.initialize(null)
        val before = state.command().toString()
        state.applyCarChange(mapOf<Any?, Any?>("resources" to listOf(mapOf<Any?, Any?>("resourceID" to 1, "transferType" to 9))))
        assertEquals("猜错方向比不动更糟", before, state.command().toString())
    }

    @Test
    fun `每轮初始化会清掉上一轮被借走的屏`() {
        val state = AirPlayResourceState()
        state.initialize(null)
        state.applyCarChange(
            mapOf<Any?, Any?>("resources" to listOf(mapOf<Any?, Any?>("resourceID" to 1, "transferType" to 3, "borrowID" to "old"))),
        )
        assertFalse(state.phoneOwnsScreen)
        // 新会话：车机什么都没借，不能带着上一轮的借用状态
        state.initialize(null)
        assertTrue(state.phoneOwnsScreen)
    }

    @Test
    fun `报文形状与旧常量一致，只有取值来自状态`() {
        val state = AirPlayResourceState()
        state.initialize(audiModes())
        val params = state.command()["params"] as Map<*, *>
        assertEquals("resources 顺序必须是主屏在前", listOf(1L, 2L), (params["resources"] as List<*>).map { (it as Map<*, *>)["resourceID"] })
        assertEquals("appStates 顺序沿用旧常量", listOf(2L, 3L, 1L), (params["appStates"] as List<*>).map { (it as Map<*, *>)["appStateID"] })
        val speech = (params["appStates"] as List<*>)[2] as Map<*, *>
        assertEquals(-1L, speech["speechMode"])
    }

    // ---- 本机应用态（AIS Table 23-56 / 23-72）----

    @Test
    fun `本机既不说话也不通话时，报文与改动前逐字节一致`() {
        val state = AirPlayResourceState()
        state.initialize(null)
        val states = (state.command()["params"] as Map<*, *>)["appStates"] as List<*>
        // 一个 entity 都不该被我们顶成 Controller，2 那条也不该多出 speechMode
        assertEquals(listOf(0L, 0L, 0L), states.map { (it as Map<*, *>)["entity"] })
        assertEquals(null, (states[0] as Map<*, *>)["speechMode"])
        assertEquals(null, (states[1] as Map<*, *>)["speechMode"])
        assertEquals(-1L, (states[2] as Map<*, *>)["speechMode"])
    }

    @Test
    fun `收音时报 Speech=Controller 且 speechMode 为 RecognizingSpeech`() {
        val state = AirPlayResourceState()
        state.initialize(null)
        assertTrue(state.setOwnSpeech(AirPlaySpeechMode.RECOGNIZING))
        val speech = appState(state, 1)
        // entity=1 是 Controller（= 手机），2 是 Accessory（= 车机）；这里必须是手机
        assertEquals(1L, speech["entity"])
        assertEquals(2L, speech["speechMode"])
        // 同值重复设置不该再触发一次上报
        assertFalse(state.setOwnSpeech(AirPlaySpeechMode.RECOGNIZING))
    }

    @Test
    fun `说话时报 Speaking，结束后回到 None`() {
        val state = AirPlayResourceState()
        state.initialize(null)
        state.setOwnSpeech(AirPlaySpeechMode.SPEAKING)
        assertEquals(1L, appState(state, 1)["speechMode"])
        state.setOwnSpeech(AirPlaySpeechMode.NONE)
        assertEquals(0L, appState(state, 1)["entity"])
        assertEquals(-1L, appState(state, 1)["speechMode"])
    }

    @Test
    fun `通话中报 PhoneCall=Controller，并补上规范要求的 speechMode`() {
        val state = AirPlayResourceState()
        state.initialize(null)
        assertTrue(state.setOwnPhoneCall(true))
        val call = appState(state, 2)
        assertEquals(1L, call["entity"])
        assertEquals("Table 23-72 要求 PhoneCall 带 speechMode", -1L, call["speechMode"])
        state.setOwnPhoneCall(false)
        assertEquals(0L, appState(state, 2)["entity"])
    }

    @Test
    fun `本机语音态优先于车机自己报的那条`() {
        val state = AirPlayResourceState()
        state.initialize(
            mapOf<Any?, Any?>(
                "appStates" to listOf(mapOf<Any?, Any?>("appStateID" to 1, "speechMode" to 1)),
            ),
        )
        assertEquals("车机在说话时先照抄", 2L, appState(state, 1)["entity"])
        state.setOwnSpeech(AirPlaySpeechMode.RECOGNIZING)
        assertEquals("我们自己收音时以本机为准", 1L, appState(state, 1)["entity"])
        assertEquals(2L, appState(state, 1)["speechMode"])
    }

    @Test
    fun `新一轮初始化会清掉本机上一轮的语音态`() {
        val state = AirPlayResourceState()
        state.initialize(null)
        state.setOwnSpeech(AirPlaySpeechMode.RECOGNIZING)
        state.setOwnPhoneCall(true)
        state.initialize(null)
        assertEquals(AirPlaySpeechMode.NONE, state.ownSpeechMode)
        assertFalse(state.ownPhoneCallActive)
        assertEquals(0L, appState(state, 1)["entity"])
    }

    private fun appState(
        state: AirPlayResourceState,
        id: Int,
    ): Map<*, *> =
        ((state.command()["params"] as Map<*, *>)["appStates"] as List<*>)
            .map { it as Map<*, *> }
            .first { it["appStateID"] == id.toLong() }

    @Test
    fun `claimAll 是回退路径，把两块资源都收回手机`() {
        val state = AirPlayResourceState()
        state.initialize(audiModes())
        assertFalse(state.phoneOwnsScreen)
        state.claimAll()
        assertTrue(state.phoneOwnsScreen)
        assertTrue(state.phoneOwnsAudio)
    }

    // ---- 手机侧申请与车机借用（宝马 iD8 实车：静音键、倒车 PDC、导航借原车收音机）----

    private fun resource(
        id: Int,
        transferType: Int,
        vararg extra: Pair<String, Any>,
    ) = mapOf<Any?, Any?>("resources" to listOf(mapOf<Any?, Any?>("resourceID" to id, "transferType" to transferType, *extra)))

    private val muteBorrow = resource(2, 3, "transferPriority" to 500, "unborrowConstraint" to 500)

    @Test
    fun `车机静音借走主音频时暂停音乐、导航借不回来，解除静音后恢复`() {
        val state = AirPlayResourceState()
        val intent = CarPlayAudioIntent()
        state.initialize(null)
        intent.setPlayback(media = true, navigation = false)

        val muted = state.applyCarChange(muteBorrow)
        assertEquals(AirPlayResourceState.CarAudioTransfer.BORROWED_CONSTRAINED, muted)
        assertFalse(state.phoneOwnsAudio)
        assertEquals(CarPlayAudioIntent.MediaCommand.PAUSE, intent.onCarAudioTransfer(muted!!))
        assertFalse(intent.media)
        // 重复的借用通知不能抹掉「由静音暂停」的记忆
        assertEquals(CarPlayAudioIntent.MediaCommand.NONE, intent.onCarAudioTransfer(state.applyCarChange(muteBorrow)!!))

        // 导航播报（后台优先级）冲不破 unborrowConstraint=500
        assertFalse(state.acquireAudio(AirPlayResourceState.PRIORITY_BACKGROUND, temporary = true) { throw AssertionError("不该发布") })

        // 匿名借用按栈归还：两层都还完主音频才回到手机
        assertEquals(null, state.applyCarChange(resource(2, 4)))
        val unmuted = state.applyCarChange(resource(2, 4))
        assertEquals(AirPlayResourceState.CarAudioTransfer.UNBORROWED_TO_PHONE, unmuted)
        assertTrue(state.phoneOwnsAudio)
        assertEquals(CarPlayAudioIntent.MediaCommand.RESUME, intent.onCarAudioTransfer(unmuted!!))
        assertTrue(intent.media)
    }

    @Test
    fun `静音前没在播时，车机借用与归还都不会误启动音乐`() {
        val state = AirPlayResourceState()
        val intent = CarPlayAudioIntent()
        state.initialize(null)
        assertEquals(CarPlayAudioIntent.MediaCommand.NONE, intent.onCarAudioTransfer(state.applyCarChange(muteBorrow)!!))
        assertEquals(CarPlayAudioIntent.MediaCommand.NONE, intent.onCarAudioTransfer(state.applyCarChange(resource(2, 4))!!))
    }

    @Test
    fun `车机永久接管后在播的音乐，主音频归还手机时恢复`() {
        // 2026-12-01：用户反馈「打完电话音频不恢复」。通话时车机把主音频整个接管
        // （transferType=1），结束后直接把永久归属还给手机（transferType=2），
        // 旧实现只认 transferType=4，于是这一次归还**没有任何事件**，
        // 播放意图停在 media=false、PCM 门禁无限期拦着 → 永久静音。
        val state = AirPlayResourceState()
        val intent = CarPlayAudioIntent()
        state.initialize(null)
        intent.setPlayback(media = true, navigation = false)

        val taken = state.applyCarChange(resource(2, 1, "takeConstraint" to 100))
        assertEquals(AirPlayResourceState.CarAudioTransfer.TAKEN_PERMANENTLY, taken)
        assertFalse(state.phoneOwnsAudio)
        assertEquals(CarPlayAudioIntent.MediaCommand.PAUSE, intent.onCarAudioTransfer(taken!!))
        assertFalse(intent.media)

        // 归还：transferType=2
        val returned = state.applyCarChange(resource(2, 2))
        assertEquals(AirPlayResourceState.CarAudioTransfer.UNBORROWED_TO_PHONE, returned)
        assertTrue(state.phoneOwnsAudio)
        assertEquals(CarPlayAudioIntent.MediaCommand.RESUME, intent.onCarAudioTransfer(returned!!))
        assertTrue(intent.media)
    }

    @Test
    fun `主音频本来就在手机手里时，重复的 transferType=2 不算归还事件`() {
        val state = AirPlayResourceState()
        state.initialize(null)
        assertTrue(state.phoneOwnsAudio)
        assertEquals(null, state.applyCarChange(resource(2, 2)))
    }

    @Test
    fun `通话中车机归还主音频不恢复播放，挂断后才由看门狗处理`() {
        val state = AirPlayResourceState()
        val intent = CarPlayAudioIntent()
        state.initialize(null)
        intent.setPlayback(media = true, navigation = false)

        val taken = state.applyCarChange(resource(2, 1))
        assertEquals(CarPlayAudioIntent.MediaCommand.PAUSE, intent.onCarAudioTransfer(taken!!))
        val returned = state.applyCarChange(resource(2, 2))
        assertEquals(
            "通话中归还：不恢复播放、也不重开媒体流",
            CarPlayAudioIntent.MediaCommand.NONE,
            intent.onCarAudioTransfer(returned!!, inCall = true),
        )
        // 挂断后记忆还在，再来一次归还信号即恢复（门禁由通话看门狗统一解）
        assertEquals(CarPlayAudioIntent.MediaCommand.RESUME, intent.onCarAudioTransfer(returned, inCall = false))
        assertTrue(intent.media)
    }

    @Test
    fun `导航临时借原车收音机的主音频，播报结束归还`() {
        val state = AirPlayResourceState()
        state.initialize(resource(2, 1, "takeConstraint" to 500, "borrowConstraint" to 100))
        assertFalse(state.phoneOwnsAudio)
        assertTrue(state.acquireAudio(AirPlayResourceState.PRIORITY_BACKGROUND, temporary = true) { true })
        assertTrue(state.phoneOwnsAudio)
        assertTrue(state.phoneBorrowsAudio)
        val published = mutableListOf<Map<String, Any?>>()
        assertTrue(
            state.releaseAudioBorrow {
                published += it
                true
            },
        )
        assertFalse(state.phoneOwnsAudio)
        val audio = ((published.single()["params"] as Map<*, *>)["resources"] as List<*>)[1] as Map<*, *>
        assertEquals("归还后报文里主音频回到车机", 2L, audio["entity"])
    }

    @Test
    fun `倒车 PDC 高约束借屏期间不私自抢屏，车机 requestUI 才收回`() {
        val state = AirPlayResourceState()
        state.initialize(null)
        state.applyCarChange(resource(1, 3, "transferPriority" to 500, "unborrowConstraint" to 1000))
        assertFalse(state.acquireScreen(fromRequestUi = false) { throw AssertionError("不该发布") })
        assertTrue(state.acquireScreen(fromRequestUi = true) { true })
        assertTrue(state.phoneOwnsScreen)

        // 车机永久接管且禁止抢占时，requestUI 也不能越过 takeConstraint
        state.applyCarChange(resource(1, 1, "takeConstraint" to 1000))
        assertFalse(state.acquireScreen(fromRequestUi = true) { true })
        assertFalse(state.phoneOwnsScreen)
    }

    @Test
    fun `实验开关下借用未结束时 requestUI 也不抢屏，借用结束才恢复`() {
        // 别克 6369：车机借屏放转向影像，我们在 requestUI 后立刻 overrideBorrow 抢回来，
        // 它 100~170ms 内又判回去 —— 每轮都白付一次 SETUP/RECORD。
        val state = AirPlayResourceState()
        state.initialize(null)
        state.applyCarChange(resource(1, 3, "borrowID" to "turn", "unborrowConstraint" to 100))
        // 旧行为：约束 100 允许强抢（这条差异就是实验开关要解决的问题）
        val legacy = AirPlayResourceState()
        legacy.initialize(null)
        legacy.applyCarChange(resource(1, 3, "borrowID" to "turn", "unborrowConstraint" to 100))
        assertTrue(legacy.acquireScreen(fromRequestUi = true) { true })
        // 实验开关：借用未结束先不动，也不发报文
        assertFalse(
            state.acquireScreen(fromRequestUi = true, respectBorrow = true) {
                throw AssertionError("车机还借着屏，不该发 modesChanged")
            },
        )
        assertFalse(state.phoneOwnsScreen)
        // 车机自己结束借用（transferType=4）后，永久归属回手机
        state.applyCarChange(resource(1, 4, "borrowID" to "turn"))
        assertTrue(state.phoneOwnsScreen)
    }

    @Test
    fun `车机归还时清掉未结束的借用，主屏真的回到手机`() {
        val state = AirPlayResourceState()
        state.initialize(null)
        // 车机弹出 POPUP / 倒车影像借屏后只发「归还」，不再补一条「结束借用」
        state.applyCarChange(resource(1, 3, "borrowID" to "uiNotification", "unborrowConstraint" to 500))
        assertFalse(state.phoneOwnsScreen)
        assertTrue(state.screenBorrowedByCar)
        state.applyCarChange(resource(1, 2))
        assertTrue("归还必须让 entity 回到手机，否则 reconcile 会直接 return", state.phoneOwnsScreen)
        assertFalse(state.screenBorrowedByCar)
    }

    @Test
    fun `借用未结束时车机直接接管，借用栈必须随接管清空`() {
        // 实测：借屏（transferType=3，车机不给 borrowID）期间车机直接发 transferType=1 接管，
        // 此后每次 requestUI 都被「尊重借屏」挡住，手机再也不申请取回主屏——车机侧表现是灰屏。
        val state = AirPlayResourceState()
        state.initialize(null)
        state.applyCarChange(resource(1, 3, "transferPriority" to 500, "unborrowConstraint" to 1000))
        state.applyCarChange(resource(1, 1, "takeConstraint" to 500, "borrowConstraint" to 100))
        assertFalse("接管后主屏仍归车机", state.phoneOwnsScreen)
        assertFalse("借用栈必须随接管清空", state.screenBorrowedByCar)
        assertFalse("takeConstraint=500 允许用户级申请取回", state.screenTakeBlocked)
        assertTrue(state.acquireScreen(fromRequestUi = true, respectBorrow = true) { true })
        assertTrue(state.phoneOwnsScreen)
    }

    @Test
    fun `车机永久接管且禁抢时门控挡住自动重试`() {
        val state = AirPlayResourceState()
        state.initialize(resource(1, 1, "takeConstraint" to 1000))
        assertFalse(state.acquireScreen(fromRequestUi = true) { true })
        assertTrue(state.screenTakeBlocked)
    }

    @Test
    fun `实验开关不影响无借用时的正常申请`() {
        val state = AirPlayResourceState()
        state.initialize(resource(1, 1, "takeConstraint" to 500))
        assertTrue(state.acquireScreen(fromRequestUi = false, respectBorrow = true) { true })
        assertTrue(state.phoneOwnsScreen)
    }

    @Test
    fun `申请主屏不会顺带抢走车机持有的主音频`() {
        val state = AirPlayResourceState()
        state.initialize(
            mapOf<Any?, Any?>(
                "resources" to listOf(1, 2).map { mapOf<Any?, Any?>("resourceID" to it, "transferType" to 1, "takeConstraint" to 500) },
            ),
        )
        assertTrue(state.acquireScreen(fromRequestUi = false) { true })
        assertTrue(state.phoneOwnsScreen)
        assertFalse(state.phoneOwnsAudio)
    }

    @Test
    fun `发布期间车机改判时不提交过期申请`() {
        val state = AirPlayResourceState()
        state.initialize(resource(2, 1, "takeConstraint" to 500))
        val acquired =
            state.acquireAudio(AirPlayResourceState.PRIORITY_USER, temporary = false) {
                state.applyCarChange(resource(2, 1, "takeConstraint" to 1000))
                true
            }
        assertFalse(acquired)
        assertFalse(state.phoneOwnsAudio)
    }

    // ---- changeModes.reasonStr 的可读形式 ----
    // 车机只在 reasonStr 里说明「为什么动资源」。日志原来只打 params 的键名，
    // 于是「这次抢屏是倒车、来电还是切回原生屏」事后无从判断。

    @Test
    fun `reasonStr 原样带引号输出`() {
        assertEquals(
            "\"screen native\"",
            AirPlayResourceState.reasonText(
                mapOf<Any?, Any?>("reasonStr" to "screen native", "resources" to emptyList<Any?>()),
            ),
        )
        assertEquals("\"PHONE\"", AirPlayResourceState.reasonText(mapOf<Any?, Any?>("reasonStr" to "PHONE")))
    }

    @Test
    fun `reasonStr 缺失与空串要能区分`() {
        assertEquals("(-)", AirPlayResourceState.reasonText(null))
        // 只有 resources、没有 reasonStr
        assertEquals("(-)", AirPlayResourceState.reasonText(mapOf<Any?, Any?>("resources" to emptyList<Any?>())))
        // 给了但是空串
        assertEquals("(\"\")", AirPlayResourceState.reasonText(mapOf<Any?, Any?>("reasonStr" to "")))
    }

    @Test
    fun `reasonStr 非字符串取值也照打`() {
        // plist 里数值型字段偶尔被车机塞进这个键，不能因为类型不对就整条日志丢信息
        assertEquals("\"7\"", AirPlayResourceState.reasonText(mapOf<Any?, Any?>("reasonStr" to 7)))
    }

    // ---- params 原文摊平 ----
    // 别克 6369 的 reasonStr 恒为空串（2026-11-21 12:10 实测 14/14），定点解析等于把
    // 「报文里还有什么」一次性丢掉。下面锁的是「一个字段都不许漏」。

    @Test
    fun `paramsText 把 resources 逐字段摊平`() {
        val params =
            mapOf<Any?, Any?>(
                "reasonStr" to "",
                "resources" to
                    listOf(
                        mapOf<Any?, Any?>(
                            "resourceID" to 1,
                            "transferType" to 3,
                            "borrowID" to "phoneCall",
                            "unborrowConstraint" to 1000,
                        ),
                    ),
            )
        assertEquals(
            "{reasonStr=\"\", resources=[{resourceID=1, transferType=3, borrowID=\"phoneCall\", unborrowConstraint=1000}]}",
            AirPlayResourceState.paramsText(params),
        )
    }

    @Test
    fun `paramsText 保留没见过的键与缺省`() {
        assertEquals("{来路不明=7}", AirPlayResourceState.paramsText(mapOf<Any?, Any?>("来路不明" to 7)))
        assertEquals("null", AirPlayResourceState.paramsText(null))
    }

    @Test
    fun `paramsText 二进制按十六进制截断`() {
        val text = AirPlayResourceState.paramsText(mapOf<Any?, Any?>("data" to ByteArray(30) { it.toByte() }))
        assertTrue(text.startsWith("{data=hex(30B)=00 01 02"))
        assertTrue(text.endsWith("…}"))
    }

    @Test
    fun `paramsText 超长截断并注明原长`() {
        val text = AirPlayResourceState.paramsText(mapOf<Any?, Any?>("k" to "x".repeat(400)), limit = 60)
        assertTrue(text.endsWith("字)"))
        assertTrue(text.length < 100)
    }

    @Test
    fun `describe 带出借用者身份与解借约束`() {
        val state = AirPlayResourceState()
        state.initialize(null)
        state.applyCarChange(
            mapOf<Any?, Any?>(
                "resources" to
                    listOf(
                        mapOf<Any?, Any?>(
                            "resourceID" to 1,
                            "transferType" to 3,
                            "borrowID" to "phoneCall",
                            "unborrowConstraint" to 1000,
                        ),
                    ),
            ),
        )
        // 只写「借用 1 个」看不出是谁借的——车机借屏的动机全在 borrowID 里
        assertTrue(state.describe(), state.describe().contains("借用 phoneCall@解借1000"))
    }


    // ---- RECORD 后立刻到达的 Restoring LUM（宝马 MGU-81「无限重启」）----

    @Test
    fun `Restoring LUM 识别只认恢复上次界面，不把倒车或来电算进去`() {
        assertTrue(AirPlayResourceState.isInitialRestoreReason(mapOf("reasonStr" to "Restoring LUM")))
        assertTrue(AirPlayResourceState.isInitialRestoreReason(mapOf("reasonStr" to "restoring lum")))
        assertTrue(AirPlayResourceState.isInitialRestoreReason(mapOf("reasonStr" to "RESTORING LUM (last user mode)")))
        assertFalse(AirPlayResourceState.isInitialRestoreReason(mapOf("reasonStr" to "screen native")))
        assertFalse(AirPlayResourceState.isInitialRestoreReason(mapOf("reasonStr" to "PHONE")))
        assertFalse(AirPlayResourceState.isInitialRestoreReason(mapOf("reasonStr" to "")))
        assertFalse(AirPlayResourceState.isInitialRestoreReason(null))
    }

    @Test
    fun `初始接管豁免只保住主屏，音频接管照常生效且只豁免一次`() {
        val state = AirPlayResourceState()
        state.initialize(null)
        val initial =
            mapOf<Any?, Any?>(
                "reasonStr" to "Restoring LUM",
                "resources" to
                    listOf(
                        mapOf<Any?, Any?>("resourceID" to 1, "transferType" to 1),
                        mapOf<Any?, Any?>("resourceID" to 2, "transferType" to 1),
                    ),
            )
        state.applyCarChange(initial, ignoreInitialScreenTakeover = true)
        assertTrue("初始接管不该把屏拆掉", state.phoneOwnsScreen)
        assertFalse("音频接管与该事件无关，照常生效", state.phoneOwnsAudio)
        assertTrue(state.didIgnoreInitialScreenTakeover)

        // 之后车机真要拿屏（倒车影像），仍按正常仲裁让出
        state.applyCarChange(resource(1, 1), ignoreInitialScreenTakeover = false)
        assertFalse("真正的让屏不能被豁免吞掉", state.phoneOwnsScreen)
    }

    @Test
    fun `没有 Restoring LUM 标记时初始接管豁免不生效`() {
        val state = AirPlayResourceState()
        state.initialize(null)
        state.applyCarChange(resource(1, 1), ignoreInitialScreenTakeover = true)
        assertFalse("普通 changeModes 仍应让出主屏", state.phoneOwnsScreen)
        assertFalse(state.didIgnoreInitialScreenTakeover)
    }
}

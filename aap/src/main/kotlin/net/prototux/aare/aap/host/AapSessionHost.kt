package net.prototux.aare.aap.host

import aap_protobuf.service.ServiceOuterClass.Service
import aap_protobuf.service.control.message.AudioFocusNotificationOuterClass.AudioFocusNotification
import aap_protobuf.service.control.message.AudioFocusRequestTypeOuterClass.AudioFocusRequestType
import aap_protobuf.service.control.message.AudioFocusStateTypeOuterClass.AudioFocusStateType
import aap_protobuf.service.control.message.ServiceDiscoveryResponseOuterClass.ServiceDiscoveryResponse
import aap_protobuf.service.inputsource.message.InputReportOuterClass.InputReport
import aap_protobuf.service.media.sink.message.VideoConfigurationOuterClass.VideoConfiguration
import aap_protobuf.service.media.shared.message.AudioConfigurationOuterClass.AudioConfiguration
import aap_protobuf.service.sensorsource.message.SensorBatchOuterClass.SensorBatch
import net.prototux.aare.aap.AapLog
import net.prototux.aare.aap.AapSession
import net.prototux.aare.aap.PhoneDescription
import net.prototux.aare.aap.PhoneIdentity
import net.prototux.aare.aap.ServiceChannel
import net.prototux.aare.aap.Transport
import net.prototux.aare.aap.cert.SelfSignedCertificate
import net.prototux.aare.aap.channels.AudioChannel
import net.prototux.aare.aap.channels.BluetoothChannel
import net.prototux.aare.aap.channels.InputChannel
import net.prototux.aare.aap.channels.MediaPlaybackChannel
import net.prototux.aare.aap.channels.MicrophoneChannel
import net.prototux.aare.aap.channels.NavigationStatusChannel
import net.prototux.aare.aap.channels.SensorChannel
import net.prototux.aare.aap.channels.VideoChannel
import net.prototux.aare.aap.channels.WifiProjectionChannel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * AAP 会话编排器：把 protocol 核（[AapSession]）的生命周期与"取画取声"解耦。
 *
 * 这是本项目新增的胶水层（非 AARE 上游代码），职责：
 *  - 持有 [Transport]（由 Android 侧的 BT/WiFi/USB 连接层注入，本类不依赖 Android）；
 *  - 用自签证书建 [PhoneIdentity]（真车的 Google AA 证书提取在 M3，见 README）；
 *  - 服务发现时按能力建 [VideoChannel] / [AudioChannel] 等，交给宿主的监听器；
 *  - 会话关闭时清理 channel 引用，让上层 sink 的 isRunning 立刻变 false。
 *
 * 刻意不碰：取画（H.264 从 CarLife 来）、取声（PCM 从 CarLife 来）、触控回注（宿主决定）。
 */
class AapSessionHost(
    private val transportFactory: () -> Transport,
    private val deviceName: String = "CarPToCarL",
    private val label: String = "CPL",
    private val instanceId: String? = null,
    /**
     * 本机蓝牙地址，仅用于 [BluetoothChannel] 的「我是哪台手机」声明。
     * Android 对普通应用隐藏该值（多半读到 02:00:00:00:00:00），拿不到就传 null，
     * 通道照样打开（部分车机要看到这个通道才肯把画面焦点交出来），只是不发配对请求。
     */
    private val phoneBluetoothAddress: String? = null,
    private val log: AapLog = AapLog.Stdout,
    private val listener: Listener,
) {
    interface Listener {
        /** 视频通道就绪（服务发现后）。宿主可在此刻 seedCsd / 开始推帧。 */
        fun onVideoReady(channel: VideoChannel, config: VideoConfiguration)
        /** 视频焦点变化：false 时宿主应停止推帧，true 时补发关键帧。 */
        fun onVideoFocus(projected: Boolean) {}
        /** 车机要求关键帧（拥塞恢复）。 */
        fun onKeyFrameNeeded() {}
        /** 媒体音频通道就绪；可能有多个流（media / navigation / phone）。 */
        fun onAudioReady(channel: AudioChannel, config: AudioConfiguration) {}
        /** 车机回复音频焦点（GAIN / LOSS / DUCK）。宿主据此放行或暂停 PCM。 */
        fun onAudioFocus(state: AudioFocusStateType) {}
        /** 触控事件（车机 → 手机）。宿主负责转成 CarLife touch 回注。 */
        fun onInput(report: InputReport) {}
        /** 会话已 RUNNING。 */
        fun onRunning() {}
        /** 会话关闭（正常或异常）。 */
        fun onClosed(reason: String, error: Throwable?) {}
        /** 选择视频配置，默认取第 0 个（宿主可覆盖）。 */
        fun chooseVideoConfiguration(
            configs: List<VideoConfiguration>,
            preferred: List<Int>,
        ): Int = preferred.firstOrNull()?.takeIf { it in configs.indices } ?: 0
    }

    @Volatile var session: AapSession? = null
        private set
    /** 本次会话实际使用的传输（供宿主展示连接阶段，只读引用，不负责关闭）。 */
    @Volatile var transport: Transport? = null
        private set
    @Volatile var video: VideoChannel? = null
        private set
    /** 输入通道：车机声明的触摸域（touchScreen 宽高）与按键绑定都在这里。 */
    @Volatile var input: InputChannel? = null
        private set
    /** Now-playing 通道：车机自绘的媒体控件与仪表读它。 */
    @Volatile var playback: MediaPlaybackChannel? = null
        private set
    /** 导航状态通道：仪表转弯箭头。 */
    @Volatile var navStatus: NavigationStatusChannel? = null
        private set
    /** 蓝牙通道：车机据此知道连的是哪台手机（部分车机不给画面焦点直到知道）。 */
    @Volatile var bluetooth: BluetoothChannel? = null
        private set
    /** Wi-Fi 投影通道：车机列了就必须开，否则部分车机认为能力对不上。 */
    @Volatile var wifi: WifiProjectionChannel? = null
        private set

    /**
     * 车机声明的触摸域（像素）。0×0 表示车机没声明（如 Hyundai GEN5 Wide 报 0×0），
     * 调用方应回落到视频尺寸。宿主不猜，交给上层决定。
     */
    fun touchScreenSize(): Pair<Int, Int>? {
        val ts = input?.touchScreen ?: return null
        if (ts.width <= 0 || ts.height <= 0) return null
        return ts.width to ts.height
    }

    /** 向车机申请音频焦点。部分车机（HUIG/VW）不授予就不放音，必须在 RUNNING 后调。 */
    fun requestAudioFocus(type: AudioFocusRequestType = AudioFocusRequestType.AUDIO_FOCUS_GAIN): Boolean =
        runCatching {
            session?.requestAudioFocus(type)
            true
        }.getOrElse {
            log.w("requestAudioFocus failed", it)
            false
        }
    private val audio = CopyOnWriteArrayList<AudioChannel>()
    private val started = AtomicBoolean(false)

    val isRunning: Boolean get() = started.get() && session?.state == AapSession.State.RUNNING

    /** 所有已就绪的音频通道快照。 */
    fun audioChannels(): List<AudioChannel> = audio.toList()

    /**
     * 启动会话。可重复调用（幂等）：已在运行则直接返回 false。
     * 证书默认自签；真车需要 Google AA 证书时由 [identityProvider] 覆盖（M3）。
     */
    @JvmOverloads
    fun start(identityProvider: (() -> PhoneIdentity)? = null): Boolean {
        if (!started.compareAndSet(false, true)) return false
        val id = identityProvider?.invoke() ?: SelfSignedCertificate.generate(deviceName).let {
            PhoneIdentity(it.certificate, it.keyPair.private)
        }
        val transport = transportFactory()
        this.transport = transport
        val s = AapSession(
            transport,
            id,
            PhoneDescription(deviceName = deviceName, label = label, instanceId = instanceId),
            callbacks = Callbacks(),
            log = log,
        )
        session = s
        try {
            s.start()
        } catch (t: Throwable) {
            log.e("aap host start failed", t)
            started.set(false)
            session = null
            this.transport = null
            listener.onClosed("start-failed", t)
            return false
        }
        return true
    }

    /** 优雅关闭会话。幂等。 */
    fun stop(reason: String = "app-stop") {
        if (!started.getAndSet(false)) return
        session?.stop()
        session = null
        transport = null
        video = null
        input = null
        playback = null
        navStatus = null
        bluetooth = null
        wifi = null
        audio.clear()
        listener.onClosed(reason, null)
    }

    private inner class Callbacks : AapSession.Callbacks {
        override fun onServiceDiscovery(session: AapSession, response: ServiceDiscoveryResponse): List<ServiceChannel> =
            response.channelsList.mapNotNull { s: Service ->
                when {
                    s.hasMediaSinkService() && s.mediaSinkService.videoConfigsCount > 0 ->
                        VideoChannel(s, VideoListener()).also { video = it }
                    s.hasMediaSinkService() -> AudioChannel(s, AudioListener()).also { audio += it }
                    s.hasMediaSourceService() -> MicrophoneChannel(s, object : MicrophoneChannel.Listener {
                        override fun onMicData(data: ByteArray, offset: Int, length: Int, timestampUs: Long) = Unit
                    })
                    s.hasInputSourceService() ->
                        InputChannel(s, object : InputChannel.Listener {
                            override fun onInput(report: InputReport) = listener.onInput(report)
                        }).also { input = it }
                    s.hasSensorSourceService() -> SensorChannel(s, object : SensorChannel.Listener {
                        override fun onSensors(batch: SensorBatch) = Unit
                    })
                    s.hasNavigationStatusService() -> NavigationStatusChannel(s).also { navStatus = it }
                    s.hasMediaPlaybackService() -> MediaPlaybackChannel(s).also { playback = it }
                    // 蓝牙/Wi-Fi 通道本身不产生数据：车机列了就要开，否则真车会认为
                    // 这台手机不是它认识的那一类（个别车机据此一直保持 native 焦点）。
                    s.hasBluetoothService() ->
                        BluetoothChannel(
                            s,
                            phoneBluetoothAddress,
                            object : BluetoothChannel.Listener {
                                override fun onPairingResponse(alreadyPaired: Boolean, ok: Boolean) =
                                    log.i("bluetooth pairing response alreadyPaired=$alreadyPaired ok=$ok")
                                override fun onAuthenticationData(authData: String) =
                                    log.i("bluetooth auth data from head unit: $authData")
                            },
                        ).also { bluetooth = it }
                    s.hasWifiProjectionService() -> WifiProjectionChannel(s).also { wifi = it }
                    else -> null
                }
            }

        override fun onRunning(session: AapSession) = listener.onRunning()
        override fun onAudioFocus(session: AapSession, notification: AudioFocusNotification) =
            listener.onAudioFocus(notification.focusState)
        override fun onClosed(session: AapSession, reason: String, error: Throwable?) {
            started.set(false)
            video = null
            input = null
            playback = null
            navStatus = null
            bluetooth = null
            wifi = null
            transport = null
            audio.clear()
            listener.onClosed(reason, error)
        }
    }

    private inner class VideoListener : VideoChannel.Listener {
        override fun chooseConfiguration(configs: List<VideoConfiguration>, preferred: List<Int>): Int =
            listener.chooseVideoConfiguration(configs, preferred)
        override fun onVideoStart(index: Int, config: VideoConfiguration) = listener.onVideoReady(requireNotNull(video), config)
        override fun onVideoFocus(projected: Boolean) = listener.onVideoFocus(projected)
        override fun onKeyFrameNeeded() = listener.onKeyFrameNeeded()
    }

    private inner class AudioListener : AudioChannel.Listener {
        override fun onAudioReady(
            channel: AudioChannel,
            config: AudioConfiguration,
        ) = listener.onAudioReady(channel, config)
        override fun onUnderflow(channel: AudioChannel) {
            log.w("audio underflow on ${channel.name}")
        }
    }
}

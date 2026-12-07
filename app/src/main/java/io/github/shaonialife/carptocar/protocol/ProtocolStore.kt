package io.github.shaonialife.carptocar.protocol

/**
 * [LinkRouter] 的协议选择持久化接口。
 *
 * 抽成接口是为了让路由核心能在纯 JVM 单测里跑（不依赖 Android Context）：
 * 生产环境由 App 启动时注入 SharedPreferences 实现，单测用内存实现。
 */
interface ProtocolStore {
    /** 读取落盘的协议 prefKey，未设置返回 null。 */
    fun load(): String?

    /** 持久化协议 prefKey。 */
    fun save(prefKey: String)
}

/** 单测 / 未初始化时的内存实现（进程内有效，不落盘）。 */
class InMemoryProtocolStore(
    initial: String? = null,
) : ProtocolStore {
    @Volatile
    private var value = initial

    override fun load(): String? = value

    override fun save(prefKey: String) {
        value = prefKey
    }
}

/**
 * 可替换后端的存储：App 启动时把 [InMemoryProtocolStore] 换成 SharedPreferences 实现。
 * 这样 [LinkRouter] 单例的 facade 对象身份恒定（CarLife 只 attach 一次），
 * 存储后端却能在初始化阶段切换。
 */
class SwitchableProtocolStore : ProtocolStore {
    @Volatile
    private var backing: ProtocolStore = InMemoryProtocolStore()

    fun setBacking(store: ProtocolStore) {
        backing = store
    }

    override fun load(): String? = backing.load()

    override fun save(prefKey: String) = backing.save(prefKey)
}

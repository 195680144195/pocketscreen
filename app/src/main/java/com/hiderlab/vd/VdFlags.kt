package com.hiderlab.vd

/**
 * Android DisplayManager.VIRTUAL_DISPLAY_FLAG_* 位标志定义与预设方案。
 * 用于创建虚拟屏幕时按需组合不同的系统级标志，适配不同机型、多屏和脚本环境。
 */
object VdFlags {
    const val PUBLIC = 1 shl 0                           // 0x0001
    const val PRESENTATION = 1 shl 1                     // 0x0002
    const val SECURE = 1 shl 2                           // 0x0004
    const val OWN_CONTENT_ONLY = 1 shl 3                 // 0x0008
    const val AUTO_MIRROR = 1 shl 4                      // 0x0010
    const val CAN_SHOW_WITH_INSECURE_KEYGUARD = 1 shl 5  // 0x0020
    const val SUPPORTS_TOUCH = 1 shl 6                   // 0x0040
    const val ROTATES_WITH_CONTENT = 1 shl 7             // 0x0080
    const val DESTROY_CONTENT_ON_REMOVAL = 1 shl 8       // 0x0100
    const val SHOULD_SHOW_SYSTEM_DECORATIONS = 1 shl 9   // 0x0200
    const val TRUSTED = 1 shl 10                         // 0x0400
    const val OWN_DISPLAY_GROUP = 1 shl 11               // 0x0800
    const val ALWAYS_UNLOCKED = 1 shl 12                 // 0x1000
    const val TOUCH_FEEDBACK_DISABLED = 1 shl 13         // 0x2000
    const val OWN_FOCUS = 1 shl 14                       // 0x4000
    const val DEVICE_DISPLAY_GROUP = 1 shl 15            // 0x8000
    const val STEAL_TOP_FOCUS_DISABLED = 1 shl 16        // 0x10000

    /** -1 表示使用原版自动降级策略（FULL -> MID -> BASE）。 */
    const val MODE_AUTO = -1

    /** 应用独立设置中，-2 表示跟随全局设置。 */
    const val FOLLOW_GLOBAL = -2

    const val BASE = PUBLIC or PRESENTATION or OWN_CONTENT_ONLY or SUPPORTS_TOUCH or
        ROTATES_WITH_CONTENT or DESTROY_CONTENT_ON_REMOVAL
    const val MID = BASE or TRUSTED or OWN_DISPLAY_GROUP or ALWAYS_UNLOCKED
    const val FULL = MID or OWN_FOCUS or DEVICE_DISPLAY_GROUP

    /** 完整隔离 + 禁止抢占顶层焦点（Android 15+，0x1DDCB）。 */
    const val FULL_NO_STEAL = FULL or STEAL_TOP_FOCUS_DISABLED

    /** 完整隔离 + 锁死方向不随内容旋转（0xDD4B）。 */
    const val FULL_LOCKED = FULL and ROTATES_WITH_CONTENT.inv()

    /** Ynkcc/VirtualDisplay 默认标志组合（0x7FCB）：含系统装饰与禁触控反馈，无 DEVICE_DISPLAY_GROUP。 */
    const val VIRTUAL_DISPLAY = BASE or SHOULD_SHOW_SYSTEM_DECORATIONS or TRUSTED or OWN_DISPLAY_GROUP or
        ALWAYS_UNLOCKED or TOUCH_FEEDBACK_DISABLED or OWN_FOCUS

    /** 澎湃OS 无装饰通用组合（0x7DCB）：在 VirtualDisplay 基础上关闭 SYSTEM_DECORATIONS，兼容安卓 13/14/15。 */
    const val HYPEROS_COMPAT = VIRTUAL_DISPLAY and SHOULD_SHOW_SYSTEM_DECORATIONS.inv()

    /** 澎湃OS 防手势冲突推荐组合（0x17DCB）：关系统装饰 + 禁止抢占顶层焦点，防止主屏手势失灵与底部无法点击。 */
    const val HYPEROS_SAFE = HYPEROS_COMPAT or STEAL_TOP_FOCUS_DISABLED

    /** 澎湃OS 防手势·锁方向组合（0x17D4B）：在 HYPEROS_SAFE 基础上关闭随内容旋转，杜绝切横竖屏触发主屏异常。 */
    const val HYPEROS_LOCKED = HYPEROS_SAFE and ROTATES_WITH_CONTENT.inv()

    /** 类似 scrcpy --new-display 的标志组合（去掉 PRESENTATION 与 DEVICE_DISPLAY_GROUP）。 */
    const val SCRCPY = PUBLIC or OWN_CONTENT_ONLY or SUPPORTS_TOUCH or ROTATES_WITH_CONTENT or
        DESTROY_CONTENT_ON_REMOVAL or TRUSTED or OWN_DISPLAY_GROUP or ALWAYS_UNLOCKED or OWN_FOCUS

    /** 兼容标准副屏模式（与主屏同显示组 + 显示系统装饰 + 受信任 + 始终解锁）。 */
    const val COMPAT_SECONDARY = BASE or SHOULD_SHOW_SYSTEM_DECORATIONS or TRUSTED or ALWAYS_UNLOCKED

    /** 同主屏显示组（去掉 OWN_DISPLAY_GROUP / DEVICE_DISPLAY_GROUP / OWN_FOCUS）。 */
    const val SHARED_GROUP = BASE or TRUSTED or ALWAYS_UNLOCKED

    /** 最小公开虚拟屏（仅 PUBLIC + OWN_CONTENT_ONLY + 触控 + 自动旋转）。 */
    const val MINIMAL_PUBLIC = PUBLIC or OWN_CONTENT_ONLY or SUPPORTS_TOUCH or ROTATES_WITH_CONTENT

    /** 带 SECURE 标志的完整模式。 */
    const val FULL_SECURE = FULL or SECURE

    data class FlagItem(val bit: Int, val name: String, val title: String, val desc: String)

    val ALL_FLAGS = listOf(
        FlagItem(PUBLIC, "PUBLIC", "公开虚拟屏 (PUBLIC)", "允许其他应用和脚本发现并访问此虚拟屏（0x0001）"),
        FlagItem(PRESENTATION, "PRESENTATION", "演示副屏 (PRESENTATION)", "将此屏幕标记为演示/副屏显示设备（0x0002）"),
        FlagItem(SECURE, "SECURE", "安全虚拟屏 (SECURE)", "标记为安全屏幕，允许显示受保护内容，但可能阻止外部截屏（0x0004）"),
        FlagItem(OWN_CONTENT_ONLY, "OWN_CONTENT_ONLY", "仅显示自有内容 (OWN_CONTENT_ONLY)", "不自动镜像主屏，仅显示启动到此屏的应用（0x0008）"),
        FlagItem(AUTO_MIRROR, "AUTO_MIRROR", "自动镜像主屏 (AUTO_MIRROR)", "无自有内容时自动镜像主屏画面（0x0010）"),
        FlagItem(CAN_SHOW_WITH_INSECURE_KEYGUARD, "CAN_SHOW_WITH_INSECURE_KEYGUARD", "无密码锁屏可显示", "主屏处于无密码锁屏状态时仍允许显示（0x0020）"),
        FlagItem(SUPPORTS_TOUCH, "SUPPORTS_TOUCH", "支持触控 (SUPPORTS_TOUCH)", "允许向此虚拟屏注入触控事件（0x0040）"),
        FlagItem(ROTATES_WITH_CONTENT, "ROTATES_WITH_CONTENT", "随内容旋转 (ROTATES_WITH_CONTENT)", "根据应用横竖屏自动旋转虚拟屏方向（0x0080）"),
        FlagItem(DESTROY_CONTENT_ON_REMOVAL, "DESTROY_CONTENT_ON_REMOVAL", "移除时销毁内容", "销毁虚拟屏时结束其内容；关闭则在销毁时移回主屏（0x0100）"),
        FlagItem(SHOULD_SHOW_SYSTEM_DECORATIONS, "SHOULD_SHOW_SYSTEM_DECORATIONS", "显示系统装饰 (SYSTEM_DECORATIONS)", "在此虚拟屏显示状态栏/导航栏等系统界面（0x0200）"),
        FlagItem(TRUSTED, "TRUSTED", "受信任虚拟屏 (TRUSTED)", "允许输入注入与窗口系统操作，许多脚本和系统功能依赖此项（0x0400）"),
        FlagItem(OWN_DISPLAY_GROUP, "OWN_DISPLAY_GROUP", "独立显示组 (OWN_DISPLAY_GROUP)", "将虚拟屏隔离到独立电源与显示组；关闭则与主屏共享显示组（0x0800）"),
        FlagItem(ALWAYS_UNLOCKED, "ALWAYS_UNLOCKED", "始终解锁 (ALWAYS_UNLOCKED)", "主屏锁屏时虚拟屏仍保持解锁状态（0x1000）"),
        FlagItem(TOUCH_FEEDBACK_DISABLED, "TOUCH_FEEDBACK_DISABLED", "禁用触控反馈", "关闭虚拟屏上的系统触控反馈（0x2000）"),
        FlagItem(OWN_FOCUS, "OWN_FOCUS", "独立输入焦点 (OWN_FOCUS)", "虚拟屏维护独立焦点，不与主屏互相抢占（Android 14+，0x4000）"),
        FlagItem(DEVICE_DISPLAY_GROUP, "DEVICE_DISPLAY_GROUP", "设备显示组 (DEVICE_DISPLAY_GROUP)", "归属到虚拟设备显示组，与默认显示组隔离（Android 14+，0x8000）"),
        FlagItem(STEAL_TOP_FOCUS_DISABLED, "STEAL_TOP_FOCUS_DISABLED", "禁止抢占顶层焦点", "交互时不抢夺主屏顶层焦点，需配合 OWN_FOCUS（Android 15+，0x10000）"),
    )

    data class Preset(val id: String, val name: String, val desc: String, val flags: Int, val pinned: Boolean = false)

    fun hex(flags: Int): String = "0x" + Integer.toHexString(flags).uppercase()

    val PRESETS = listOf(
        // 常用置顶预设（优先解决澎湃OS/MIUI 主屏手势失灵、底部无法点击与脚本挂机兼容问题）
        Preset(
            "hyperos_safe",
            "澎湃OS 防手势冲突（推荐）",
            "关闭系统装饰 + 禁止抢占顶层焦点（A15+），解决主屏手势失灵与底部点不到，兼容姬塔等挂机脚本（${hex(HYPEROS_SAFE)}）",
            HYPEROS_SAFE,
            pinned = true
        ),
        Preset(
            "hyperos_locked",
            "澎湃OS 防手势·锁方向",
            "在防手势冲突基础上关闭「随内容旋转」，彻底防切横竖屏引发主屏手势/底部触控异常（${hex(HYPEROS_LOCKED)}）",
            HYPEROS_LOCKED,
            pinned = true
        ),
        Preset(
            "hyperos_compat",
            "澎湃OS 无装饰通用（A14）",
            "VirtualDisplay 组合去掉系统装饰，不含 Android 15 标志位，适合安卓 13/14/15 通用稳定运行（${hex(HYPEROS_COMPAT)}）",
            HYPEROS_COMPAT,
            pinned = true
        ),
        Preset(
            "full_no_steal",
            "完整隔离·防抢焦点（A15+）",
            "FULL 完整隔离叠加禁止抢占顶层焦点，无系统装饰且最高隔离（${hex(FULL_NO_STEAL)}）",
            FULL_NO_STEAL,
            pinned = true
        ),
        Preset(
            "full",
            "完整隔离（FULL · 无装饰）",
            "启用独立显示组、独立焦点与设备显示组，不含系统装饰（${hex(FULL)}）",
            FULL,
            pinned = true
        ),
        Preset(
            "full_locked",
            "完整隔离·锁方向",
            "FULL 完整隔离去掉「随内容旋转」，锁死虚拟屏方向不触发系统旋转事件（${hex(FULL_LOCKED)}）",
            FULL_LOCKED,
            pinned = true
        ),
        Preset(
            "virtual_display",
            "VirtualDisplay 原版兼容",
            "与 Ynkcc/VirtualDisplay 默认完全一致（含系统装饰；澎湃OS 切横竖屏易致手势失灵，按需选用）（${hex(VIRTUAL_DISPLAY)}）",
            VIRTUAL_DISPLAY,
            pinned = true
        ),

        // 其他预设
        Preset("auto", "自动降级（原版默认）", "依次尝试 FULL → MID → BASE，均不含系统装饰", MODE_AUTO),
        Preset("scrcpy", "scrcpy 风格", "去掉 PRESENTATION 与 DEVICE_DISPLAY_GROUP，无系统装饰（${hex(SCRCPY)}）", SCRCPY),
        Preset("mid", "中级兼容（MID）", "关闭独立焦点与设备显示组，保留受信任与独立组（${hex(MID)}）", MID),
        Preset("shared", "共享显示组（同主屏组）", "关闭独立显示组与设备组，保留受信任与始终解锁（${hex(SHARED_GROUP)}）", SHARED_GROUP),
        Preset("compat", "标准副屏（带系统装饰）", "共享显示组 + 显示系统装饰 + 受信任 + 始终解锁（${hex(COMPAT_SECONDARY)}）", COMPAT_SECONDARY),
        Preset("base", "基础公开（BASE）", "不启用 TRUSTED 与独立显示组，纯基础公开屏（${hex(BASE)}）", BASE),
        Preset("minimal", "最小公开屏", "仅 PUBLIC + OWN_CONTENT_ONLY + 触控 + 旋转（${hex(MINIMAL_PUBLIC)}）", MINIMAL_PUBLIC),
        Preset("full_secure", "完整安全屏（含 SECURE）", "在 FULL 基础上附加 SECURE 标志（${hex(FULL_SECURE)}）", FULL_SECURE),
    )

    val PINNED_PRESETS: List<Preset> get() = PRESETS.filter { it.pinned }
    val OTHER_PRESETS: List<Preset> get() = PRESETS.filter { !it.pinned }

    fun presetName(flags: Int): String? = PRESETS.firstOrNull { it.flags == flags }?.name

    fun shortLabel(flags: Int): String = when {
        flags == MODE_AUTO -> "自动降级"
        else -> presetName(flags)?.substringBefore("（") ?: hex(flags)
    }

    fun summary(flags: Int): String = when {
        flags == MODE_AUTO -> "自动降级（原版默认）"
        else -> {
            val p = presetName(flags)
            if (p != null) "$p · ${hex(flags)}"
            else {
                val count = ALL_FLAGS.count { (flags and it.bit) != 0 }
                "自定义 ${hex(flags)}（已勾选 $count 项）"
            }
        }
    }

    /** 解析十六进制（如 0x1DCB）或十进制（如 7627）字符串为非负整数；无效返回 null。 */
    fun parseInput(raw: String): Int? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        return try {
            val v = if (s.startsWith("0x", ignoreCase = true)) s.substring(2).toLong(16) else s.toLong(10)
            if (v in 0L..Int.MAX_VALUE.toLong()) v.toInt() else null
        } catch (_: Throwable) {
            null
        }
    }

    /** 将整数 flags 解码为可读名称，便于日志排查。 */
    fun describe(flags: Int): String {
        if (flags < 0) return "AUTO"
        val names = ALL_FLAGS.filter { (flags and it.bit) != 0 }.map { it.name }
        val knownMask = ALL_FLAGS.fold(0) { acc, item -> acc or item.bit }
        val extra = flags and knownMask.inv()
        return buildString {
            append(hex(flags))
            append(" [")
            append(names.joinToString(" | "))
            if (extra != 0) {
                if (names.isNotEmpty()) append(" | ")
                append("EXTRA_${hex(extra)}")
            }
            append("]")
        }
    }
}

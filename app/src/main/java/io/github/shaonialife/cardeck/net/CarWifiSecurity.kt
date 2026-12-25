package io.github.shaonialife.cardeck.net

/** 0x5703/0x4301 的安全提示可能与密码矛盾。保留原始密码，不修剪、不记录。 */
internal enum class CarWifiSecurity {
    OPEN, WPA2, WPA3, UNSUPPORTED;

    companion object {
        fun resolve(type: Int, passphrase: String): CarWifiSecurity = when {
            type == 1 -> UNSUPPORTED // WEP 不降级成开放网络，也不能冒充 WPA2。
            passphrase.isEmpty() -> if (type == 0) OPEN else UNSUPPORTED
            type == 4 -> WPA3
            // 包括带密码却标记为开放的车机、WPA2/WPA3 过渡热点以及未知的加密提示。
            passphrase.length in 8..63 && passphrase.all { it.code in 32..126 } -> WPA2
            else -> UNSUPPORTED
        }
    }
}

package io.github.shaonialife.cardeck.airplay

/** 只看 HTTP/RTSP 状态码。原因短语、错误文本或地址中出现 403 均不能触发重选。 */
internal object InitialAirPlayStatus {
    private val forbidden = Regex("""^(?:RTSP|HTTP)/\d+(?:\.\d+)?[ \t]+403(?:[ \t]|$)""")

    fun isForbidden(statusLine: String): Boolean = forbidden.containsMatchIn(statusLine.trim())
}

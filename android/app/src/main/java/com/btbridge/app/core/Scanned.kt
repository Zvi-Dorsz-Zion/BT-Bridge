package com.btbridge.app.core

/** What a scanned code (QR) says. */
sealed class Scanned {
    /** The code that this program shows on a computer, for connecting to it (PROTOCOL.md section 9). */
    data class Computer(val target: WifiConnect.Target) : Scanned()
    data class Link(val url: String) : Scanned()
    /** Anything else. It is only shown: a code can also ask to call, to pay or to join a network, and nothing here does that. */
    data class Words(val text: String) : Scanned()

    companion object {
        private val bare = Regex("www\\.[\\p{L}\\p{N}-]+(\\.[\\p{L}\\p{N}-]+)+([/?#]\\S*)?", RegexOption.IGNORE_CASE)

        /** Null: there is nothing in it. */
        fun of(text: String): Scanned? {
            val t = text.trim()
            if (t.isEmpty()) return null
            WifiConnect.parseQr(t)?.let { return Computer(it) }
            return when {
                BrowserPages.isWeb(t) && t.none { it.isWhitespace() } -> Link(t)
                bare.matches(t) -> Link("https://$t")
                else -> Words(t)
            }
        }
    }
}

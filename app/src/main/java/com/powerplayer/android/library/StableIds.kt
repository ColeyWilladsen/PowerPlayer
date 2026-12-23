package com.powerplayer.android.library

import java.security.MessageDigest
import java.util.Locale

object StableIds {
    fun fromDocumentUri(documentUri: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(documentUri.toByteArray(Charsets.UTF_8))
        return digest.joinToString(separator = "") { byte ->
            val value = byte.toInt() and 0xff
            "${HEX[value ushr 4]}${HEX[value and 0x0f]}"
        }
    }

    fun normalizeFolderName(name: String): String =
        name.lowercase(Locale.ROOT)
            .filter { it.isLetterOrDigit() }

    private const val HEX = "0123456789abcdef"
}

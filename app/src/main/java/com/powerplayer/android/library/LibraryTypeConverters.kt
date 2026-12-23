package com.powerplayer.android.library

import androidx.room.TypeConverter
import org.json.JSONArray

class LibraryTypeConverters {
    @TypeConverter
    fun artworkReferencesToJson(references: List<String>): String =
        JSONArray(references).toString()

    @TypeConverter
    fun jsonToArtworkReferences(value: String): List<String> {
        val json = JSONArray(value)
        return List(json.length()) { index -> json.getString(index) }
    }
}

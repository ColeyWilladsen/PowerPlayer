package com.powerplayer.android.library

import android.net.Uri

internal class FakeMusicDocument(
    override val uri: Uri,
    override val name: String,
    override val isDirectory: Boolean,
    override var canRead: Boolean = true,
    override var size: Long = 1_024L,
    override var lastModified: Long = 1_700_000_000_000L,
    override val mimeType: String? = null,
    private val documentPath: String = "",
) : MusicDocument {
    val children = mutableListOf<FakeMusicDocument>()
    var listFailure: RuntimeException? = null
    var beforeListChildren: (() -> Unit)? = null

    override fun listChildren(): List<MusicDocument> {
        beforeListChildren?.invoke()
        listFailure?.let { throw it }
        return children
    }

    fun folder(name: String): FakeMusicDocument {
        val childPath = childPath(name)
        return FakeMusicDocument(
            uriFor(childPath),
            name,
            isDirectory = true,
            documentPath = childPath,
        ).also(children::add)
    }

    fun file(
        name: String,
        size: Long = 1_024L,
        lastModified: Long = 1_700_000_000_000L,
        mimeType: String? = null,
    ): FakeMusicDocument {
        val childPath = childPath(name)
        return FakeMusicDocument(
            uri = uriFor(childPath),
            name = name,
            isDirectory = false,
            size = size,
            lastModified = lastModified,
            mimeType = mimeType,
            documentPath = childPath,
        ).also(children::add)
    }

    fun addFolderPath(path: String): FakeMusicDocument {
        var current = this
        path.split('/').forEach { segment ->
            current = current.children.firstOrNull { it.isDirectory && it.name == segment }
                ?: current.folder(segment)
        }
        return current
    }

    private fun childPath(childName: String): String =
        if (documentPath.isEmpty()) childName else "$documentPath/$childName"

    private fun uriFor(path: String): Uri =
        Uri.parse("content://fake.music/document/${Uri.encode(path)}")
}

internal class FakeMusicDocumentTree(
    var rootDocument: FakeMusicDocument,
) : MusicDocumentTree {
    override fun root(treeUri: Uri): MusicDocument = rootDocument
}

internal class FakeAudioMetadataExtractor : AudioMetadataExtractor {
    val values = mutableMapOf<String, ExtractedAudioMetadata>()
    val calls = mutableMapOf<String, Int>()
    var onExtract: ((Uri) -> ExtractedAudioMetadata)? = null

    override fun extract(documentUri: Uri): ExtractedAudioMetadata {
        calls[documentUri.toString()] = calls.getOrDefault(documentUri.toString(), 0) + 1
        return onExtract?.invoke(documentUri)
            ?: values[documentUri.toString()]
            ?: ExtractedAudioMetadata(
                title = null,
                artist = null,
                album = null,
                trackNumber = null,
                durationMs = 0L,
                hasEmbeddedArtwork = false,
                error = null,
            )
    }
}

internal fun fakeMusicRoot(uri: Uri, name: String = "Music") =
    FakeMusicDocument(uri, name, isDirectory = true)


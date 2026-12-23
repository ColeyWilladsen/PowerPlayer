package com.powerplayer.android.library

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile

class SafMusicDocumentTree(context: Context) : MusicDocumentTree {
    private val appContext = context.applicationContext

    override fun root(treeUri: Uri): MusicDocument {
        val root = DocumentFile.fromTreeUri(appContext, treeUri)
            ?: throw IncompleteLibraryScanException("The selected folder URI is not a document tree.")
        return DocumentFileNode(root)
    }

    private class DocumentFileNode(private val document: DocumentFile) : MusicDocument {
        override val uri: Uri
            get() = document.uri

        override val name: String
            get() = document.name ?: document.uri.lastPathSegment.orEmpty()

        override val mimeType: String?
            get() = document.type

        override val isDirectory: Boolean
            get() = document.isDirectory

        override val canRead: Boolean
            get() = document.canRead()

        override val size: Long
            get() = document.length()

        override val lastModified: Long
            get() = document.lastModified()

        override fun listChildren(): List<MusicDocument> =
            document.listFiles().map(::DocumentFileNode)
    }
}

package com.example.glimpse.ui.album

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import com.example.glimpse.data.DownloadedPhoto
import java.io.IOException

/** Create a new document for each verified original. Never open an existing name for writing. */
internal fun writeOriginalToFolder(resolver: ContentResolver, tree: Uri, photo: DownloadedPhoto) {
    val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    val file = DocumentsContract.createDocument(resolver, parent, photo.mimeType, photo.fileName)
        ?: throw IOException("파일을 만들 수 없어요.")
    try {
        val stream = resolver.openOutputStream(file) ?: throw IOException("파일을 열 수 없어요.")
        stream.use { it.write(photo.bytes) }
    } catch (error: Exception) {
        runCatching { DocumentsContract.deleteDocument(resolver, file) }
        throw error
    }
}

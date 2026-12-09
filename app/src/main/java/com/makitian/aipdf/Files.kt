package com.makitian.aipdf

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor

object Files {
    /**
     * Opens a book for reading in a way that doesn't tie the app to Android's storage service.
     *
     * A file opened through a folder the user picked stays linked to the storage service (com.android.externalstorage)
     * for as long as it's open; when Android restarts that service to free memory, it also closes every app holding such a
     * file ("reason 12: depends on provider … ExternalStorageProvider in dying proc"). A copy of the file handle reads the
     * same file but isn't linked, so the app keeps running.
     */
    fun detached(ctx: Context, uri: Uri): ParcelFileDescriptor {
        val linked = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw java.io.FileNotFoundException(uri.toString())
        return try { linked.dup() } finally { runCatching { linked.close() } }
    }
}

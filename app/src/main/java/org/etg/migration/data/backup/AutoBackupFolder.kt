package org.etg.migration.data.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import org.etg.migration.R
import org.etg.migration.data.PermissionHelper
import org.etg.migration.data.storage.StorageInspector
import org.etg.migration.model.AutoBackupConfig
import org.etg.migration.model.AutoBackupProblem

object AutoBackupFolder {
    private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
    private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val PHONE_VOLUMES = setOf("primary", "home")

    fun phonePickerIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        addFlags(ACCESS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE, "primary:Documents"))
        }
    }

    fun usbPickerIntent(context: Context): Intent =
        StorageInspector.createOpenUsbTreeIntent(context)
            .addFlags(ACCESS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)

    fun keepAccess(context: Context, treeUri: Uri): Boolean {
        runCatching { context.contentResolver.takePersistableUriPermission(treeUri, ACCESS) }
        return hasAccess(context, treeUri)
    }

    private fun hasAccess(context: Context, treeUri: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == treeUri && it.isWritePermission }

    private fun volumeOf(treeUri: Uri): String? =
        if (treeUri.authority == EXTERNAL_STORAGE) {
            runCatching { DocumentsContract.getTreeDocumentId(treeUri).substringBefore(':') }.getOrNull()
        } else null

    fun isOnUsb(treeUri: Uri): Boolean = volumeOf(treeUri)?.let { it !in PHONE_VOLUMES } ?: false

    fun label(context: Context, treeUri: Uri): String {
        val volume = volumeOf(treeUri)
            ?: return DocumentFile.fromTreeUri(context, treeUri)?.name ?: treeUri.lastPathSegment.orEmpty()
        val path = DocumentsContract.getTreeDocumentId(treeUri).substringAfter(':', "")
        val volumeName = if (volume in PHONE_VOLUMES) {
            context.getString(R.string.ab_place_phone)
        } else {
            StorageInspector.listStorageVolumes(context).firstOrNull { it.id.equals(volume, true) }?.description ?: volume
        }
        return listOf(volumeName, path).filter { it.isNotBlank() }.joinToString("/")
    }

    fun open(context: Context, config: AutoBackupConfig): DocumentFile? =
        DocumentFile.fromTreeUri(context, config.treeUri.toUri())

    fun problem(context: Context, config: AutoBackupConfig): AutoBackupProblem? {
        if (config.categories.isEmpty()) return AutoBackupProblem.NO_CATEGORIES
        if (config.treeUri.isBlank()) return AutoBackupProblem.NO_FOLDER
        if (config.encrypt && AutoBackupStore.password(context).isNullOrBlank()) return AutoBackupProblem.NO_PASSWORD
        if (missingPermissions(context, config).isNotEmpty()) return AutoBackupProblem.NO_PERMISSION
        if (config.categories.any { PermissionHelper.needsAllFilesAccess(it) } && !PermissionHelper.hasAllFilesAccess(context)) {
            return AutoBackupProblem.NO_FILE_ACCESS
        }
        val uri = config.treeUri.toUri()
        if (!hasAccess(context, uri)) return AutoBackupProblem.FOLDER_GONE
        val volume = volumeOf(uri)
        if (config.onUsb && StorageInspector.listStorageVolumes(context).none { it.id.equals(volume, true) }) {
            return AutoBackupProblem.USB_MISSING
        }
        val dir = open(context, config)
        return if (dir != null && dir.isDirectory && dir.canWrite()) null else AutoBackupProblem.FOLDER_GONE
    }

    fun missingPermissions(context: Context, config: AutoBackupConfig): List<String> = config.categories
        .flatMap { PermissionHelper.missingRuntimeFor(context, it, config.includeVideos) }
        .filterNot { PermissionHelper.isOptionalPermission(it) }
        .distinct()
}

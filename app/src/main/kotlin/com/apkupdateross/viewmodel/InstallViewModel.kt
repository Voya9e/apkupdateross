package com.apkupdateross.viewmodel

import android.os.Build
import android.util.Log
import androidx.compose.ui.platform.UriHandler
import androidx.lifecycle.ViewModel
import com.apkupdateross.R
import com.apkupdateross.data.snack.TextSnack
import com.apkupdateross.data.ui.AppUpdate
import com.apkupdateross.data.ui.Link
import com.apkupdateross.data.ui.isMultiPartOrArchive
import com.apkupdateross.data.ui.resolvedUrl
import com.apkupdateross.data.ui.validationSize
import com.apkupdateross.prefs.Prefs
import com.apkupdateross.util.AppInstallExecutor
import com.apkupdateross.util.ArchiveExtractionException
import com.apkupdateross.util.ArchivePackageExtractor
import com.apkupdateross.util.ArchivePartInput
import com.apkupdateross.util.DownloadStorage
import com.apkupdateross.util.Downloader
import com.apkupdateross.util.ExtractedPackage
import com.apkupdateross.util.InstallLog
import com.apkupdateross.util.SessionInstaller
import com.apkupdateross.util.SnackBar
import com.apkupdateross.util.Stringer
import com.apkupdateross.util.copyToAndNotify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream


abstract class InstallViewModel(
    protected val downloader: Downloader,
    private val installer: SessionInstaller,
    private val installExecutor: AppInstallExecutor,
    private val prefs: Prefs,
    protected val snackBar: SnackBar,
    protected val stringer: Stringer,
    protected val installLog: InstallLog,
    protected val downloadStorage: DownloadStorage
): ViewModel() {
    fun install(update: AppUpdate, uriHandler: UriHandler) {
        when (prefs.installMode.get()) {
            2 -> downloadAndShizukuInstall(update)
            1 -> downloadAndRootInstall(update)
            else -> downloadAndInstall(update)
        }
    }

    protected open fun onSignatureConflictAction(app: AppUpdate): (() -> Unit)? = null

    fun openSourcePage(update: AppUpdate, uriHandler: UriHandler) {
        val target = update.releaseUrl.ifBlank { update.sourceUrl.ifBlank { (update.link as? Link.Url)?.link.orEmpty() } }
        if (target.isNotBlank()) {
            uriHandler.openUri(target)
        } else {
            snackBar.snackBar(message = TextSnack(stringer.get(R.string.link_not_available)))
        }
    }

    protected suspend fun saveStream(update: AppUpdate, link: Link.Url) {
        val resolved = link.resolvedUrl()
        if (link.isMultiPartOrArchive(resolved)) {
            saveArchiveStream(update, link, resolved)
            return
        }
        saveStream(
            update = update,
            url = resolved,
            expectedSha256 = link.sha256,
            expectedSize = link.validationSize(),
            requestHeaders = link.requestHeaders
        )
    }

    private suspend fun saveArchiveStream(update: AppUpdate, link: Link.Url, resolvedUrl: String) {
        val partUrls = link.partUrls.takeIf { it.size > 1 } ?: listOf(resolvedUrl)
        val aggregateTotal = link.size.coerceAtLeast(0L)
        val parts = mutableListOf<ArchivePartInput>()
        var offset = 0L

        for ((index, partUrl) in partUrls.withIndex()) {
            currentCoroutineContext().ensureActive()
            val partResult = downloader.downloadFileWithSize(
                id = update.id,
                url = partUrl,
                onProgress = installExecutor.progressCallback(
                    id = update.id,
                    expectedTotal = if (partUrls.size == 1) aggregateTotal else 0L,
                    offset = offset,
                    aggregateTotal = aggregateTotal
                ),
                requestHeaders = link.requestHeaders
            )
            if (partResult == null) {
                snackBar.snackBar(message = TextSnack(stringer.get(R.string.download_failure_cant_download)))
                return
            }
            val name = ArchivePackageExtractor.fileNameFromUrl(
                partResult.url.ifBlank { partUrl },
                fallback = ArchivePackageExtractor.fileNameFromUrl(partUrl, "part_${index + 1}.bin")
            )
            parts.add(ArchivePartInput(partResult.file, name))
            offset += partResult.file.length()
        }

        val workDir = downloader.createTempDir(update.id, "save_archive")
        try {
            val extracted = try {
                ArchivePackageExtractor.extract(
                    parts = parts,
                    workDir = workDir,
                    supportedAbis = Build.SUPPORTED_ABIS.toList()
                )
            } catch (error: ArchiveExtractionException) {
                snackBar.snackBar(message = TextSnack(installExecutor.localizeArchiveError(error.reason))
                )
                return
            }

            when (extracted) {
                is ExtractedPackage.SingleApk -> {
                    val fileName = "${update.packageName}-${update.version}.apk"
                    val ok = runCatching {
                        installer.validateApkFile(extracted.apk, update.packageName, null, 0L)
                        downloadStorage.save(
                            fileName,
                            "application/vnd.android.package-archive",
                            extracted.apk.inputStream(),
                            update.id,
                            installLog,
                            extracted.apk.length()
                        )
                    }.getOrElse {
                        Log.e("InstallViewModel", "Extracted APK save failed", it)
                        false
                    }
                    snackBar.snackBar(message = TextSnack(
                            stringer.get(if (ok) R.string.download_success else R.string.download_failure, fileName)
                        )
                    )
                }
                is ExtractedPackage.SplitArchive -> {
                    val lowName = extracted.archive.name.lowercase()
                    val ext = when {
                        lowName.endsWith(".xapk") -> "xapk"
                        lowName.endsWith(".apkm") -> "apkm"
                        else -> "apks"
                    }
                    val mime = when (ext) {
                        "xapk" -> "application/vnd.android.xapk"
                        "apks" -> "application/vnd.android.apks"
                        else -> "application/octet-stream"
                    }
                    val fileName = "${update.packageName}-${update.version}.$ext"
                    val ok = runCatching {
                        installer.validateSplitPackageFile(extracted.archive, update.packageName)
                        downloadStorage.save(
                            fileName,
                            mime,
                            extracted.archive.inputStream(),
                            update.id,
                            installLog,
                            extracted.archive.length()
                        )
                    }.getOrElse {
                        Log.e("InstallViewModel", "Extracted split archive save failed", it)
                        false
                    }
                    snackBar.snackBar(message = TextSnack(
                            stringer.get(if (ok) R.string.download_success else R.string.download_failure, fileName)
                        )
                    )
                }
                is ExtractedPackage.MultipleApks -> {
                    val fileName = "${update.packageName}-${update.version}.apks"
                    val archive = downloader.createTempFile(update.id, ".apks")
                    val ok = runCatching {
                        installer.validateApkSet(extracted.apks, update.packageName)
                        ZipOutputStream(archive.outputStream().buffered()).use { zip ->
                            extracted.apks.forEach { apk ->
                                zip.putNextEntry(ZipEntry(apk.name))
                                apk.inputStream().use { input -> input.copyTo(zip) }
                                zip.closeEntry()
                            }
                        }
                        downloadStorage.save(
                            fileName,
                            "application/vnd.android.apks",
                            archive.inputStream(),
                            update.id,
                            installLog,
                            archive.length()
                        )
                    }.getOrElse {
                        Log.e("InstallViewModel", "Extracted split APKs save failed", it)
                        false
                    }
                    archive.delete()
                    snackBar.snackBar(message = TextSnack(
                            stringer.get(if (ok) R.string.download_success else R.string.download_failure, fileName)
                        )
                    )
                }
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    protected suspend fun saveStream(
        update: AppUpdate,
        url: String,
        forceSplitPackage: Boolean = false,
        expectedSha256: String? = null,
        expectedSize: Long = 0L,
        requestHeaders: Map<String, String> = emptyMap()
    ) {
        val result = downloader.downloadFileWithSize(
            update.id,
            url,
            installExecutor.progressCallback(update.id, expectedSize),
            requestHeaders
        )
        if (result == null) {
            snackBar.snackBar(message = TextSnack(stringer.get(R.string.download_failure_cant_download)))
            return
        }
        val lowerUrl = result.url.ifBlank { url }.lowercase()
        val detectedSplitPackage = forceSplitPackage || installer.isSplitPackageFile(result.file)
        val ext = when {
            forceSplitPackage -> "xapk"
            lowerUrl.contains(".xapk") -> "xapk"
            lowerUrl.contains(".apks") -> "apks"
            lowerUrl.contains(".apkm") -> "apkm"
            detectedSplitPackage -> "apks"
            else -> "apk"
        }
        val mime = when (ext) {
            "xapk" -> "application/vnd.android.xapk"
            "apks" -> "application/vnd.android.apks"
            "apkm" -> "application/octet-stream"
            else -> "application/vnd.android.package-archive"
        }
        val fileName = "${update.packageName}-${update.version}.$ext"
        val ok = runCatching {
            if (ext == "apk") {
                installer.validateApkFile(result.file, update.packageName, expectedSha256, expectedSize)
            } else {
                installer.validateSplitPackageFile(result.file, update.packageName, expectedSha256, expectedSize)
            }
            downloadStorage.save(
                fileName,
                mime,
                result.file.inputStream(),
                update.id,
                installLog,
                result.file.length()
            )
        }.getOrElse {
            Log.e("InstallViewModel", "Downloaded file validation or storage failed", it)
            false
        }
        if (ok) {
            snackBar.snackBar(message = TextSnack(stringer.get(R.string.download_success, fileName)))
        } else {
            snackBar.snackBar(message = TextSnack(stringer.get(R.string.download_failure, fileName)))
        }
    }

    protected suspend fun savePlayFiles(update: AppUpdate, link: Link.Play) {
        val files = link.getInstallFiles()
        if (files.isEmpty()) return
        if (files.count { it.type == com.aurora.gplayapi.model.AppFile.Type.BASE } != 1) {
            throw Exception("Google Play APK set must contain exactly one base APK")
        }

        if (files.size == 1) {
            val file = files.first()
            val result = downloader.downloadFileWithSize(
                update.id,
                file.url,
                installExecutor.progressCallback(update.id, file.size)
            ) ?: return
            val fileName = "${update.name}_${update.version}.apk"
            installer.validateApkFile(result.file, update.packageName, file.sha256.takeIf { it.isNotBlank() }, file.size.coerceAtLeast(0L))
            if (downloadStorage.save(
                    fileName,
                    "application/vnd.android.package-archive",
                    result.file.inputStream(),
                    update.id,
                    installLog,
                    result.file.length()
                )
            ) {
                snackBar.snackBar(message = TextSnack(stringer.get(R.string.download_success, fileName)))
            } else {
                snackBar.snackBar(message = TextSnack(stringer.get(R.string.download_failure, fileName)))
            }
        } else {
            val totalSize = files.sumOf { it.size }
            val fileName = "${update.name}_${update.version}.apks"
            val archive = downloader.createTempFile(update.id, ".apks")
            val success = try {
                var currentOffset = 0L
                val entryNames = mutableSetOf<String>()
                ZipOutputStream(archive.outputStream().buffered()).use { zip ->
                    files.forEachIndexed { index, file ->
                        currentCoroutineContext().ensureActive()
                        val preferredName = file.name.substringAfterLast('/').ifBlank { "split_$index.apk" }
                        val entryName = if (entryNames.add(preferredName)) {
                            preferredName
                        } else {
                            "${index}_$preferredName"
                        }
                        zip.putNextEntry(ZipEntry(entryName))
                        val result = downloader.downloadFileWithSize(
                            update.id,
                            file.url,
                            installExecutor.progressCallback(
                                id = update.id,
                                expectedTotal = file.size,
                                offset = currentOffset,
                                aggregateTotal = totalSize
                            )
                        )
                            ?: throw Exception("Failed to download ${file.name}")
                        installer.validateApkFile(
                            result.file,
                            update.packageName.takeIf {
                                file.type == com.aurora.gplayapi.model.AppFile.Type.BASE
                            },
                            file.sha256.takeIf { it.isNotBlank() },
                            file.size.coerceAtLeast(0L)
                        )
                        val copied = result.file.inputStream().use { input ->
                            input.copyToAndNotify(zip, update.id, null, totalSize, currentOffset)
                                ?: throw CancellationException("Cancelled")
                        }
                        zip.closeEntry()
                        currentOffset += copied
                    }
                }
                installer.validateSplitPackageFile(archive, update.packageName)
                downloadStorage.save(
                    fileName,
                    "application/octet-stream",
                    archive.inputStream(),
                    update.id,
                    null,
                    archive.length()
                )
            } finally {
                archive.delete()
            }

            if (success) {
                snackBar.snackBar(message = TextSnack(stringer.get(R.string.download_success, fileName)))
            } else {
                snackBar.snackBar(message = TextSnack(stringer.get(R.string.download_failure, fileName)))
            }
        }
    }

    fun cancel(update: AppUpdate) = cancelInstall(update.id)

    abstract fun cancelInstall(id: Int): Job
    protected abstract fun finishInstall(id: Int): Job
    protected abstract fun downloadAndInstall(update: AppUpdate): Job
    protected abstract fun downloadAndRootInstall(update: AppUpdate): Job
    protected abstract fun downloadAndShizukuInstall(update: AppUpdate): Job
}

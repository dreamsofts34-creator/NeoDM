package com.dreamsofts.neodm.automation

import android.content.Context
import android.net.Uri
import com.dreamsofts.neodm.data.DownloadRepository
import com.dreamsofts.neodm.engine.DownloadEngine
import com.dreamsofts.neodm.engine.PublishedFileOps
import com.dreamsofts.neodm.runtime.CredentialStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Hilt bindings for `:automation` (Phase 3, T010).
 *
 * [AutomationModule] stays a plain object (its `MODULE_NAME` const is
 * pinned by [AutomationModuleTest] and the module-set test) — the
 * Hilt wiring lives in this sibling module instead of converting it.
 * The published-file deleter needs a ContentResolver, which only the
 * app process owns: it is built here from the application context
 * (MediaStore delete, on IO — never on the caller's thread).
 */
@Module
@InstallIn(SingletonComponent::class)
object DownloadCommandsModule {

    @Provides
    @Singleton
    fun provideDownloadCommands(
        engine: DownloadEngine,
        repository: DownloadRepository,
        publishedFileOps: PublishedFileOps,
        credentialStore: CredentialStore,
        @ApplicationContext context: Context,
    ): DownloadCommands = DefaultDownloadCommands(
        engine = engine,
        repository = repository,
        publishedFileOps = publishedFileOps,
        credentialStore = credentialStore,
        deletePublishedFile = { uri ->
            withContext(Dispatchers.IO) {
                try {
                    context.contentResolver.delete(Uri.parse(uri), null, null)
                } catch (_: Exception) {
                    // Best-effort: a published file that cannot be
                    // deleted (revoked URI, missing row) must not
                    // fail the remove.
                }
            }
        },
    )
}

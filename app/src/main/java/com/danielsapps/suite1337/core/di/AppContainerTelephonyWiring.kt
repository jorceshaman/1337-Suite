package com.danielsapps.suite1337.core.di

import android.content.Context
import com.danielsapps.suite1337.core.backup.telephony.AndroidTelephonyStoreGateway
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupConfigRepository
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupCoordinator
import com.danielsapps.suite1337.core.backup.telephony.role.TemporarySmsRoleController

/**
 * Lazy DI wiring for SMS, MMS, RCS & Call Log Backup/Restore so `AppContainer.kt` stays compact.
 */
internal class AppContainerTelephonyWiring(
    private val appContext: Context,
    private val host: AppContainer
) {
    val telephonyBackupConfigRepository: TelephonyBackupConfigRepository by lazy {
        TelephonyBackupConfigRepository(
            context = appContext,
            secretVault = host.secretVault
        )
    }

    val temporarySmsRoleController: TemporarySmsRoleController by lazy {
        TemporarySmsRoleController(appContext)
    }

    val telephonyStoreGateway: AndroidTelephonyStoreGateway by lazy {
        AndroidTelephonyStoreGateway(appContext)
    }

    val telephonyBackupCoordinator: TelephonyBackupCoordinator by lazy {
        TelephonyBackupCoordinator(
            context = appContext,
            storeGateway = telephonyStoreGateway,
            configRepository = telephonyBackupConfigRepository,
            mountRegistry = host.mountRegistry,
            archiveManager = host.archiveManager,
            editConversionRegistry = host.unifiedEditConversionRegistry,
            transferRegistry = host.unifiedTransferRegistry,
            notificationController = host.editConversionNotificationController
        )
    }
}

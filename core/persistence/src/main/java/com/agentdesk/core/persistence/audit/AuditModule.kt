package com.agentdesk.core.persistence.audit

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AuditModule {

    @Binds
    @Singleton
    abstract fun bindAuditKeyProvider(
        impl: DefaultAuditKeyProvider
    ): AuditKeyProvider

    @Binds
    @Singleton
    abstract fun bindAuditReceiptSigner(
        impl: AndroidKeyStoreAuditReceiptSigner
    ): AuditReceiptSigner
}

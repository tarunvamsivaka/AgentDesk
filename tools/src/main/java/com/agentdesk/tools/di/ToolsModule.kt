package com.agentdesk.tools.di

import com.agentdesk.core.common.tools.ToolRunner
import com.agentdesk.tools.executor.ToolExecutor
import com.agentdesk.tools.impl.AlarmTimerTool
import com.agentdesk.tools.impl.AppLaunchTool
import com.agentdesk.tools.impl.AudioMemoTool
import com.agentdesk.tools.impl.CalendarEventTool
import com.agentdesk.tools.impl.CommunicationTool
import com.agentdesk.tools.impl.MessageCommitmentTool
import com.agentdesk.tools.impl.MessageSearchTool
import com.agentdesk.tools.impl.MultiDocDiffTool
import com.agentdesk.tools.impl.NotificationReplyTool
import com.agentdesk.tools.impl.PocketDevTool
import com.agentdesk.tools.impl.QuickNoteTool
import com.agentdesk.tools.impl.ReceiptLedgerTool
import com.agentdesk.tools.impl.ScamGuardTool
import com.agentdesk.tools.impl.ScreenshotMemoryTool
import com.agentdesk.tools.impl.SmartOrganizerTool
import com.agentdesk.tools.impl.StudyDigestTool
import com.agentdesk.tools.impl.SystemSettingsTool
import com.agentdesk.tools.impl.VisualQaTool
import com.agentdesk.tools.multimodal.AndroidVoiceAudioEngine
import com.agentdesk.tools.multimodal.DocumentScanProcessor
import com.agentdesk.tools.multimodal.DocumentScannerTool
import com.agentdesk.tools.multimodal.MlKitDocumentScanProcessor
import com.agentdesk.tools.multimodal.VoiceAudioEngine
import com.agentdesk.tools.multimodal.VoiceAudioTool
import com.agentdesk.tools.registry.Tool
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import dagger.multibindings.StringKey
import javax.inject.Singleton

/**
 * Hilt module for the :tools module.
 *
 * Registers concrete [Tool] classes into the tool map consumed by
 * [ToolExecutor], and exposes [ToolExecutor] as the app-wide [ToolRunner]
 * used by CommandGateway.
 */
@Module
@InstallIn(SingletonComponent::class)
object ToolsModule {

    @Provides
    @IntoMap
    @StringKey("open_app")
    fun provideAppLaunchTool(tool: AppLaunchTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("set_alarm")
    fun provideSetAlarmTool(tool: AlarmTimerTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("set_timer")
    fun provideSetTimerTool(tool: AlarmTimerTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("alarm_timer")
    fun provideAlarmTimerTool(tool: AlarmTimerTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("create_calendar_event")
    fun provideCalendarEventTool(tool: CalendarEventTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("calendar_create_event")
    fun provideCalendarCreateEventTool(tool: CalendarEventTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("draft_sms")
    fun provideDraftSmsTool(tool: CommunicationTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("open_dialer")
    fun provideOpenDialerTool(tool: CommunicationTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("draft_email")
    fun provideDraftEmailTool(tool: CommunicationTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("send_email")
    fun provideSendEmailTool(tool: CommunicationTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("communication")
    fun provideCommunicationTool(tool: CommunicationTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("create_note")
    fun provideCreateNoteTool(tool: QuickNoteTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("append_note")
    fun provideAppendNoteTool(tool: QuickNoteTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("search_notes")
    fun provideSearchNotesTool(tool: QuickNoteTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("quick_note")
    fun provideQuickNoteTool(tool: QuickNoteTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("system_settings")
    fun provideSystemSettingsTool(tool: SystemSettingsTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("open_settings")
    fun provideOpenSettingsTool(tool: SystemSettingsTool): Tool = tool

    @Provides
    @Singleton
    fun provideDocumentScanProcessor(
        impl: MlKitDocumentScanProcessor
    ): DocumentScanProcessor = impl

    @Provides
    @IntoMap
    @StringKey("document_scanner")
    fun provideDocumentScannerTool(processor: DocumentScanProcessor): Tool =
        DocumentScannerTool(processor)

    @Provides
    @Singleton
    fun provideVoiceAudioEngine(
        impl: AndroidVoiceAudioEngine
    ): VoiceAudioEngine = impl

    @Provides
    @IntoMap
    @StringKey("voice_audio")
    fun provideVoiceAudioTool(engine: VoiceAudioEngine): Tool =
        VoiceAudioTool(engine)

    @Provides
    @IntoMap
    @StringKey("reply_notification")
    fun provideNotificationReplyTool(tool: NotificationReplyTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("search_messages")
    fun provideMessageSearchTool(tool: MessageSearchTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("scam_check")
    fun provideScamGuardTool(tool: ScamGuardTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("parse_receipt")
    fun provideReceiptLedgerTool(tool: ReceiptLedgerTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("organize_files")
    fun provideSmartOrganizerTool(tool: SmartOrganizerTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("study_digest")
    fun provideStudyDigestTool(tool: StudyDigestTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("audio_digest")
    fun provideAudioMemoTool(tool: AudioMemoTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("extract_commitments")
    fun provideMessageCommitmentTool(tool: MessageCommitmentTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("diff_docs")
    fun provideMultiDocDiffTool(tool: MultiDocDiffTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("visual_qa")
    fun provideVisualQaTool(tool: VisualQaTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("pocket_dev")
    fun providePocketDevTool(tool: PocketDevTool): Tool = tool

    @Provides
    @IntoMap
    @StringKey("search_screenshots")
    fun provideScreenshotMemoryTool(tool: ScreenshotMemoryTool): Tool = tool

    @Provides
    @Singleton
    fun provideToolRunner(executor: ToolExecutor): ToolRunner = executor
}


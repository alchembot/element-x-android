/*
 * Copyright (c) 2026 Element Creations Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

@file:OptIn(ExperimentalCoroutinesApi::class)

package io.element.android.appnav

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.bumble.appyx.core.modality.AncestryInfo
import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.node.node
import com.bumble.appyx.navmodel.backstack.activeElement
import com.bumble.appyx.navmodel.backstack.operation.pop
import com.bumble.appyx.testing.junit4.util.MainDispatcherRule
import com.bumble.appyx.testing.unit.common.helper.parentNodeTestHelper
import com.bumble.appyx.utils.customisations.NodeCustomisationDirectoryImpl
import com.google.common.truth.Truth.assertThat
import io.element.android.appnav.loggedin.LoggedInNode
import io.element.android.appnav.loggedin.LoggedInPresenter
import io.element.android.appnav.loggedin.MediaPreviewConfigMigration
import io.element.android.appnav.loggedin.SendQueues
import io.element.android.appnav.room.RoomFlowNode
import io.element.android.features.callnative.api.NativeCallHost
import io.element.android.features.createroom.test.FakeCreateRoomEntryPoint
import io.element.android.features.enterprise.test.FakeEnterpriseService
import io.element.android.features.enterprise.test.FakeSessionEnterpriseService
import io.element.android.features.ftue.api.FtueEntryPoint
import io.element.android.features.ftue.api.state.FtueState
import io.element.android.features.ftue.test.FakeFtueService
import io.element.android.features.home.api.HomeEntryPoint
import io.element.android.features.joinroom.api.JoinRoomEntryPoint
import io.element.android.features.linknewdevice.api.LinkNewDeviceEntryPoint
import io.element.android.features.location.test.FakeActiveLiveLocationShareManager
import io.element.android.features.location.test.FakeLocationService
import io.element.android.features.networkmonitor.test.FakeNetworkMonitor
import io.element.android.features.preferences.test.FakePreferencesEntryPoint
import io.element.android.features.roomaliasresolver.api.RoomAliasResolverEntryPoint
import io.element.android.features.roomdirectory.api.RoomDirectoryEntryPoint
import io.element.android.features.securebackup.api.SecureBackupEntryPoint
import io.element.android.features.securebackup.api.SecureBackupRecoveryKeyEntryPoint
import io.element.android.features.startchat.api.StartChatEntryPoint
import io.element.android.features.userprofile.api.UserProfileEntryPoint
import io.element.android.features.verifysession.api.IncomingVerificationEntryPoint
import io.element.android.libraries.architecture.AssistedNodeFactory
import io.element.android.libraries.designsystem.utils.snackbar.SnackbarDispatcher
import io.element.android.libraries.featureflag.test.FakeFeatureFlagService
import io.element.android.libraries.matrix.api.core.FlowId
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrix.api.room.RoomMembershipObserver
import io.element.android.libraries.matrix.api.user.MatrixUser
import io.element.android.libraries.matrix.api.verification.SessionVerificationRequestDetails
import io.element.android.libraries.matrix.api.verification.VerificationRequest
import io.element.android.libraries.matrix.test.A_DEVICE_ID
import io.element.android.libraries.matrix.test.A_ROOM_ID
import io.element.android.libraries.matrix.test.A_USER_ID_2
import io.element.android.libraries.matrix.test.FakeMatrixClient
import io.element.android.libraries.matrix.test.core.aBuildMeta
import io.element.android.libraries.matrix.test.encryption.FakeEncryptionService
import io.element.android.libraries.matrix.test.media.FakeMediaPreviewService
import io.element.android.libraries.matrix.test.sync.FakeSyncService
import io.element.android.libraries.matrix.test.verification.FakeSessionVerificationService
import io.element.android.libraries.permissions.test.FakeLocalNetworkPermissionAdvisor
import io.element.android.libraries.permissions.test.FakePermissionsPresenterFactory
import io.element.android.libraries.preferences.test.InMemoryAppPreferencesStore
import io.element.android.libraries.push.test.FakePushService
import io.element.android.libraries.push.test.notifications.FakeNotificationCleaner
import io.element.android.libraries.push.test.notifications.conversations.FakeNotificationConversationService
import io.element.android.services.analytics.api.watchers.AnalyticsRoomListStateWatcher
import io.element.android.services.analytics.test.FakeAnalyticsService
import io.element.android.services.appnavstate.test.FakeAppNavigationStateService
import io.element.android.tests.testutils.lambda.lambdaError
import io.element.android.tests.testutils.node.FakeNodeFactoriesBindings
import io.element.android.tests.testutils.node.FakeParentNode
import io.element.android.tests.testutils.robolectric.RobolectricTest
import io.element.android.tests.testutils.testCoroutineDispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

class LoggedInFlowNodeTest : RobolectricTest() {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `an incoming verification request stays displayed when the room list then opens a room`() = runTest {
        // The callback is what the room list uses to open a room once its invite has been accepted
        lateinit var homeCallback: HomeEntryPoint.Callback
        val loggedInFlowNode = createLoggedInFlowNode(
            homeEntryPoint = object : HomeEntryPoint {
                override fun createNode(parentNode: Node, buildContext: BuildContext, callback: HomeEntryPoint.Callback): Node {
                    homeCallback = callback
                    return node(buildContext) {}
                }
            },
        )
        loggedInFlowNode.parentNodeTestHelper()
        runCurrent()
        assertThat(loggedInFlowNode.backstack.activeElement).isEqualTo(LoggedInFlowNode.NavTarget.Home)
        // The invite is accepted: the request sent in the room is received before the room is opened
        val request = anIncomingUserVerificationRequest()
        loggedInFlowNode.onIncomingVerificationRequest(request)
        runCurrent()
        val requestNavTarget = LoggedInFlowNode.NavTarget.IncomingVerificationRequest(request)
        assertThat(loggedInFlowNode.backstack.activeElement).isEqualTo(requestNavTarget)
        homeCallback.navigateToRoom(roomId = A_ROOM_ID, eventId = null, joinedRoom = null)
        runCurrent()
        assertThat(loggedInFlowNode.backstack.activeElement).isEqualTo(requestNavTarget)
        // The room is displayed once the user is done with the request
        loggedInFlowNode.backstack.pop()
        assertThat(loggedInFlowNode.backstack.activeElement).isInstanceOf(LoggedInFlowNode.NavTarget.Room::class.java)
    }

    private fun anIncomingUserVerificationRequest() = VerificationRequest.Incoming.User(
        details = SessionVerificationRequestDetails(
            senderProfile = MatrixUser(A_USER_ID_2),
            flowId = FlowId("aFlowId"),
            deviceId = A_DEVICE_ID,
            deviceDisplayName = null,
            firstSeenTimestamp = 0L,
        )
    )

    private fun TestScope.createLoggedInFlowNode(
        homeEntryPoint: HomeEntryPoint,
    ): LoggedInFlowNode {
        val matrixClient = FakeMatrixClient(
            getMaxUploadSizeResult = { Result.success(0) },
        ).apply {
            // The room is never loaded
            getRoomInfoFlowLambda = { emptyFlow() }
        }
        val syncService = FakeSyncService()
        val appPreferencesStore = InMemoryAppPreferencesStore()
        val parentNode = FakeParentNode(
            graph = FakeNodeFactoriesBindings(
                mapOf(
                    RoomFlowNode::class to AssistedNodeFactory { buildContext, plugins ->
                        RoomFlowNode(
                            buildContext = buildContext,
                            plugins = plugins,
                            client = matrixClient,
                            joinRoomEntryPoint = object : JoinRoomEntryPoint {
                                override fun createNode(parentNode: Node, buildContext: BuildContext, inputs: JoinRoomEntryPoint.Inputs): Node = lambdaError()
                            },
                            roomAliasResolverEntryPoint = object : RoomAliasResolverEntryPoint {
                                override fun createNode(
                                    parentNode: Node,
                                    buildContext: BuildContext,
                                    params: RoomAliasResolverEntryPoint.Params,
                                    callback: RoomAliasResolverEntryPoint.Callback,
                                ): Node = lambdaError()
                            },
                            membershipObserver = RoomMembershipObserver(),
                            analyticsService = FakeAnalyticsService(),
                        )
                    },
                    LoggedInNode::class to AssistedNodeFactory { buildContext, plugins ->
                        LoggedInNode(
                            buildContext = buildContext,
                            plugins = plugins,
                            loggedInPresenter = LoggedInPresenter(
                                matrixClient = matrixClient,
                                syncService = syncService,
                                pushService = FakePushService(),
                                sessionVerificationService = FakeSessionVerificationService(),
                                analyticsService = FakeAnalyticsService(),
                                encryptionService = FakeEncryptionService(),
                                networkMonitor = FakeNetworkMonitor(),
                                localNetworkPermissionAdvisor = FakeLocalNetworkPermissionAdvisor(),
                                permissionsPresenterFactory = FakePermissionsPresenterFactory(),
                            ),
                        )
                    },
                )
            )
        )
        val callback = object : LoggedInFlowNode.Callback {
            override fun navigateToBugReport() = lambdaError()
            override fun navigateToAddAccount() = lambdaError()
            override fun navigateToSession(sessionId: SessionId) = lambdaError()
        }
        return LoggedInFlowNode(
            buildContext = BuildContext(
                ancestryInfo = AncestryInfo.Child(anchor = parentNode),
                savedStateMap = null,
                customisations = NodeCustomisationDirectoryImpl(),
            ),
            plugins = listOf(callback),
            homeEntryPoint = homeEntryPoint,
            preferencesEntryPoint = FakePreferencesEntryPoint(),
            startChatEntryPoint = object : StartChatEntryPoint {
                override fun createNode(parentNode: Node, buildContext: BuildContext, callback: StartChatEntryPoint.Callback): Node = lambdaError()
            },
            appNavigationStateService = FakeAppNavigationStateService(),
            secureBackupEntryPoint = object : SecureBackupEntryPoint {
                override fun createNode(
                    parentNode: Node,
                    buildContext: BuildContext,
                    params: SecureBackupEntryPoint.Params,
                    callback: SecureBackupEntryPoint.Callback,
                ): Node = lambdaError()
            },
            secureBackupRecoveryKeyEntryPoint = object : SecureBackupRecoveryKeyEntryPoint {
                override fun createNode(
                    parentNode: Node,
                    buildContext: BuildContext,
                    inputs: SecureBackupRecoveryKeyEntryPoint.Inputs,
                    callback: SecureBackupRecoveryKeyEntryPoint.Callback,
                ): Node = lambdaError()
            },
            userProfileEntryPoint = object : UserProfileEntryPoint {
                override fun createNode(
                    parentNode: Node,
                    buildContext: BuildContext,
                    params: UserProfileEntryPoint.Params,
                    callback: UserProfileEntryPoint.Callback,
                ): Node = lambdaError()
            },
            ftueEntryPoint = object : FtueEntryPoint {
                override fun createNode(parentNode: Node, buildContext: BuildContext): Node = lambdaError()
            },
            linkNewDeviceEntryPoint = object : LinkNewDeviceEntryPoint {
                override fun createNode(parentNode: Node, buildContext: BuildContext, callback: LinkNewDeviceEntryPoint.Callback): Node = lambdaError()
            },
            sessionCoroutineScope = backgroundScope,
            ftueService = FakeFtueService().apply { state.value = FtueState.Complete },
            roomDirectoryEntryPoint = object : RoomDirectoryEntryPoint {
                override fun createNode(parentNode: Node, buildContext: BuildContext, callback: RoomDirectoryEntryPoint.Callback): Node = lambdaError()
            },
            matrixClient = matrixClient,
            sendingQueue = SendQueues(matrixClient, syncService),
            nativeCallHost = object : NativeCallHost {
                @Composable
                override fun Render(modifier: Modifier, content: @Composable (Modifier) -> Unit) = content(modifier)
            },
            incomingVerificationEntryPoint = object : IncomingVerificationEntryPoint {
                override fun createNode(
                    parentNode: Node,
                    buildContext: BuildContext,
                    params: IncomingVerificationEntryPoint.Params,
                    callback: IncomingVerificationEntryPoint.Callback,
                ): Node = node(buildContext) {}
            },
            mediaPreviewConfigMigration = MediaPreviewConfigMigration(FakeMediaPreviewService(), appPreferencesStore, backgroundScope),
            sessionEnterpriseService = FakeSessionEnterpriseService(),
            networkMonitor = FakeNetworkMonitor(),
            notificationConversationService = FakeNotificationConversationService(),
            syncService = syncService,
            enterpriseService = FakeEnterpriseService(),
            appPreferencesStore = appPreferencesStore,
            featureFlagService = FakeFeatureFlagService(),
            buildMeta = aBuildMeta(),
            snackbarDispatcher = SnackbarDispatcher(),
            analyticsService = FakeAnalyticsService(),
            analyticsRoomListStateWatcher = object : AnalyticsRoomListStateWatcher {
                override fun start() = Unit
                override fun stop() = Unit
            },
            createRoomEntryPoint = FakeCreateRoomEntryPoint(),
            activeLiveLocationShareManager = FakeActiveLiveLocationShareManager(setupLambda = {}),
            locationService = FakeLocationService(),
            loggedInEventProcessorFactory = object : LoggedInEventProcessor.Factory {
                override fun create(snackbarDispatcher: SnackbarDispatcher) = LoggedInEventProcessor(
                    snackbarDispatcher = snackbarDispatcher,
                    roomMembershipObserver = RoomMembershipObserver(),
                    matrixClient = matrixClient,
                    notificationCleaner = FakeNotificationCleaner(),
                    dispatchers = testCoroutineDispatchers(),
                )
            },
        )
    }
}

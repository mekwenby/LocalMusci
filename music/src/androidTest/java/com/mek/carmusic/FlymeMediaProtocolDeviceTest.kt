package com.mek.carmusic

import android.net.Uri
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises real Android Parcel/Binder boundaries; these are not Flyme hardware tests. */
@RunWith(AndroidJUnit4::class)
class FlymeMediaProtocolDeviceTest {
    private val ownPackage = "com.mek.carmusic"

    @Test fun nativeFrameworkRegistersOwnIdentityAndPublishesStateProgressAndSources() {
        val target = MediaEndpoint()
        val framework = FrameworkEndpoint(target)
        val protocol = FlymeMediaProtocol(ownPackage, sample()) { true }
        assertTrue(protocol.obtainAndRegister(framework))
        assertEquals(ownPackage, target.packageName)
        assertEquals("NoParam", framework.parameters["getMainBinder"])
        assertEquals(ownPackage, framework.parameters["registerEx"])
        assertEquals("0", framework.parameters["updateZoneId"])
        val request = JSONObject(framework.parameters.getValue("registerClientWithRequest"))
        assertEquals(ownPackage, request.getString("packageName"))
        assertEquals(0, request.getInt("displayId"))
        assertTrue(protocol.extensionAvailable)
        protocol.updateSources()
        assertArrayEquals(intArrayOf(6), target.sources)
        assertArrayEquals(intArrayOf(0, 2), target.capabilities)
        assertEquals(6, target.source)
        assertArrayEquals(intArrayOf(6), query(target.client!!, 11, FlymeMediaProtocol.CLIENT_DESCRIPTOR) { createIntArray() })
        assertEquals(6, query(target.client!!, 12, FlymeMediaProtocol.CLIENT_DESCRIPTOR) { readInt() })
        assertTrue(protocol.requestPlay())
        assertTrue(protocol.updateState())
        protocol.updateProgress()
        assertEquals(32123L, target.progress)
        assertNotNull(target.info)
        assertEquals(6, query(target.info!!, 9, FlymeMediaProtocol.PLAYBACK_DESCRIPTOR) { readInt() })
        protocol.unregister()
        assertFalse(protocol.registered)
        assertTrue(target.transactions.contains(4))
    }

    @Test fun legacyPoolReceivesTruePidUidAndOwnPackageOnly() {
        val target = MediaEndpoint()
        var identity: List<Any?> = emptyList()
        val pool = object : Binder() {
            init { attachInterface(null, FlymeMediaProtocol.POOL_DESCRIPTOR) }
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                assertEquals(2, code)
                data.enforceInterface(FlymeMediaProtocol.POOL_DESCRIPTOR)
                identity = listOf(data.readInt(), data.readInt(), data.readString(), data.readString())
                reply!!.writeNoException()
                reply.writeStrongBinder(target)
                return true
            }
        }
        val protocol = FlymeMediaProtocol(ownPackage, sample()) { true }
        assertTrue(protocol.obtainAndRegister(pool))
        assertEquals(listOf(Process.myPid(), Process.myUid(), ownPackage, "mediacenter"), identity)
        assertFalse(protocol.extensionAvailable)
        protocol.unregister()
    }

    @Test fun unavailableExtensionDoesNotSkipIndependentDisplayRegistration() {
        val target = MediaEndpoint()
        val framework = FrameworkEndpoint(target, extensionData = "")
        val protocol = FlymeMediaProtocol(ownPackage, sample()) { true }
        assertTrue(protocol.obtainAndRegister(framework))
        assertFalse(protocol.extensionAvailable)
        assertTrue(framework.parameters.containsKey("registerClientWithRequest"))
        protocol.unregister()
    }

    @Test fun explicitFalseExtensionIsNotReportedAsAvailable() {
        val target = MediaEndpoint()
        val framework = FrameworkEndpoint(target, extensionData = "false")
        val protocol = FlymeMediaProtocol(ownPackage, sample()) { true }
        assertTrue(protocol.obtainAndRegister(framework))
        assertFalse(protocol.extensionAvailable)
        assertTrue(protocol.registered)
        assertTrue(framework.parameters.containsKey("registerClientWithRequest"))
        assertTrue(protocol.requestPlay())
        protocol.unregister()
    }

    @Test fun realVehicleStyleResponsesKeepControlsAndExposeInnerFailureReason() {
        val target = MediaEndpoint()
        val framework = FrameworkEndpoint(target, extensionData = "",
            serviceStatus = mapOf("updateZoneId" to 402, "registerEx" to 200, "registerClientWithRequest" to 402),
            methodData = mapOf("updateZoneId" to "", "registerClientWithRequest" to ""),
            serviceMessages = mapOf("registerClientWithRequest" to
                "Unsupported method\nregisterClientWithRequest; token=private-token; path=/data/private/config; https://example.invalid/private"))
        val protocol = FlymeMediaProtocol(ownPackage, sample()) { true }
        assertTrue(protocol.obtainAndRegister(framework))
        assertTrue("An empty 200/200 response acknowledges extension registration", protocol.extensionAvailable)
        assertTrue(protocol.registrationDetails.contains("外层 200 / 服务 402"))
        assertTrue(protocol.registrationDetails.contains("Unsupported method registerClientWithRequest"))
        assertFalse(protocol.registrationDetails.contains("private-token"))
        assertFalse(protocol.registrationDetails.contains("/data/private"))
        assertFalse(protocol.registrationDetails.contains("example.invalid"))
        assertEquals(1, query(target.client!!, 3, FlymeMediaProtocol.CLIENT_DESCRIPTOR) { readInt() })
        assertTrue(protocol.requestPlay())
        assertTrue(protocol.updateState())
        assertFalse(framework.usedLegacy)
        protocol.unregister()
    }

    @Test fun failedServiceStatusCannotBecomeAcceptedBecausePayloadIsTruthy() {
        for (innerStatus in listOf(402, 403, 500)) {
            val target = MediaEndpoint()
            val framework = FrameworkEndpoint(target, extensionData = "true",
                serviceStatus = mapOf("registerEx" to innerStatus))
            val protocol = FlymeMediaProtocol(ownPackage, sample()) { true }
            assertTrue(protocol.obtainAndRegister(framework))
            assertFalse(protocol.extensionAvailable)
            assertTrue(protocol.registered)
            protocol.unregister()
        }
    }

    @Test fun focusQueryReadsActualOwnerWithoutChangingPlaybackOrClaimingFocus() {
        val target = MediaEndpoint(focusOwner = "com.vehicle.othermusic")
        val protocol = FlymeMediaProtocol(ownPackage, sample()) { true }
        protocol.obtainAndRegister(target)
        val previous = target.transactions.toList()
        protocol.refreshRoutingDiagnostics()
        assertEquals(previous + 42, target.transactions)
        assertTrue(protocol.routingDetails.contains("com.vehicle.othermusic"))
        assertFalse(protocol.routingDetails.contains("本地音乐（"))
        target.focusOwner = ownPackage
        protocol.refreshRoutingDiagnostics()
        assertTrue(protocol.routingDetails.contains("本地音乐（$ownPackage）"))
        assertTrue(protocol.routingDetails.contains("不等同于仪表"))
        protocol.unregister()
    }

    @Test fun unsupportedFocusQueryIsNotRepeatedAndDoesNotBreakControls() {
        val target = MediaEndpoint(focusSupported = false)
        val protocol = FlymeMediaProtocol(ownPackage, sample()) { true }
        protocol.obtainAndRegister(target)
        protocol.refreshRoutingDiagnostics()
        protocol.refreshRoutingDiagnostics()
        assertEquals(1, target.transactions.count { it == 42 })
        assertTrue(protocol.routingDetails.contains("查询不可用"))
        assertTrue(protocol.requestPlay())
        assertTrue(protocol.updateState())
        assertEquals(1, query(target.client!!, 2, FlymeMediaProtocol.CLIENT_DESCRIPTOR) { readInt() })
        protocol.unregister()
        protocol.obtainAndRegister(target)
        protocol.refreshRoutingDiagnostics()
        assertEquals(2, target.transactions.count { it == 42 })
        protocol.unregister()
    }

    @Test fun rejectedDisplayRegistrationPreservesBaseControlsAndShowsItsResponse() {
        val target = MediaEndpoint()
        val framework = FrameworkEndpoint(target, methodData = mapOf("registerClientWithRequest" to "false"))
        val received = mutableListOf<FlymeMediaCommand>()
        val protocol = FlymeMediaProtocol(ownPackage, sample()) { received.add(it); true }
        assertTrue(protocol.obtainAndRegister(framework))
        assertTrue(protocol.registered)
        assertTrue(protocol.registrationDetails.contains("明确返回否"))
        assertEquals(1, query(target.client!!, 3, FlymeMediaProtocol.CLIENT_DESCRIPTOR) { readInt() })
        assertEquals(FlymeMediaCommand.Kind.NEXT, received.single().kind)
        assertTrue(protocol.updateState())
        protocol.unregister()
    }

    @Test fun deniedDisplayRegistrationIsVisibleWithoutRetryingOrInvalidatingBaseToken() {
        val target = MediaEndpoint()
        val framework = FrameworkEndpoint(target, methodStatus = mapOf("registerClientWithRequest" to 403))
        val protocol = FlymeMediaProtocol(ownPackage, sample()) { true }
        assertTrue(protocol.obtainAndRegister(framework))
        assertTrue(protocol.registered)
        assertTrue(protocol.registrationDetails.contains("403"))
        assertFalse(framework.usedLegacy)
        assertEquals(1, target.transactions.count { it == 19 })
        assertEquals(1, query(target.client!!, 2, FlymeMediaProtocol.CLIENT_DESCRIPTOR) { readInt() })
        protocol.unregister()
    }

    @Test fun metadataSelectedLegacyModuleUsesEasTransactionEightDirectly() {
        val target = MediaEndpoint()
        var identity: List<Any?> = emptyList()
        val framework = object : Binder() {
            init { attachInterface(null, FlymeMediaProtocol.EAS_DESCRIPTOR) }
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                assertEquals("Legacy module must not send native framework messages", 8, code)
                data.enforceInterface(FlymeMediaProtocol.EAS_DESCRIPTOR)
                identity = listOf(data.readInt(), data.readInt(), data.readString(), data.readString())
                reply!!.writeNoException()
                reply.writeStrongBinder(target)
                return true
            }
        }
        val protocol = FlymeMediaProtocol(ownPackage, sample()) { true }
        assertTrue(protocol.obtainAndRegister(framework, nativeEas = false))
        assertEquals(listOf(Process.myPid(), Process.myUid(), ownPackage, "mediacenter"), identity)
        assertFalse(protocol.extensionAvailable)
        protocol.unregister()
    }

    @Test fun deniedFrameworkNeverFallsBackToLegacyOrRegisters() {
        val target = MediaEndpoint()
        val framework = FrameworkEndpoint(target, status = 403)
        val protocol = FlymeMediaProtocol(ownPackage, sample()) { true }
        val failure = runCatching { protocol.obtainAndRegister(framework) }.exceptionOrNull()
        assertNotNull(failure)
        assertTrue(failure!!.message.orEmpty().contains("403"))
        assertTrue(target.transactions.isEmpty())
        assertFalse(protocol.registered)
        assertFalse(framework.usedLegacy)
    }

    @Test fun nativeCallbacksDecodeControlsAndSeekWithoutInventingListPlayback() {
        val received = mutableListOf<FlymeMediaCommand>()
        val target = MediaEndpoint()
        val framework = FrameworkEndpoint(target)
        val protocol = FlymeMediaProtocol(ownPackage, sample()) { received.add(it); true }
        protocol.obtainAndRegister(framework)
        val client = target.client!!
        assertEquals(1, query(client, 3, FlymeMediaProtocol.CLIENT_DESCRIPTOR) { readInt() })
        query(client, 7, FlymeMediaProtocol.CLIENT_DESCRIPTOR, { writeInt(2) }) { readInt() }
        query(client, 17, FlymeMediaProtocol.CLIENT_DESCRIPTOR, { writeInt(0); writeString("other") }) { readInt() }
        query(client, 25, FlymeMediaProtocol.CLIENT_DESCRIPTOR, { writeString("other.player") }) { Unit }
        val previousCount = received.size
        assertEquals(0, query(client, 30, FlymeMediaProtocol.CLIENT_DESCRIPTOR, { writeInt(99) }) { readInt() })
        assertEquals(0, query(client, 31, FlymeMediaProtocol.CLIENT_DESCRIPTOR, { writeInt(99) }) { readInt() })
        assertEquals(previousCount, received.size)
        query(framework.extendedClient!!, 1, FlymeMediaProtocol.EX_DESCRIPTOR, {
            writeInt(5); writeString("seek"); writeString("{\"progress\":65432}"); writeStrongBinder(null)
        }) { readString() }
        assertEquals(listOf(
            FlymeMediaCommand.Kind.NEXT, FlymeMediaCommand.Kind.MODE,
            FlymeMediaCommand.Kind.SOURCE_CHANGED, FlymeMediaCommand.Kind.FOCUS_CHANGED,
            FlymeMediaCommand.Kind.SEEK,
        ), received.map { it.kind })
        assertEquals(2, received[1].value)
        assertEquals("other.player", received[3].mediaId)
        assertEquals(65432L, received.last().positionMs)
        query(framework.extendedClient!!, 1, FlymeMediaProtocol.EX_DESCRIPTOR, {
            writeInt(5); writeString("seek"); writeString("{\"progress\":-1}"); writeStrongBinder(null)
        }) { readString() }
        assertEquals(5, received.size)
        protocol.unregister()
    }

    @Test fun callbackQueriesSeeLatestMetadataAndNeverExposeFileArtwork() {
        val target = MediaEndpoint()
        val protocol = FlymeMediaProtocol(ownPackage, sample()) { true }
        protocol.obtainAndRegister(target)
        val info = query(target.client!!, 10, FlymeMediaProtocol.CLIENT_DESCRIPTOR) { readStrongBinder() }!!
        assertEquals("晚风", query(info, 2, FlymeMediaProtocol.PLAYBACK_DESCRIPTOR) { readString() })
        assertEquals(192000L, query(info, 7, FlymeMediaProtocol.PLAYBACK_DESCRIPTOR) { readLong() })
        assertEquals(6, query(info, 9, FlymeMediaProtocol.PLAYBACK_DESCRIPTOR) { readInt() })
        assertEquals(ownPackage, query(info, 27, FlymeMediaProtocol.PLAYBACK_DESCRIPTOR) { readString() })
        assertEquals(sample().artworkUri, query(info, 16, FlymeMediaProtocol.PLAYBACK_DESCRIPTOR) {
            if (readInt() == 0) null else Uri.CREATOR.createFromParcel(this)
        })
        protocol.snapshot = sample().copy(title = "沿途", positionMs = 70000, artworkUri = Uri.parse("file:///data/private/cover.jpg"))
        assertEquals("沿途", query(info, 2, FlymeMediaProtocol.PLAYBACK_DESCRIPTOR) { readString() })
        assertEquals(70000L, query(target.client!!, 13, FlymeMediaProtocol.CLIENT_DESCRIPTOR) { readLong() })
        assertEquals(0, query(info, 16, FlymeMediaProtocol.PLAYBACK_DESCRIPTOR) { readInt() })
        protocol.updateCurrentSource()
        assertEquals(6, target.source)
        assertEquals(6, query(info, 9, FlymeMediaProtocol.PLAYBACK_DESCRIPTOR) { readInt() })
        protocol.unregister()
    }

    @Test fun diagnosticsCountActualBinderQueriesSeparatelyFromSuccessfulPushes() {
        val target = MediaEndpoint()
        val protocol = FlymeMediaProtocol(ownPackage, sample()) { true }
        protocol.obtainAndRegister(target)
        assertTrue(protocol.updateState())
        protocol.updateProgress()
        assertTrue(protocol.readDetails.contains("歌曲 0"))
        assertTrue(protocol.readDetails.contains("封面地址 0"))
        assertTrue(protocol.readDetails.contains("尚未收到媒体数据读取"))
        val info = query(target.client!!, 10, FlymeMediaProtocol.CLIENT_DESCRIPTOR) { readStrongBinder() }!!
        query(info, 2, FlymeMediaProtocol.PLAYBACK_DESCRIPTOR) { readString() }
        query(info, 2, FlymeMediaProtocol.PLAYBACK_DESCRIPTOR) { readString() }
        query(info, 7, FlymeMediaProtocol.PLAYBACK_DESCRIPTOR) { readLong() }
        query(info, 27, FlymeMediaProtocol.PLAYBACK_DESCRIPTOR) { readString() }
        query(info, 16, FlymeMediaProtocol.PLAYBACK_DESCRIPTOR) {
            if (readInt() == 0) null else Uri.CREATOR.createFromParcel(this)
        }
        query(target.client!!, 13, FlymeMediaProtocol.CLIENT_DESCRIPTOR) { readLong() }
        val details = protocol.readDetails
        assertTrue(details.contains("歌曲 2"))
        assertTrue(details.contains("时长 1"))
        assertTrue(details.contains("封面地址 1"))
        assertTrue(details.contains("包名 1"))
        assertTrue(details.contains("播放信息 1"))
        assertTrue(details.contains("查询进度 1"))
        // The local test transport reports this process; it does not establish cluster rendering.
        assertTrue(details.contains("UID ${Process.myUid()}"))
        protocol.unregister()
    }

    @Test fun emptyQueueClearsMetadataInsteadOfPublishingPhantomTrack() {
        val target = MediaEndpoint()
        val protocol = FlymeMediaProtocol(ownPackage, sample()) { true }
        protocol.obtainAndRegister(target)
        protocol.updateState()
        assertNotNull(target.info)
        protocol.snapshot = FlymeMediaSnapshot()
        assertNull(query(target.client!!, 10, FlymeMediaProtocol.CLIENT_DESCRIPTOR) { readStrongBinder() })
        protocol.updateState()
        assertNull(target.info)
        protocol.unregister()
    }

    @Test fun outgoingBinderOperationsRejectMainThread() {
        var failure: Throwable? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            failure = runCatching { FlymeMediaProtocol(ownPackage) { true }.obtainAndRegister(MediaEndpoint()) }.exceptionOrNull()
        }
        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message.orEmpty().contains("worker"))
    }

    private fun sample() = FlymeMediaSnapshot(
        title = "晚风", artist = "林间", album = "沿途", durationMs = 192000,
        positionMs = 32123, playbackStatus = 1,
        artworkUri = Uri.parse("content://com.mek.carmusic.artwork/cover/1"),
        uuid = "track-1", hasTrack = true,
    )

    private class MediaEndpoint(
        var focusOwner: String? = "com.mek.carmusic",
        private val focusSupported: Boolean = true,
    ) : Binder() {
        val transactions = mutableListOf<Int>()
        private val token = Binder()
        var client: IBinder? = null
        var info: IBinder? = null
        var packageName: String? = null
        var sources: IntArray? = null
        var capabilities: IntArray? = null
        var source: Int = -1
        var progress: Long = -1
        init { attachInterface(null, FlymeMediaProtocol.MEDIA_DESCRIPTOR) }
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface(FlymeMediaProtocol.MEDIA_DESCRIPTOR)
            transactions.add(code)
            val out = reply!!
            when (code) {
                19 -> {
                    packageName = data.readString()
                    client = data.readStrongBinder()
                    assertEquals(FlymeMediaProtocol.CLIENT_DESCRIPTOR, client!!.interfaceDescriptor)
                    out.writeNoException(); out.writeStrongBinder(token)
                }
                4, 5 -> {
                    assertEquals(token, data.readStrongBinder())
                    out.writeNoException(); out.writeInt(1)
                }
                6 -> {
                    assertEquals(token, data.readStrongBinder())
                    info = data.readStrongBinder()
                    out.writeNoException(); out.writeInt(1)
                }
                7 -> { assertEquals(token, data.readStrongBinder()); sources = data.createIntArray(); out.writeNoException() }
                8 -> { assertEquals(token, data.readStrongBinder()); source = data.readInt(); out.writeNoException() }
                10 -> { assertEquals(token, data.readStrongBinder()); progress = data.readLong(); out.writeNoException() }
                30 -> { assertEquals(token, data.readStrongBinder()); capabilities = data.createIntArray(); out.writeNoException() }
                42 -> {
                    assertEquals(token, data.readStrongBinder())
                    if (!focusSupported) return false
                    out.writeNoException(); out.writeString(focusOwner)
                }
                else -> return false
            }
            assertEquals("Unexpected trailing transaction data", 0, data.dataAvail())
            return true
        }
    }

    private class FrameworkEndpoint(
        private val target: IBinder,
        private val status: Int = 200,
        private val extensionData: String = "true",
        private val methodStatus: Map<String, Int> = emptyMap(),
        private val methodData: Map<String, String> = emptyMap(),
        private val serviceStatus: Map<String, Int> = emptyMap(),
        private val serviceMessages: Map<String, String> = emptyMap(),
    ) : Binder() {
        val parameters = mutableMapOf<String, String>()
        var extendedClient: IBinder? = null
        var usedLegacy = false
        init { attachInterface(null, FlymeMediaProtocol.EAS_DESCRIPTOR) }
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface(FlymeMediaProtocol.EAS_DESCRIPTOR)
            if (code == 8) { usedLegacy = true; fail("A denied framework must not use legacy lookup") }
            assertTrue(code == 4 || code == 6)
            assertEquals(1, data.readInt())
            assertEquals("mediacenter", data.readString())
            assertEquals("MediaCenterAPI", data.readString())
            val method = data.readString()!!
            parameters[method] = data.createByteArray()!!.toString(Charsets.UTF_8)
            assertArrayEquals(byteArrayOf(), data.createByteArray())
            if (code == 6) {
                val callback = data.readStrongBinder()
                if (method == "registerEx") extendedClient = callback
            }
            assertEquals(0, data.dataAvail())
            val out = reply!!
            out.writeNoException()
            out.writeInt(1)
            val responseStatus = methodStatus[method] ?: status
            out.writeInt(responseStatus); out.writeString("status"); out.writeByteArray(byteArrayOf())
            out.writeString("com.ecarx.sdk.openapi.msg.SupportServiceRetMessage")
            out.writeInt(serviceStatus[method] ?: if (responseStatus == 200) 0 else responseStatus)
            out.writeString(serviceMessages[method] ?: "service status"); out.writeByteArray((methodData[method] ?: if (method == "registerEx") extensionData else "ok").toByteArray())
            out.writeStrongBinder(if (method == "getMainBinder" && status == 200) target else null)
            return true
        }
    }

    private fun <T> query(target: IBinder, code: Int, descriptor: String, write: Parcel.() -> Unit = {}, read: Parcel.() -> T): T {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(descriptor)
            data.write()
            assertTrue(target.transact(code, data, reply, 0))
            reply.readException()
            return reply.read()
        } finally { data.recycle(); reply.recycle() }
    }
}

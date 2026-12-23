/*
 * Copyright (c) 2015-present Snowplow Analytics Ltd. All rights reserved.
 *
 * This program is licensed to you under the Apache License Version 2.0,
 * and you may not use this file except in compliance with the Apache License Version 2.0.
 * You may obtain a copy of the Apache License Version 2.0 at http://www.apache.org/licenses/LICENSE-2.0.
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the Apache License Version 2.0 is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the Apache License Version 2.0 for the specific language governing permissions and limitations there under.
 */
package com.snowplowanalytics.snowplow.event

import android.content.Context
import android.os.Bundle
import android.os.RemoteException
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerStateListener
import com.android.installreferrer.api.ReferrerDetails
import com.snowplowanalytics.core.emitter.Executor
import com.snowplowanalytics.core.tracker.ApplicationInstallEvent
import com.snowplowanalytics.core.tracker.InstallReferrerDetails
import com.snowplowanalytics.core.tracker.ReferrerConnection
import com.snowplowanalytics.snowplow.Snowplow
import com.snowplowanalytics.snowplow.Snowplow.createTracker
import com.snowplowanalytics.snowplow.configuration.*
import com.snowplowanalytics.snowplow.controller.TrackerController
import com.snowplowanalytics.snowplow.network.HttpMethod
import com.snowplowanalytics.snowplow.tracker.MockNetworkConnection
import org.junit.After
import org.junit.Assert
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ApplicationInstallEventTest {

    @Before
    fun setUp() {
        cleanSharedPreferences()
        Executor.shutdown()
        ApplicationInstallEvent.resetForTesting()
    }

    @After
    fun tearDown() {
        ApplicationInstallEvent.resetForTesting()
    }

    // Tests
    @Test
    fun testStartsOneInstallTrackingRunWhenTrackersAreCreatedTogether() {
        // the referrer callback is held back, so INSTALLED_BEFORE isn't saved
        // while the second tracker checks whether this is a new install
        val fetchCount = AtomicInteger(0)
        val pendingCallbacks = CopyOnWriteArrayList<(InstallReferrerDetails?) -> Unit>()
        ApplicationInstallEvent.fetchReferrer = { _, callback ->
            fetchCount.incrementAndGet()
            pendingCallbacks.add(callback)
        }

        ApplicationInstallEvent.trackIfFirstLaunch(context)
        ApplicationInstallEvent.trackIfFirstLaunch(context)
        Thread.sleep(1000)

        Assert.assertEquals(1, fetchCount.get())
    }
    @Test
    fun testRemoveAllTrackersStopsRemovedTrackerTrackingInstall() {
        // the referrer callback is held back so the install notification is delivered later
        val pendingCallbacks = CopyOnWriteArrayList<(InstallReferrerDetails?) -> Unit>()
        ApplicationInstallEvent.fetchReferrer = { _, callback -> pendingCallbacks.add(callback) }

        val installCount = AtomicInteger(0)
        val plugin = PluginConfiguration("installCounter")
        plugin.afterTrack(listOf("iglu:com.snowplowanalytics.mobile/application_install/jsonschema/1-0-0")) {
            installCount.incrementAndGet()
        }
        val namespace = "ns-remove-all-install"
        val trackerConfiguration = TrackerConfiguration("appId").installAutotracking(true)
        fun create(): TrackerController = createTracker(
            context,
            namespace = namespace,
            network = NetworkConfiguration(MockNetworkConnection(HttpMethod.POST, 200)),
            configurations = arrayOf(trackerConfiguration, plugin)
        )

        create()
        waitFor { pendingCallbacks.size == 1 }

        // remove the tracker, then reset the install state and create the same namespace again
        Snowplow.removeAllTrackers()
        cleanSharedPreferences()
        ApplicationInstallEvent.resetForTesting()
        ApplicationInstallEvent.fetchReferrer = { _, callback -> pendingCallbacks.add(callback) }
        create()
        waitFor { pendingCallbacks.size == 2 }

        // deliver the new install notification: a removed tracker must not track it too
        pendingCallbacks[1](null)
        waitFor { installCount.get() >= 1 }
        Thread.sleep(1000)

        Assert.assertEquals(1, installCount.get())
        Snowplow.removeAllTrackers()
    }

    private fun waitFor(timeoutMs: Long = 5000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(50)
        Assert.assertTrue("Timed out waiting for condition", condition())
    }

    @Test
    fun testTracksInstallEventOnFirstLaunch() {
        // plugin to check if event was tracked
        var eventTracked = false
        val plugin = PluginConfiguration("testPlugin")
        plugin.afterTrack { eventTracked = true }

        // create tracker with install autotracking
        val trackerConfiguration = TrackerConfiguration("appId")
            .installAutotracking(true)
        createTracker(listOf(trackerConfiguration, plugin))

        Thread.sleep(1500)

        // check if event was tracked
        Assert.assertTrue(eventTracked)
    }

    @Test
    fun testDoesntTrackInstallEventIfPreviouslyTracked() {
        // plugin to check if event was tracked
        var eventTracked = false
        val plugin = PluginConfiguration("testPlugin")
        plugin.afterTrack { eventTracked = true }

        // create tracker with install autotracking
        val trackerConfiguration = TrackerConfiguration("appId")
            .installAutotracking(true)
        createTracker(listOf(trackerConfiguration, plugin))

        Thread.sleep(1500)

        // check if event was tracked
        Assert.assertTrue(eventTracked)

        // reset flag
        eventTracked = false

        // create tracker again
        createTracker(listOf(trackerConfiguration, plugin))

        Thread.sleep(1500)

        // check if event was tracked
        Assert.assertFalse(eventTracked)
    }

    @Test
    fun testFetchDeliversReferrerOnceWhenPlayStoreReconnects() {
        val client = FakeInstallReferrerClient()
        val delivered = mutableListOf<InstallReferrerDetails?>()

        InstallReferrerDetails.fetch(client) { delivered.add(it) }

        // Android rebinds the service each time the Play Store process restarts,
        // and the library calls onInstallReferrerSetupFinished(OK) on every rebind
        val listener = client.listener!!
        repeat(3) {
            listener.onInstallReferrerSetupFinished(InstallReferrerClient.InstallReferrerResponse.OK)
        }

        Assert.assertEquals(1, delivered.size)
        val data = delivered.single()?.map?.get("data") as Map<*, *>
        Assert.assertEquals("utm_source=test", data["installReferrer"])
        Assert.assertEquals(1, client.endConnectionCount)
    }

    @Test
    fun testFetchEndsConnectionWhenServiceUnavailable() {
        val client = FakeInstallReferrerClient()
        val delivered = mutableListOf<InstallReferrerDetails?>()

        InstallReferrerDetails.fetch(client) { delivered.add(it) }
        client.listener!!.onInstallReferrerSetupFinished(
            InstallReferrerClient.InstallReferrerResponse.SERVICE_UNAVAILABLE
        )
        client.listener!!.onInstallReferrerSetupFinished(InstallReferrerClient.InstallReferrerResponse.OK)

        Assert.assertEquals(listOf<InstallReferrerDetails?>(null), delivered)
        Assert.assertEquals(1, client.endConnectionCount)
    }

    @Test
    fun testFetchDeliversNullOnceWhenReadingReferrerFails() {
        val client = FakeInstallReferrerClient(throwRemoteException = true)
        val delivered = mutableListOf<InstallReferrerDetails?>()

        InstallReferrerDetails.fetch(client) { delivered.add(it) }
        repeat(2) {
            client.listener!!.onInstallReferrerSetupFinished(InstallReferrerClient.InstallReferrerResponse.OK)
        }

        Assert.assertEquals(listOf<InstallReferrerDetails?>(null), delivered)
        Assert.assertEquals(1, client.endConnectionCount)
    }

    @Test
    fun testFetchDeliversEntityWithNullReferrerWhenInstallReferrerMissing() {
        val client = FakeInstallReferrerClient(omitInstallReferrer = true)
        val delivered = mutableListOf<InstallReferrerDetails?>()

        InstallReferrerDetails.fetch(client) { delivered.add(it) }
        repeat(2) {
            client.listener!!.onInstallReferrerSetupFinished(InstallReferrerClient.InstallReferrerResponse.OK)
        }

        Assert.assertEquals(1, delivered.size)
        val data = delivered.single()?.map?.get("data") as Map<*, *>
        Assert.assertNull(data["installReferrer"])
        Assert.assertEquals(false, data["googlePlayInstantParam"])
        Assert.assertEquals(1, client.endConnectionCount)
    }

    @Test
    fun testReferrerConnectionDeliversResultWhenEndConnectionFails() {
        var callbackCount = 0
        val connection = ReferrerConnection(
            endConnection = { throw IllegalStateException("not connected") },
            callback = { callbackCount++ }
        )

        connection.finish(null)

        Assert.assertEquals(1, callbackCount)
    }

    private fun cleanSharedPreferences() {
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        sharedPreferences.edit().clear().commit()
    }

    private fun createTracker(configurations: List<Configuration>): TrackerController {
        val networkConfig = NetworkConfiguration(MockNetworkConnection(HttpMethod.POST, 200))
        return createTracker(
            context,
            namespace = "ns" + Math.random().toString(),
            network = networkConfig,
            configurations = configurations.toTypedArray()
        )
    }

    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private class FakeInstallReferrerClient(
        private val throwRemoteException: Boolean = false,
        private val omitInstallReferrer: Boolean = false
    ) : InstallReferrerClient() {
        var listener: InstallReferrerStateListener? = null
        var endConnectionCount = 0

        override fun isReady(): Boolean = listener != null

        override fun startConnection(listener: InstallReferrerStateListener) {
            this.listener = listener
        }

        override fun endConnection() {
            endConnectionCount++
        }

        override fun getInstallReferrer(): ReferrerDetails {
            if (throwRemoteException) throw RemoteException("Play Store died")
            val bundle = Bundle()
            if (!omitInstallReferrer) bundle.putString("install_referrer", "utm_source=test")
            bundle.putLong("referrer_click_timestamp_seconds", 1)
            bundle.putLong("install_begin_timestamp_seconds", 2)
            bundle.putBoolean("google_play_instant", false)
            return ReferrerDetails(bundle)
        }
    }
}

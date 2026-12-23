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

package com.snowplowanalytics.core.tracker

import android.content.Context
import android.os.RemoteException
import androidx.annotation.VisibleForTesting
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerStateListener
import com.android.installreferrer.api.InstallReferrerClient.InstallReferrerResponse
import com.android.installreferrer.api.ReferrerDetails
import com.snowplowanalytics.core.utils.Util
import com.snowplowanalytics.snowplow.payload.SelfDescribingJson
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Entity tracked along with the `application_install` event to give information about the Play Store referrer.
 * Only tracked in case `com.android.installreferrer` package is added to app dependencies.
 * 
 * Schema: iglu:com.android.installreferrer.api/referrer_details/jsonschema/1-0-0
 *
 * @param installReferrer The referrer URL of the installed package (null if the Play Store doesn't provide it)
 * @param referrerClickTimestamp The timestamp when referrer click happens
 * @param installBeginTimestamp The timestamp when the app installation began
 * @param googlePlayInstantParam Boolean indicating if the user has interacted with the app's instant experience in the past 7 days
 */
class InstallReferrerDetails(
    installReferrer: String?,
    referrerClickTimestamp: Long,
    installBeginTimestamp: Long,
    googlePlayInstantParam: Boolean
) : SelfDescribingJson(
    "iglu:com.android.installreferrer.api/referrer_details/jsonschema/1-0-0",
    mapOf(
        "installReferrer" to installReferrer,
        "referrerClickTimestamp" to if (referrerClickTimestamp > 0) { Util.getDateTimeFromTimestamp(referrerClickTimestamp * 1000) } else { null },
        "installBeginTimestamp" to if (installBeginTimestamp > 0) { Util.getDateTimeFromTimestamp(installBeginTimestamp * 1000) } else { null },
        "googlePlayInstantParam" to googlePlayInstantParam,
    )
) {
    companion object {
        private val TAG = InstallReferrerDetails::class.java.simpleName

        fun fetch(context: Context, callback: (installReferrer: InstallReferrerDetails?) -> Unit) {
            if (!isInstallReferrerPackageAvailable()) {
                callback(null)
                return
            }

            fetch(InstallReferrerClient.newBuilder(context).build(), callback)
        }

        @VisibleForTesting
        internal fun fetch(
            referrerClient: InstallReferrerClient,
            callback: (installReferrer: InstallReferrerDetails?) -> Unit
        ) {
            val connection = ReferrerConnection(
                endConnection = { referrerClient.endConnection() },
                callback = callback
            )
            referrerClient.startConnection(object : InstallReferrerStateListener {

                override fun onInstallReferrerSetupFinished(responseCode: Int) {
                    when (responseCode) {
                        InstallReferrerResponse.OK -> {
                            // Connection established.
                            try {
                                val response: ReferrerDetails = referrerClient.installReferrer
                                val referrer = InstallReferrerDetails(
                                    installReferrer = response.installReferrer,
                                    referrerClickTimestamp = response.referrerClickTimestampSeconds,
                                    installBeginTimestamp = response.installBeginTimestampSeconds,
                                    googlePlayInstantParam = response.googlePlayInstantParam
                                )
                                connection.finish(referrer)
                            } catch (_: RemoteException) {
                                Logger.d(TAG, "Install referrer API remote exception.")
                                connection.finish(null)
                            } catch (_: NoSuchMethodError) {
                                Logger.d(TAG, "Upgrade InstallReferrer package to v1.1 or higher to add the install referrer details entity.")
                                connection.finish(null)
                            } catch (e: Exception) {
                                Logger.d(TAG, "Failed to read install referrer details: ${e.message}")
                                connection.finish(null)
                            }
                        }
                        InstallReferrerResponse.FEATURE_NOT_SUPPORTED -> {
                            Logger.d(
                                TAG,
                                "Install referrer API not available on the current Play Store app."
                            )
                            connection.finish(null)
                        }
                        InstallReferrerResponse.SERVICE_UNAVAILABLE -> {
                            Logger.d(
                                TAG,
                                "Install referrer API connection couldn't be established."
                            )
                            connection.finish(null)
                        }
                    }
                }

                override fun onInstallReferrerServiceDisconnected() {
                }
            })
        }

        private fun isInstallReferrerPackageAvailable(): Boolean {
            try {
                Class.forName("com.android.installreferrer.api.InstallReferrerStateListener")
                return true
            } catch (_: Exception) {
            }
            return false
        }
    }
}

/**
 * Delivers the install referrer result to the callback at most once and ends the Play Store connection.
 *
 * The Play Store service connection is re-established automatically by Android when the Play Store
 * process restarts, which calls `onInstallReferrerSetupFinished` again. Without this guard, each
 * reconnect would track another `application_install` event.
 */
internal class ReferrerConnection(
    private val endConnection: () -> Unit,
    private val callback: (installReferrer: InstallReferrerDetails?) -> Unit
) {
    private val finished = AtomicBoolean(false)

    fun finish(referrer: InstallReferrerDetails?) {
        if (!finished.compareAndSet(false, true)) {
            Logger.d(TAG, "Install referrer result already delivered, ignoring repeated callback.")
            return
        }
        try {
            endConnection()
        } catch (e: Exception) {
            Logger.d(TAG, "Failed to end install referrer connection: ${e.message}")
        }
        callback(referrer)
    }

    companion object {
        private val TAG = ReferrerConnection::class.java.simpleName
    }
}

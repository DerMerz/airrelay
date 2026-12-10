/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import de.merzkevin.airrelay.BuildConfig
import de.merzkevin.airrelay.MainActivity
import de.merzkevin.airrelay.ReceiverService
import de.merzkevin.airrelay.billing.StoreClient
import de.merzkevin.airrelay.billing.Subscriptions
import de.merzkevin.airrelay.core.POST_NOTIFICATIONS
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * Nachprüfung 10.12. II, Befund 3, on the built manifest of each variant: the Play build (Google
 * TV, Android 12 to 14) declares POST_NOTIFICATIONS and asks for it on a fresh start, so the
 * alert of a refused iPhone is not dropped on Android 13+. The Amazon build (Fire OS, Android 11
 * at most) declares nothing new and asks nothing. Runs in both variants.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "de-w960dp-h540dp-xhdpi")
class NotificationPermissionTest {

    private val fakeStore = object : StoreClient {
        override fun start(context: Context, listener: StoreClient.Listener) = Unit
        override fun requestUserData() = Unit
        override fun requestProducts(skus: Set<String>) = Unit
        override fun requestReceipts(reset: Boolean) = Unit
        override fun purchase(sku: String) = Unit
        override fun notifyFulfillment(receiptId: String) = Unit
    }

    private val app get() = RuntimeEnvironment.getApplication()
    private val play = BuildConfig.FLAVOR == "play"
    private val opened = ArrayList<ActivityController<MainActivity>>()

    @Before fun setUp() {
        Subscriptions.init(app, fakeStore)
        shadowOf(app).declareComponentUnbindable(ComponentName(app, ReceiverService::class.java))
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    @After fun close() {
        for (c in opened) c.pause().stop().destroy()
    }

    private fun open(): ActivityController<MainActivity> =
        Robolectric.buildActivity(MainActivity::class.java).also { opened += it }.setup().visible()

    private fun asked(a: MainActivity): List<String> =
        shadowOf(a).lastRequestedPermission?.requestedPermissions?.toList().orEmpty()

    @Suppress("DEPRECATION")
    private fun declared(): Boolean =
        app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions?.contains(POST_NOTIFICATIONS) == true

    @Test
    fun playAsksOnAndroid13AndLaterAmazonNever() {
        assertTrue("unknown variant ${BuildConfig.FLAVOR}", BuildConfig.FLAVOR in setOf("play", "amazon"))
        assertEquals("POST_NOTIFICATIONS declared in the ${BuildConfig.FLAVOR} manifest", play, declared())
        val a = open().get()
        assertEquals(if (play) listOf(POST_NOTIFICATIONS) else emptyList(), asked(a))
    }

    @Test
    fun noQuestionWhenItIsGranted() {
        shadowOf(app).grantPermissions(POST_NOTIFICATIONS)
        assertNull(shadowOf(open().get()).lastRequestedPermission)
    }

    @Test
    fun noQuestionWhenTheScreenIsRecreated() {
        // a rotation or a process restore brings saved state: the viewer was asked already
        val c = open()
        val first = c.get()
        assertEquals(if (play) listOf(POST_NOTIFICATIONS) else emptyList(), asked(first))
        c.recreate()
        val second = c.get()
        assertTrue("recreate gave the same activity", second !== first)
        assertNull("asked again after a recreation", shadowOf(second).lastRequestedPermission)
    }
}

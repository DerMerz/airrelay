/*
 * AirRelay, Copyright (C) 2026 Kevin Merz
 * SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-AirRelay-Amazon-Appstore-SDK-exception
 * GNU GPL version 3 or later, with the additional permission in LICENSE-EXCEPTION.md.
 */
package de.merzkevin.airrelay.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The store flavours (amazon, play). The Amazon flavour must stay the app existing customers
 * have: same id, version line, signing, SKUs, stored file. The Play flavour must not carry the
 * Amazon SDK, and each store's library stays in its own flavour.
 */
class StoreFlavorGuardTest {
    private val moduleDir: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "src/main/AndroidManifest.xml").exists() && File(it, "build.gradle.kts").exists() }
    private val gradle = File(moduleDir, "build.gradle.kts").readText()

    private fun read(path: String) = File(moduleDir, path).readText()

    private fun sources(dir: String) = File(moduleDir, dir).walkTopDown().filter { it.isFile && it.extension == "kt" }
        .joinToString("\n") { it.readText() }

    @Test
    fun flavoursShareIdVersionAndSigning() {
        val flavors = gradle.substringAfter("productFlavors {").substringBefore("\n    }\n")
        assertTrue(flavors.contains("create(\"amazon\")") && flavors.contains("create(\"play\")"))
        for (s in listOf("applicationId", "versionCode", "versionName", "signingConfig", "minSdk", "targetSdk")) {
            assertFalse("a flavour overrides $s: existing Amazon installs would no longer update", flavors.contains(s))
        }
        assertTrue(gradle.contains("        applicationId = appId\n"))
        assertTrue("targetSdk below what Play requires for new apps", Regex("targetSdk = (\\d+)").find(gradle)!!.groupValues[1].toInt() >= 35)
    }

    @Test
    fun eachStoreLibraryStaysInItsFlavour() {
        assertTrue(gradle.contains("\"amazonImplementation\"(\"com.amazon.device:amazon-appstore-sdk:"))
        assertTrue(gradle.contains("\"playImplementation\"(\"com.android.billingclient:billing:"))
        assertFalse("Amazon SDK in every flavour", gradle.contains("    implementation(\"com.amazon.device"))
        assertFalse("Play Billing in every flavour", gradle.contains("    implementation(\"com.android.billingclient"))
        val main = sources("src/main/java")
        assertFalse("shared code knows the Amazon SDK", main.contains("com.amazon.device"))
        assertFalse("shared code knows Play Billing", main.contains("com.android.billingclient"))
        assertFalse("Play code knows the Amazon SDK", sources("src/play/java").contains("com.amazon.device"))
        assertFalse("Amazon code knows Play Billing", sources("src/amazon/java").contains("com.android.billingclient"))
        assertTrue(read("src/amazon/java/de/merzkevin/airrelay/billing/StoreClients.kt").contains("fun create(): StoreClient = AmazonStoreClient()"))
        assertTrue(read("src/play/java/de/merzkevin/airrelay/billing/StoreClients.kt").contains("fun create(): StoreClient = PlayStoreClient()"))
        assertTrue(read("src/main/java/de/merzkevin/airrelay/billing/Subscriptions.kt").contains("storeClient: StoreClient = StoreClients.create()"))
    }

    @Test
    fun amazonKeyAndQueriesBelongToTheAmazonFlavour() {
        assertFalse(File(moduleDir, "src/main/assets/AppstoreAuthenticationKey.pem").exists())
        assertTrue(File(moduleDir, "src/amazon/assets/AppstoreAuthenticationKey.pem").exists())
        assertTrue(read("../tools/build_release.sh").contains("PEM_DST=receiver/src/amazon/assets/AppstoreAuthenticationKey.pem"))
        val amazon = read("src/amazon/AndroidManifest.xml")
        assertTrue(amazon.contains("<package android:name=\"com.amazon.venezia\" />"))
        assertTrue(amazon.contains("<package android:name=\"com.amazon.sdktestclient\" />"))
    }

    @Test
    fun playManifestDropsAmazonEntriesAndFullScreenIntent() {
        val play = read("src/play/AndroidManifest.xml")
        for (s in listOf(
            "<receiver android:name=\"com.amazon.device.iap.ResponseReceiver\" tools:node=\"remove\" />",
            "<service android:name=\"com.amazon.device.iap.PurchasingService\" tools:node=\"remove\" />",
            "<uses-permission android:name=\"android.permission.USE_FULL_SCREEN_INTENT\" tools:node=\"remove\" />",
            "<uses-feature android:name=\"android.software.leanback\" android:required=\"true\" tools:replace=\"android:required\" />",
        )) {
            assertTrue("play manifest lost: $s", play.contains(s))
        }
    }

    @Test
    fun tvManifestIsInPlace() {
        val m = read("src/main/AndroidManifest.xml")
        assertTrue(m.contains("android:banner=\"@drawable/banner\""))
        assertTrue(m.contains("<category android:name=\"android.intent.category.LEANBACK_LAUNCHER\" />"))
        assertTrue(m.contains("<uses-feature android:name=\"android.hardware.touchscreen\" android:required=\"false\" />"))
        assertTrue("startForeground fails on Android 14+ without it", m.contains("android:foregroundServiceType=\"connectedDevice\""))
        // on the element of the service that calls startForeground, not just anywhere
        assertTrue("ReceiverService is gone from the manifest", m.contains("android:name=\".ReceiverService\""))
        val service = m.substringAfter("android:name=\".ReceiverService\"").substringBefore(">")
        assertTrue("ReceiverService lost its foregroundServiceType: $service", service.contains("android:foregroundServiceType=\"connectedDevice\""))
        assertTrue("the type needs its permission on Android 14+",
            m.contains("<uses-permission android:name=\"android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE\" />"))
        assertTrue(m.contains("<uses-feature android:name=\"android.software.leanback\""))
        assertTrue(File(moduleDir, "src/main/res/drawable-xhdpi/banner.png").exists())
        assertTrue("16 KB pages", gradle.contains("-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"))
    }

    @Test
    fun everyStoreVariantWaitsForItsUnitTests() {
        assertTrue(gradle.contains("listOf(\"AmazonDebug\", \"AmazonRelease\", \"PlayDebug\", \"PlayRelease\").forEach { variant ->"))
        assertTrue("the Play bundle (AAB) skips the tests",
            gradle.contains("it.name == \"package\${variant}\" || it.name == \"package\${variant}Bundle\""))
    }

    @Test
    fun purchaseTestsOfBothFlavoursExistAndCannotSkip() {
        val wanted = mapOf(
            "src/testPlay/java/de/merzkevin/airrelay/billing/PlayBillingCoreTest.kt" to listOf(
                "purchaseSucceedsUnlocksAndIsAcknowledged", "cancelledPurchaseShowsCancelledAndUnlocksNothing",
                "failuresMapToTheAmazonResults", "pendingPurchaseIsReportedAndNeverUnlocksOrAcknowledges",
                "restoreAtStartFindsTheRunningSubscriptionAndAcknowledgesOnlyWhatIsOpen",
                "offlineEveryRequestFailsSoTheCachedStatusDecides", "productIdIsTheAmazonParentSkuAndBasePlansCoverBothTerms",
                "aFailedAcknowledgementIsRetriedAtTheNextStart", "anAcknowledgementInFlightIsNotSentTwice",
                "aConnectionThatNeverAnswersFailsEveryWaitingRequestAtTheTimeout", "aLateSetupAnswerAfterTheTimeoutRunsNothingTwice",
                "afterATimeoutTheNextRequestConnectsAgain", "aLateSetupAnswerDoesNotFinishTheNextAttempt",
                "anAnswerInTimeCancelsTheTimeout"),
            "src/testPlay/java/de/merzkevin/airrelay/billing/PlayStoreClientTest.kt" to listOf(
                "withAResumedActivityThePurchaseOpensPlay",
                "aPurchaseWithoutAnActivityFailsAtOnceWithoutOpeningPlay", "aLaunchWithoutProductDetailsIsUnavailableWithoutOpeningPlay",
                "aDisconnectDuringAPurchaseDeliversTheResultAndReconnectsToAcknowledge",
                "aSetupThatNeverAnswersIsDroppedForAFreshClient"),
            "src/test/java/de/merzkevin/airrelay/core/BuildReleaseScriptTest.kt" to listOf(
                "theStoreBuildScriptRefusesEveryWrongSignature", "theChecksHoldWhenTheCallerExportsGitSettings"),
            "src/testPlay/java/de/merzkevin/airrelay/billing/PlayTranslateTest.kt" to listOf(
                "aPendingPurchaseStaysPendingAndAnOpenOneStaysUnacknowledged", "aBoughtPurchaseCarriesItsFlagsUnchanged",
                "basePlansAndTrialOffersAreTranslatedPhaseByPhase", "everyResponseCodeMapsToItsMeaningAndUnknownOnesToOther"),
            "src/testAmazon/java/de/merzkevin/airrelay/billing/AmazonStoreClientTest.kt" to listOf(
                "successfulPurchaseCarriesTheReceipt", "cancelFailureAndPendingMapAsBefore",
                "restoreReadsAllPagesAndCancelledReceiptsDoNotUnlock", "aFailedRestoreIsReportedAsFailed"),
        )
        for ((path, names) in wanted) {
            val f = File(moduleDir, path)
            assertTrue("$path is gone", f.exists())
            val t = f.readText()
            assertFalse("$path must not be ignored", Regex("@[\\w.]*Ignore\\b").containsMatchIn(t))
            for (forbidden in listOf("Assume.", "assumeTrue", "assumeFalse", "assumeNotNull")) {
                assertFalse("$path must not skip ($forbidden)", t.contains(forbidden))
            }
            for (n in names) {
                assertTrue("$path lost $n", t.contains("fun $n()"))
            }
        }
    }

    @Test
    fun licenceExceptionCoversBothStoreLibraries() {
        val e = read("../LICENSE-EXCEPTION.md")
        assertTrue(e.contains("Amazon Appstore SDK (com.amazon.device:amazon-appstore-sdk"))
        assertTrue(e.contains("Google Play Billing Library (com.android.billingclient:billing"))
        assertEquals(2, Regex("the licensors of this Program grant you additional").findAll(e).count())
    }
}

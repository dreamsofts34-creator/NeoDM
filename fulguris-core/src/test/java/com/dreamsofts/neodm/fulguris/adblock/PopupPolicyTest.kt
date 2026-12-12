package com.dreamsofts.neodm.fulguris.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Delta tests for the native popup layer (spec 025 Batch C, §8):
 * the three-state per-site policy and the decision table (veto,
 * gesture, policy, notice URL).
 */
class PopupPolicyTest {

    @Test
    fun `site values map to the three states plus default`() {
        assertEquals(PopupHandling.DEFAULT, PopupHandling.fromSiteValue(0))
        assertEquals(PopupHandling.ALLOW, PopupHandling.fromSiteValue(1))
        assertEquals(PopupHandling.BLOCK, PopupHandling.fromSiteValue(2))
        assertEquals(PopupHandling.ASK, PopupHandling.fromSiteValue(3))
        assertEquals(PopupHandling.DEFAULT, PopupHandling.fromSiteValue(99))
        assertEquals(PopupHandling.DEFAULT, PopupHandling.fromSiteValue(-1))
    }

    @Test
    fun `siteValue round-trips through fromSiteValue`() {
        for (handling in PopupHandling.values()) {
            assertEquals(handling, PopupHandling.fromSiteValue(handling.siteValue))
        }
        assertEquals(0, PopupHandling.DEFAULT.siteValue)
        assertEquals(1, PopupHandling.ALLOW.siteValue)
        assertEquals(2, PopupHandling.BLOCK.siteValue)
        assertEquals(3, PopupHandling.ASK.siteValue)
    }

    @Test
    fun `the tri-state wins, DEFAULT falls back to the old boolean exception (B17 P1-BRW-6)`() {
        // The lie case: "Always allow" set handling=ALLOW while a
        // later sheet write could clear the boolean — the resolved
        // policy is still ALLOW, so the sheet must show "on".
        assertEquals(
            PopupHandling.ALLOW,
            PopupPolicy.resolveWithLegacyBoolean(PopupHandling.ALLOW, false),
        )
        assertEquals(
            PopupHandling.ALLOW,
            PopupPolicy.resolveWithLegacyBoolean(PopupHandling.ALLOW, true),
        )
        // An explicit BLOCK is never rescued by the boolean.
        assertEquals(
            PopupHandling.BLOCK,
            PopupPolicy.resolveWithLegacyBoolean(PopupHandling.BLOCK, true),
        )
        assertEquals(
            PopupHandling.BLOCK,
            PopupPolicy.resolveWithLegacyBoolean(PopupHandling.BLOCK, false),
        )
        // ASK is never rescued either.
        assertEquals(
            PopupHandling.ASK,
            PopupPolicy.resolveWithLegacyBoolean(PopupHandling.ASK, true),
        )
        // DEFAULT: the boolean exception is the whole policy.
        assertEquals(
            PopupHandling.ALLOW,
            PopupPolicy.resolveWithLegacyBoolean(PopupHandling.DEFAULT, true),
        )
        assertEquals(
            PopupHandling.BLOCK,
            PopupPolicy.resolveWithLegacyBoolean(PopupHandling.DEFAULT, false),
        )
    }

    @Test
    fun `the global default is BLOCK and DEFAULT follows it`() {
        assertEquals(PopupHandling.BLOCK, PopupPolicy.GLOBAL_DEFAULT)
        assertEquals(PopupHandling.BLOCK, PopupPolicy.resolve(PopupHandling.DEFAULT))
        assertEquals(PopupHandling.ALLOW, PopupPolicy.resolve(PopupHandling.ALLOW))
        assertEquals(PopupHandling.BLOCK, PopupPolicy.resolve(PopupHandling.BLOCK))
        assertEquals(PopupHandling.ASK, PopupPolicy.resolve(PopupHandling.ASK))
    }

    @Test
    fun `a user gesture opens regardless of policy`() {
        for (policy in PopupHandling.values()) {
            val decision = PopupDecision.evaluate(
                isUserGesture = true, disableNewWindow = false, policy = policy,
                openerUrl = "https://news.example.com/", popupUrl = "https://ads.example.com/",
            )
            assertTrue("gesture must open for $policy", decision.allow)
            assertFalse(decision.notice)
            assertNull(decision.noticeUrl)
        }
    }

    @Test
    fun `the one-shot veto refuses even a gesture`() {
        val decision = PopupDecision.evaluate(
            isUserGesture = true, disableNewWindow = true, policy = PopupHandling.ALLOW,
            openerUrl = "https://news.example.com/", popupUrl = "https://ads.example.com/",
        )
        assertFalse(decision.allow)
        assertTrue(decision.notice)
        assertEquals("https://ads.example.com/", decision.noticeUrl)
    }

    @Test
    fun `non-gesture ALLOW opens, everything else refuses with a notice`() {
        val allowed = PopupDecision.evaluate(
            isUserGesture = false, disableNewWindow = false, policy = PopupHandling.ALLOW,
            openerUrl = "https://news.example.com/", popupUrl = "https://ads.example.com/",
        )
        assertTrue(allowed.allow)
        assertFalse(allowed.notice)
        for (policy in listOf(PopupHandling.BLOCK, PopupHandling.ASK, PopupHandling.DEFAULT)) {
            val refused = PopupDecision.evaluate(
                isUserGesture = false, disableNewWindow = false, policy = policy,
                openerUrl = "https://news.example.com/", popupUrl = "https://ads.example.com/",
            )
            assertFalse("policy $policy must refuse", refused.allow)
            assertTrue(refused.notice)
            assertEquals("https://ads.example.com/", refused.noticeUrl)
        }
    }

    @Test
    fun `the notice falls back to the opener URL when the popup URL is unknown`() {
        val refused = PopupDecision.evaluate(
            isUserGesture = false, disableNewWindow = false, policy = PopupHandling.BLOCK,
            openerUrl = "https://news.example.com/article", popupUrl = null,
        )
        assertFalse(refused.allow)
        assertEquals("https://news.example.com/article", refused.noticeUrl)
    }
}

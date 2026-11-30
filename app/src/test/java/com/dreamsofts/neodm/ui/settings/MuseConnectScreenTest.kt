package com.dreamsofts.neodm.ui.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.dreamsofts.neodm.ComponentActivityRule
import com.dreamsofts.neodm.data.PairedDeviceDao
import com.dreamsofts.neodm.data.PairedDeviceEntity
import com.dreamsofts.neodm.mcp.PairingManager
import com.dreamsofts.neodm.runtime.InMemoryCredentialStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Phase 7.5 (T063, SC-7.5): the pairing UI.
 *
 * Robolectric + createComposeRule (the ComponentActivityRule pattern
 * from ThemeTest). The screen is driven by a real [PairingManager]
 * over an in-memory DAO fake (same shape as the :mcp PairingTest
 * fake, duplicated here — test fixtures are not shared across
 * modules) and the real [InMemoryCredentialStore].
 */
@RunWith(RobolectricTestRunner::class)
class MuseConnectScreenTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ComponentActivityRule()).around(composeRule)

    private class FakePairedDeviceDao : PairedDeviceDao {
        private val rows = LinkedHashMap<String, PairedDeviceEntity>()
        private val flow = MutableStateFlow<List<PairedDeviceEntity>>(emptyList())

        override suspend fun get(id: String): PairedDeviceEntity? = rows[id]

        override suspend fun getAll(): List<PairedDeviceEntity> =
            rows.values.sortedBy { it.createdAt }

        override fun observeAll(): Flow<List<PairedDeviceEntity>> = flow

        override suspend fun upsert(entity: PairedDeviceEntity) {
            rows[entity.id] = entity
            flow.value = rows.values.sortedBy { it.createdAt }
        }

        override suspend fun delete(id: String) {
            rows.remove(id)
            flow.value = rows.values.sortedBy { it.createdAt }
        }

        override suspend fun revokeAll() {
            rows.clear()
            flow.value = emptyList()
        }
    }

    // The rule is passed in: this nested class is non-inner, so it
    // cannot reach the outer test class's `composeRule` property
    // (that was a compile error — "outer class cannot be used as
    // receiver").
    private class Harness(
        val rule: ComposeContentTestRule,
    ) {
        val dao = FakePairedDeviceDao()
        val store = InMemoryCredentialStore()
        val lastPairingAt = MutableStateFlow<Long?>(null)
        val manager = PairingManager(
            devices = dao,
            credentials = store,
            onPaired = { lastPairingAt.value = it },
            clockMs = { 1_000_000L },
        )
        val baseUrl = "https://192.168.1.10:3000"

        fun setContent() {
            rule.setContent {
                MuseConnectScreen(
                    pairingManager = manager,
                    lastPairingAt = lastPairingAt,
                    baseUrl = baseUrl,
                    onBack = {},
                )
            }
        }
    }

    @Test
    fun `unpaired state shows Generate and no link key or QR`() {
        val h = Harness(composeRule)
        h.setContent()

        composeRule.onNodeWithText("Generate link and key").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("QR code for the pairing link")
            .assertDoesNotExist()
        composeRule.onNodeWithText("Muse connected").assertDoesNotExist()
    }

    @Test
    fun `Generate shows link key and QR`() = runTest {
        val h = Harness(composeRule)
        h.setContent()

        composeRule.onNodeWithText("Generate link and key").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            h.manager.pendingOffer.value != null
        }
        val offer = h.manager.pendingOffer.value!!
        composeRule.waitForIdle()

        composeRule.onNodeWithText(offer.link).assertIsDisplayed()
        // The key + QR sit below the link in the tall offer card and
        // are off-screen in the Robolectric viewport until scrolled
        // into view (LazyColumn only composes visible items).
        composeRule.onNodeWithText(offer.key).performScrollTo()
        composeRule.onNodeWithText(offer.key).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("QR code for the pairing link")
            .performScrollTo()
        composeRule.onNodeWithContentDescription("QR code for the pairing link")
            .assertIsDisplayed()
    }

    @Test
    fun `connected state shows client name and Disconnect`() = runTest {
        val h = Harness(composeRule)
        val offer = h.manager.startPairing(h.baseUrl)
        val result = h.manager.completePairing(offer.key, "My Muse", "LAN")!!
        h.setContent()

        composeRule.onNodeWithText("Muse connected").assertIsDisplayed()
        composeRule.onNodeWithText("My Muse").assertIsDisplayed()
        composeRule.onNodeWithText("Disconnect").assertIsDisplayed()
        composeRule.onNodeWithText("Generate link and key").assertDoesNotExist()
        result.clearToken()
    }

    @Test
    fun `Disconnect revokes and returns to unpaired`() = runTest {
        val h = Harness(composeRule)
        val offer = h.manager.startPairing(h.baseUrl)
        val result = h.manager.completePairing(offer.key, "My Muse", "LAN")!!
        assertTrue(h.manager.authenticate(result.deviceId, result.token))
        h.setContent()

        composeRule.onNodeWithText("Disconnect").performClick()
        // `pairedDevices()` is suspend and cannot run inside the
        // `waitUntil` predicate — watch for the unpaired UI instead
        // (the screen re-composes when the device list empties).
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("Generate link and key")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Generate link and key").assertIsDisplayed()
        composeRule.onNodeWithText("Muse connected").assertDoesNotExist()
        assertFalse(h.manager.authenticate(result.deviceId, result.token))
        result.clearToken()
    }

    @Test
    fun `server down disables Generate`() {
        val h = Harness(composeRule)
        composeRule.setContent {
            MuseConnectScreen(
                pairingManager = h.manager,
                lastPairingAt = h.lastPairingAt,
                baseUrl = null,
                onBack = {},
            )
        }

        composeRule.onNodeWithText("Generate link and key").assertIsNotEnabled()
        composeRule.onNodeWithText("The MCP server is not running — the link appears when it starts.")
            .assertIsDisplayed()
    }
}

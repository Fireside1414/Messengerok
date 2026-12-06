package app.hushmessenger.patches.controls

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Liquid glass rides the chat view handover, the floating tab bar pill paint, and the menu blur hooks instead of
 * fingerprinting extra sites of its own, so applying it alongside those controls validates and injects each hook once.
 */
class LiquidGlassTest {
    @AfterTest fun reset() {
        activeProfile = SYNTHETIC_PROFILE
    }

    @Test fun everyBuildProvidesTheThreeHooksLiquidGlassRides() {
        val required = setOf(IOS_BARS, FLOATING_PILL, MENU_BLUR)
        for ((code, profile) in controlProfiles) {
            for (hook in required) {
                assertTrue(profile.hooks.getValue(hook).isNotEmpty(), "$code missing $hook")
            }
        }
        assertEquals(required, controlHooks.getValue(LIQUID_GLASS))
    }

    @Test fun injectingAlongsideTheUnderlyingControlsDoesNotDuplicateHooks() {
        val chatView = fixtureMethod(SYNTHETIC_CHAT_JUMP, "return-void", registers = 5)
        val pill = floatingPillFixture().single().methods.single { it.name == "A04" }
        val menu = menuBlurFixture().first().methods.single { it.name == "onStart" }

        injectControl(IOS_BARS, mapOf(IOS_BARS to listOf(chatView)))
        injectControl(FLOATING_PILL, mapOf(FLOATING_PILL to listOf(pill)))
        injectControl(MENU_BLUR, mapOf(MENU_BLUR to listOf(menu)))

        val chatBefore = chatView.implementation!!.instructions.toList()
        val pillBefore = pill.implementation!!.instructions.toList()
        val menuBefore = menu.implementation!!.instructions.toList()

        // Replaying Liquid glass on top must validate and leave the already-injected methods untouched.
        val shared = mapOf(
            IOS_BARS to listOf(chatView),
            FLOATING_PILL to listOf(pill),
            MENU_BLUR to listOf(menu),
        )
        validateControls(shared, shared.keys)
        injectControl(LIQUID_GLASS, shared)

        assertEquals(chatBefore, chatView.implementation!!.instructions.toList())
        assertEquals(pillBefore, pill.implementation!!.instructions.toList())
        assertEquals(menuBefore, menu.implementation!!.instructions.toList())
    }
}

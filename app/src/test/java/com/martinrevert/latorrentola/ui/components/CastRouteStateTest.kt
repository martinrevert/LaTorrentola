package com.martinrevert.latorrentola.ui.components

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CastRouteStateTest {

    @Test
    fun `resolveCastRouteState returns idle for default route`() {
        val state = resolveCastRouteState(
            isDefault = true,
            matchesSelector = false,
            routeName = "Phone Speaker"
        )

        assertThat(state.isCasting).isFalse()
        assertThat(state.activeRouteName).isEmpty()
    }

    @Test
    fun `resolveCastRouteState returns idle for non-default non-Cast route`() {
        val state = resolveCastRouteState(
            isDefault = false,
            matchesSelector = false,
            routeName = "Bluetooth Headphones"
        )

        assertThat(state.isCasting).isFalse()
        assertThat(state.activeRouteName).isEmpty()
    }

    @Test
    fun `resolveCastRouteState returns casting with route name for selected Cast route`() {
        val state = resolveCastRouteState(
            isDefault = false,
            matchesSelector = true,
            routeName = "Living Room TV"
        )

        assertThat(state.isCasting).isTrue()
        assertThat(state.activeRouteName).isEqualTo("Living Room TV")
    }
}

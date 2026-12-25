package com.martinrevert.latorrentola.ui.components

import androidx.compose.ui.Modifier
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TvCardChildFocusResolverTest {

    @Test
    fun `handheld unfocused returns neutral style`() {
        val style = TvCardChildFocusResolver.resolve(
            isTv = false,
            hasChildFocus = false,
            isActiveHighlighted = false
        )

        assertThat(style).isEqualTo(
            TvCardChildFocusStyle(
                scale = TvCardChildFocusResolver.UNFOCUSED_SCALE,
                zIndex = 0f,
                useFocusedContainer = false,
                useFocusedBorder = false
            )
        )
    }

    @Test
    fun `handheld with child focus stays visually neutral for normal and active cards`() {
        val normalStyle = TvCardChildFocusResolver.resolve(
            isTv = false,
            hasChildFocus = true,
            isActiveHighlighted = false
        )
        val activeStyle = TvCardChildFocusResolver.resolve(
            isTv = false,
            hasChildFocus = true,
            isActiveHighlighted = true
        )

        val expected = TvCardChildFocusStyle(
            scale = TvCardChildFocusResolver.UNFOCUSED_SCALE,
            zIndex = 0f,
            useFocusedContainer = false,
            useFocusedBorder = false
        )
        assertThat(normalStyle).isEqualTo(expected)
        assertThat(activeStyle).isEqualTo(expected)
    }

    @Test
    fun `tv unfocused returns neutral style for normal and active cards`() {
        val normalStyle = TvCardChildFocusResolver.resolve(
            isTv = true,
            hasChildFocus = false,
            isActiveHighlighted = false
        )
        val activeStyle = TvCardChildFocusResolver.resolve(
            isTv = true,
            hasChildFocus = false,
            isActiveHighlighted = true
        )

        val expected = TvCardChildFocusStyle(
            scale = TvCardChildFocusResolver.UNFOCUSED_SCALE,
            zIndex = 0f,
            useFocusedContainer = false,
            useFocusedBorder = false
        )
        assertThat(normalStyle).isEqualTo(expected)
        assertThat(activeStyle).isEqualTo(expected)
    }

    @Test
    fun `tv focused normal card enables lift micro zoom zIndex and subtle border`() {
        val style = TvCardChildFocusResolver.resolve(
            isTv = true,
            hasChildFocus = true,
            isActiveHighlighted = false
        )

        assertThat(style).isEqualTo(
            TvCardChildFocusStyle(
                scale = TvCardChildFocusResolver.FOCUSED_SCALE,
                zIndex = 1f,
                useFocusedContainer = true,
                useFocusedBorder = true
            )
        )
    }

    @Test
    fun `tv focused active card preserves active primary border while applying lift and micro zoom`() {
        val style = TvCardChildFocusResolver.resolve(
            isTv = true,
            hasChildFocus = true,
            isActiveHighlighted = true
        )

        assertThat(style).isEqualTo(
            TvCardChildFocusStyle(
                scale = TvCardChildFocusResolver.FOCUSED_SCALE,
                zIndex = 1f,
                useFocusedContainer = true,
                useFocusedBorder = false
            )
        )
    }

    @Test
    fun `shouldAcceptFocusUpdate ignores attach overrides only when previewing initial focus`() {
        assertThat(
            TvCardChildFocusResolver.shouldAcceptFocusUpdate(
                isInPreview = false,
                initialFocused = false
            )
        ).isTrue()
        assertThat(
            TvCardChildFocusResolver.shouldAcceptFocusUpdate(
                isInPreview = false,
                initialFocused = true
            )
        ).isTrue()
        assertThat(
            TvCardChildFocusResolver.shouldAcceptFocusUpdate(
                isInPreview = true,
                initialFocused = false
            )
        ).isTrue()
        assertThat(
            TvCardChildFocusResolver.shouldAcceptFocusUpdate(
                isInPreview = true,
                initialFocused = true
            )
        ).isFalse()
    }

    @Test
    fun `bringFullCardIntoViewOnChildRequest reuses stable modifier element`() {
        val first = Modifier.bringFullCardIntoViewOnChildRequest()
        val second = Modifier.bringFullCardIntoViewOnChildRequest()

        assertThat(first).isEqualTo(second)
        assertThat(first.hashCode()).isEqualTo(second.hashCode())
    }
}

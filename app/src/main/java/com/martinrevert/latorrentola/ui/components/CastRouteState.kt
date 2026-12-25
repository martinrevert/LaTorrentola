package com.martinrevert.latorrentola.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.mediarouter.media.MediaRouter
import com.martinrevert.latorrentola.utils.LocalNetworkPermissionHelper

/**
 * Snapshot of the currently active Google Cast route observed at screen or dialog scope.
 */
@Immutable
data class CastRouteState(
    val isCasting: Boolean = false,
    val activeRouteName: String = ""
)

internal fun resolveCastRouteState(
    isDefault: Boolean,
    matchesSelector: Boolean,
    routeName: String
): CastRouteState {
    val casting = !isDefault && matchesSelector
    return CastRouteState(
        isCasting = casting,
        activeRouteName = if (casting) routeName else ""
    )
}

/**
 * Observes the selected Cast route via [MediaRouter] strictly when Android 17+
 * `ACCESS_LOCAL_NETWORK` permission is granted (Directive #23 / #43).
 *
 * Hoist once per screen or dialog; never invoke inside lazy list items.
 * Safely returns an idle [CastRouteState] inside Compose Previews.
 */
@Composable
fun rememberCastRouteState(): CastRouteState {
    if (LocalInspectionMode.current) {
        return CastRouteState()
    }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mediaRouter = remember(context) { MediaRouter.getInstance(context) }
    val selector = remember { LocalNetworkPermissionHelper.buildCastMediaRouteSelector() }

    fun routeToState(route: MediaRouter.RouteInfo): CastRouteState =
        resolveCastRouteState(
            isDefault = route.isDefault,
            matchesSelector = route.matchesSelector(selector),
            routeName = route.name
        )

    var hasLocalNetworkPermission by remember(context) {
        mutableStateOf(LocalNetworkPermissionHelper.hasLocalNetworkPermission(context))
    }
    var routeState by remember(mediaRouter, selector) {
        mutableStateOf(routeToState(mediaRouter.selectedRoute))
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasLocalNetworkPermission = LocalNetworkPermissionHelper.hasLocalNetworkPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(mediaRouter, selector, hasLocalNetworkPermission) {
        if (!hasLocalNetworkPermission) {
            routeState = routeToState(mediaRouter.selectedRoute)
            return@DisposableEffect onDispose {}
        }

        fun updateFromRoute(route: MediaRouter.RouteInfo) {
            routeState = routeToState(route)
        }

        val callback = object : MediaRouter.Callback() {
            override fun onRouteSelected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) {
                updateFromRoute(route)
            }

            override fun onRouteUnselected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) {
                updateFromRoute(router.selectedRoute)
            }

            override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) {
                updateFromRoute(router.selectedRoute)
            }
        }

        val flags = LocalNetworkPermissionHelper.resolveDiscoveryCallbackFlags(
            hasPermission = true,
            activeScan = false
        )
        mediaRouter.addCallback(selector, callback, flags)
        updateFromRoute(mediaRouter.selectedRoute)
        onDispose {
            mediaRouter.removeCallback(callback)
        }
    }

    return routeState
}

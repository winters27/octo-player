package app.winters.octo.ui.nav

import androidx.navigation3.runtime.NavKey

// The pages that draw the sign-in screen.
fun isSignInRoute(route: NavKey?): Boolean =
    route is SignInRoute || route is EditConnectionRoute || route is ServerFormRoute || route is FamilyJoinRoute

// Whether the floating bar and the downloads pill show: not while the full
// player is open, not over a sign-in page, which has the whole screen, not
// over a page's open sheet, whose buttons sit where the bar floats, and not
// while multi-select is active and its selection bar sits in the same place.
fun barShown(playerOpen: Boolean, topRoute: NavKey?, pageSheetOpen: Boolean, selecting: Boolean = false): Boolean =
    !playerOpen && !isSignInRoute(topRoute) && !pageSheetOpen && !selecting

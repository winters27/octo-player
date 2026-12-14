package app.winters.octo.design

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import dev.chrisbanes.haze.HazeState

// The frame's material: the title bar, sidebar, side panel and player are
// one sheet of dark glass over the window's colours, meeting at hairlines.
// Unlike a glaze it has no lit rim of its own, so the pieces read as one
// frame rather than four floating panels. Dark enough that bright artwork
// behind never washes out the words on it; clear enough that the colour
// still shows.
val ChromeFilm: Color @Composable @ReadOnlyComposable get() = glassFilm(0.46f)

// The hairline where the frame meets the page.
val ChromeEdge: Color @Composable @ReadOnlyComposable get() = glassRim(0.07f)

// Lays the translucent chrome film over the window's ambient glow. Because
// the ambient glow behind the title bar, sidebar and side panel is already
// heavily blurred (110 dp cover wash or multi-pass mesh), drawing the film
// directly avoids redundant per-frame backdrop blurs during shell animations.
@Composable
fun Modifier.chromeFilm(backdrop: HazeState?): Modifier = this.background(ChromeFilm)

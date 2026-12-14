package app.winters.octo.radio

// A radio that arrives in two parts is mixed twice by the same RadioMix: the
// first part makes at most RADIO_FIRST_PICKS picks, then the whole answer makes
// the rest, spaced on from those picks, so the discovery share, the spacing and
// the outside and library rules hold over the whole radio.

const val RADIO_FIRST_PICKS = 10

fun firstRadioPicks(count: Int): Int = minOf(count, RADIO_FIRST_PICKS)

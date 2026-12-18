// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.platform

import android.content.Context
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.media.places.Places

// Not named `.gz`: the asset packager would unpack it and drop the extension.
private const val PLACES_ASSET = "places.tsv.gzip"

internal fun Context.bundledPlaces(): Places = assets.open(PLACES_ASSET).use(Places::load)

// SPDX-License-Identifier: GPL-3.0-or-later
import 'settings.dart';

enum StoragePart { previews, thumbnails, details, models, analysis, catalog, originalCache, other }

typedef StorageUse = Map<StoragePart, int>;

/// [days] is the engine's reckoning, today's use included; null with no limit set.
typedef PreviewEstimate = ({PreviewScope scope, int toDownload, int downloadBytes, int? days, int onPhoneBytes});

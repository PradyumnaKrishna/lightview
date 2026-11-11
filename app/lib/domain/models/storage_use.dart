// SPDX-License-Identifier: GPL-3.0-or-later
import 'settings.dart';

/// What Light View keeps on the phone, by kind.
enum StoragePart { previews, thumbnails, details, catalog, originalCache, other }

typedef StorageUse = Map<StoragePart, int>;

/// [days] is the engine's reckoning, today's use included; null with no limit set.
typedef PreviewEstimate = ({PreviewScope scope, int toDownload, int downloadBytes, int? days, int onPhoneBytes});

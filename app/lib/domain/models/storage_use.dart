// SPDX-License-Identifier: GPL-3.0-or-later
import 'settings.dart';

/// What Light View keeps on the phone, by kind.
enum StoragePart { previews, thumbnails, details, catalog, originalCache, other }

typedef StorageUse = Map<StoragePart, int>;

/// What a preview setting would cost: previews still to download, about how many bytes,
/// how many days at the daily limit (the engine's reckoning, today's use included), and
/// the space they all take on the phone once done.
typedef PreviewEstimate = ({PreviewScope scope, int toDownload, int downloadBytes, int days, int onPhoneBytes});

// SPDX-License-Identifier: GPL-3.0-or-later
import 'item_details.dart';
import 'opened.dart';
import 'people.dart';

/// [details] is null once the item is gone; [faces] is null while People is off.
typedef ViewerItem = ({Opened opened, ItemDetails? details, List<FaceInItem>? faces});

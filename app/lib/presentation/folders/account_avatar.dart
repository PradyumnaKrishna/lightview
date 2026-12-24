// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/drive_folders.dart';
import '../../ui/palette.dart';
import 'folders_text.dart';

class AccountAvatar extends StatelessWidget {
  const AccountAvatar(this.account, {super.key, this.size = 32});

  final DriveAccount account;
  final double size;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return CircleAvatar(
      radius: size / 2,
      backgroundColor: palette.raised,
      child: Text(
        accountName(account).characters.first.toUpperCase(),
        style: Theme.of(context).textTheme.labelLarge?.copyWith(color: palette.text),
      ),
    );
  }
}

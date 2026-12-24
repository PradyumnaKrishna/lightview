// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/drive_folders.dart';
import '../../providers/folders_providers.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'folders_text.dart';

/// The account's Google picture, fading in over its initial once there is one.
class AccountAvatar extends ConsumerWidget {
  const AccountAvatar(this.account, {super.key, this.size = 32});

  final DriveAccount account;
  final double size;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final palette = context.palette;
    final photo = ref.watch(accountPhotoProvider(account.email)).value;
    return ClipOval(
      child: SizedBox.square(
        dimension: size,
        child: Stack(
          fit: StackFit.expand,
          children: [
            ColoredBox(
              color: palette.raised,
              child: Center(
                child: Text(
                  accountName(account).characters.first.toUpperCase(),
                  style: Theme.of(context).textTheme.labelLarge?.copyWith(color: palette.text),
                ),
              ),
            ),
            if (photo != null)
              Image.file(
                File(photo),
                fit: BoxFit.cover,
                excludeFromSemantics: true,
                frameBuilder: (_, child, frame, synchronous) => synchronous
                    ? child
                    : AnimatedOpacity(opacity: frame == null ? 0 : 1, duration: Motion.fast, child: child),
                errorBuilder: (_, _, _) => const SizedBox.shrink(),
              ),
          ],
        ),
      ),
    );
  }
}

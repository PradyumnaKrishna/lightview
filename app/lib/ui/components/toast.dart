// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

enum ToastKind { info, success, error }

/// Shows [message] for three seconds as Immich's toast does (`ImmichToast`): a
/// [ToastBox] centred above the bottom of the screen. A new toast replaces the one
/// showing. Without an [action] it never takes a tap; with one (such as Undo) only its box does.
///
/// With [until], it is work under way: a turning ring instead of the icon, and it stays
/// until [until] completes (or a newer toast, such as the work's result, replaces it).
void showToast(
  BuildContext context,
  String message, {
  ToastKind kind = ToastKind.info,
  (String label, VoidCallback onPressed)? action,
  Future<void>? until,
}) {
  final overlay = Overlay.of(context, rootOverlay: true);
  _remove();
  late final OverlayEntry entry;
  entry = OverlayEntry(
    builder: (context) => _Toast(
      message: message,
      kind: kind,
      action: action,
      until: until,
      onDone: () {
        if (_showing == entry) _remove();
      },
    ),
  );
  _showing = entry;
  _toastShowing.value = true;
  overlay.insert(entry);
}

OverlayEntry? _showing;

final ValueListenable<bool> toastShowing = _toastShowing;
final _toastShowing = ValueNotifier(false);

void _remove() {
  final entry = _showing;
  _showing = null;
  _toastShowing.value = false;
  if (entry != null && entry.mounted) entry.remove();
}

final _clearance = ValueNotifier<double>(0);

class ToastClearance extends StatefulWidget {
  const ToastClearance({super.key, required this.height, required this.child});

  final double height;
  final Widget child;

  @override
  State<ToastClearance> createState() => _ToastClearanceState();
}

class _ToastClearanceState extends State<ToastClearance> {
  // After the frame: the toast is another subtree, which mustn't rebuild mid-build.
  void _set(double height) => WidgetsBinding.instance.addPostFrameCallback((_) => _clearance.value = height);

  @override
  void initState() {
    super.initState();
    _set(widget.height);
  }

  @override
  void didUpdateWidget(ToastClearance old) {
    super.didUpdateWidget(old);
    if (old.height != widget.height) _set(widget.height);
  }

  @override
  void dispose() {
    _set(0);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => widget.child;
}

/// The toast's look, also the viewer's original pill: a rounded box with a thin outline,
/// [icon] and bold accent text ([child]), then [trailing] (a toast's action). Tappable
/// when [onTap] is set.
class ToastBox extends StatelessWidget {
  const ToastBox({super.key, required this.icon, required this.child, this.trailing, this.onTap});

  final Widget icon;
  final Widget child;
  final Widget? trailing;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final colors = Theme.of(context).colorScheme;
    final trailing = this.trailing;
    return Material(
      color: colors.surfaceContainer,
      shape: RoundedRectangleBorder(
        borderRadius: const BorderRadius.all(Radius.circular(Space.l)),
        side: BorderSide(color: colors.outline.withValues(alpha: .5)),
      ),
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        onTap: onTap,
        child: Padding(
          padding: EdgeInsets.fromLTRB(20, Space.m, trailing == null ? 20 : Space.s, Space.m),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              icon,
              const SizedBox(width: Space.m),
              Flexible(
                child: DefaultTextStyle.merge(
                  style: TextStyle(color: palette.accent, fontWeight: FontWeight.w600, fontSize: 14),
                  child: child,
                ),
              ),
              if (trailing != null) ...[const SizedBox(width: Space.s), trailing],
            ],
          ),
        ),
      ),
    );
  }
}

class _Toast extends StatefulWidget {
  const _Toast({
    required this.message,
    required this.kind,
    required this.action,
    required this.until,
    required this.onDone,
  });

  final String message;
  final ToastKind kind;
  final (String, VoidCallback)? action;
  final Future<void>? until;
  final VoidCallback onDone;

  @override
  State<_Toast> createState() => _ToastState();
}

class _ToastState extends State<_Toast> {
  static const _shown = Duration(seconds: 3);
  static const _fade = Duration(milliseconds: 200);

  bool _visible = false;

  late Timer _timer;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) setState(() => _visible = true);
    });
    final until = widget.until;
    if (until == null) {
      _timer = Timer(_shown, _hide);
    } else {
      _timer = Timer(Duration.zero, () {});
      until.whenComplete(() {
        if (mounted) _timer = Timer(_fade, _hide);
      }).ignore();
    }
  }

  void _hide() {
    _timer.cancel();
    if (!mounted) return;
    setState(() => _visible = false);
    _timer = Timer(_fade, widget.onDone);
  }

  @override
  void dispose() {
    _timer.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final action = widget.action;
    return ValueListenableBuilder(
      valueListenable: _clearance,
      builder: (context, clearance, toast) => Positioned(
        left: Space.xl,
        right: Space.xl,
        bottom: math.max(150, clearance + Space.l) + MediaQuery.viewInsetsOf(context).bottom,
        child: toast!,
      ),
      child: IgnorePointer(
        ignoring: action == null || !_visible,
        child: AnimatedOpacity(
          opacity: _visible ? 1 : 0,
          duration: _fade,
          child: Center(
            child: ToastBox(
              icon: switch (widget.kind) {
                _ when widget.until != null => SizedBox.square(
                  dimension: IconSizes.regular,
                  child: Padding(
                    padding: const EdgeInsets.all(3),
                    child: CircularProgressIndicator(strokeWidth: 2.5, color: palette.accent),
                  ),
                ),
                ToastKind.info => Icon(Icons.info_outline_rounded, color: palette.accent),
                ToastKind.success => Icon(Icons.check_circle_rounded, color: palette.success),
                ToastKind.error => Icon(Icons.error_outline_rounded, color: palette.danger),
              },
              trailing: action == null
                  ? null
                  : TextButton(
                      onPressed: () {
                        action.$2();
                        _hide();
                      },
                      child: Text(action.$1),
                    ),
              child: Text(widget.message),
            ),
          ),
        ),
      ),
    );
  }
}

// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';
import '../typography.dart';
import 'spinner.dart';

enum ToastKind { info, success, error }

void showToast(
  BuildContext context,
  String message, {
  ToastKind kind = ToastKind.info,
  (String label, VoidCallback onPressed)? action,
  Future<void>? until,
  ValueListenable<String>? live,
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
      live: live,
      onDone: () {
        if (_showing == entry) _remove();
      },
      // Torn down with its overlay (the app closing, or a test ending) rather than
      // removed: forget it after this frame, so the pill doesn't keep stepping aside.
      onDisposed: () {
        if (_showing != entry) return;
        _showing = null;
        scheduleMicrotask(() => _toastShowing.value = _showing != null);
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

  /// A thin outline, half strength, so the box keeps an edge on a page of its own colour.
  static const double _outlineOpacity = .5;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final trailing = this.trailing;
    return Material(
      color: colors.surfaceContainer,
      shape: RoundedRectangleBorder(
        borderRadius: const BorderRadius.all(Radius.circular(Space.l)),
        side: BorderSide(color: colors.outline.withValues(alpha: _outlineOpacity)),
      ),
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        onTap: onTap,
        child: Padding(
          padding: EdgeInsets.fromLTRB(Space.l, Space.m, trailing == null ? Space.l : Space.s, Space.m),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              icon,
              const SizedBox(width: Space.m),
              Flexible(
                child: DefaultTextStyle.merge(
                  style: theme.textTheme.labelLarge?.merge(context.textStyles.strong).copyWith(color: palette.accent),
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
    required this.live,
    required this.onDone,
    required this.onDisposed,
  });

  final String message;
  final ValueListenable<String>? live;
  final ToastKind kind;
  final (String, VoidCallback)? action;
  final Future<void>? until;
  final VoidCallback onDone;
  final VoidCallback onDisposed;

  @override
  State<_Toast> createState() => _ToastState();
}

class _ToastState extends State<_Toast> {
  static const _shown = Duration(seconds: 3);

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
        if (mounted) _timer = Timer(Motion.normal, _hide);
      }).ignore();
    }
  }

  void _hide() {
    _timer.cancel();
    if (!mounted) return;
    setState(() => _visible = false);
    _timer = Timer(Motion.normal, widget.onDone);
  }

  @override
  void dispose() {
    _timer.cancel();
    widget.onDisposed();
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
          duration: Motion.normal,
          child: Center(
            child: ToastBox(
              icon: switch (widget.kind) {
                // In an icon's box, so the text doesn't move when the work ends.
                _ when widget.until != null => SizedBox.square(
                  dimension: IconSizes.regular,
                  child: Center(child: Spinner(color: palette.accent)),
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
              child: switch (widget.live) {
                null => Text(widget.message),
                final live => ValueListenableBuilder(valueListenable: live, builder: (_, line, _) => Text(line)),
              },
            ),
          ),
        ),
      ),
    );
  }
}

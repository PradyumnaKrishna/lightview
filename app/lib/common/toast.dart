// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

/// What a toast says, which sets its icon and colour.
enum ToastType { info, success, error }

/// Shows [message] for a few seconds as Immich's toast does (`ImmichToast`): a rounded
/// box in the surface colour with a thin outline, a coloured icon and bold text,
/// centred above the bottom of the screen, and never in the way of a tap. A new toast
/// replaces the one showing.
void showToast(BuildContext context, String message, {ToastType type = ToastType.info}) {
  final overlay = Overlay.of(context, rootOverlay: true);
  _removeToast();
  late final OverlayEntry entry;
  entry = OverlayEntry(
    builder: (context) => _Toast(
      message: message,
      type: type,
      onDone: () {
        if (_showing == entry) _removeToast();
      },
    ),
  );
  _showing = entry;
  overlay.insert(entry);
}

OverlayEntry? _showing;

void _removeToast() {
  final entry = _showing;
  _showing = null;
  if (entry != null && entry.mounted) entry.remove();
}

/// The look of [showToast], also used for the viewer's pill: [child] after an icon.
class ToastBox extends StatelessWidget {
  const ToastBox({super.key, required this.icon, required this.child, this.onTap});

  final Widget icon;
  final Widget child;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return Material(
      color: colors.surfaceContainer,
      shape: RoundedRectangleBorder(
        borderRadius: const BorderRadius.all(Radius.circular(16)),
        side: BorderSide(color: colors.outline.withValues(alpha: .5)),
      ),
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        onTap: onTap,
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 12),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              icon,
              const SizedBox(width: 12),
              Flexible(
                child: DefaultTextStyle.merge(
                  style: TextStyle(color: colors.primary, fontWeight: FontWeight.w600, fontSize: 14),
                  child: child,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _Toast extends StatefulWidget {
  const _Toast({required this.message, required this.type, required this.onDone});

  final String message;
  final ToastType type;
  final VoidCallback onDone;

  @override
  State<_Toast> createState() => _ToastState();
}

class _ToastState extends State<_Toast> {
  bool _shown = false;

  /// Fades it out after three seconds, then removes it; cancelled if a newer toast
  /// removes it first.
  late Timer _timer;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) setState(() => _shown = true);
    });
    _timer = Timer(const Duration(seconds: 3), () {
      setState(() => _shown = false);
      _timer = Timer(const Duration(milliseconds: 200), widget.onDone);
    });
  }

  @override
  void dispose() {
    _timer.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final icon = switch (widget.type) {
      ToastType.info => Icon(Icons.info_outline_rounded, color: colors.primary),
      ToastType.success => const Icon(Icons.check_circle_rounded, color: Color(0xFF4E8C7C)),
      ToastType.error => const Icon(Icons.error_outline_rounded, color: Color(0xFFF0A29C)),
    };
    return Positioned(
      left: 24,
      right: 24,
      bottom: 150 + MediaQuery.viewInsetsOf(context).bottom,
      child: IgnorePointer(
        child: AnimatedOpacity(
          opacity: _shown ? 1 : 0,
          duration: const Duration(milliseconds: 200),
          child: Center(
            child: ToastBox(icon: icon, child: Text(widget.message)),
          ),
        ),
      ),
    );
  }
}

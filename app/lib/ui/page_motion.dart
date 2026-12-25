// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'tokens.dart';

/// How a page opens: there at once, with only its [PageContent] coming in. Closed, it shrinks a little and fades away.
class PageMotion extends PageTransitionsBuilder {
  const PageMotion();

  @override
  Duration get transitionDuration => Duration.zero;

  @override
  Duration get reverseTransitionDuration => Motion.fast;

  @override
  Widget buildTransitions<T>(
    PageRoute<T> route,
    BuildContext context,
    Animation<double> animation,
    Animation<double> secondaryAnimation,
    Widget child,
  ) => _Moving(route: route, animation: animation, move: _leave, child: child);

  static Widget _leave(double shown, Widget page) {
    final left = ((1 - shown) / _MovingState.held).clamp(0.0, 1.0);
    return Opacity(
      opacity: (shown / (1 - _MovingState.held)).clamp(0, 1),
      child: Transform.scale(
        scale: 1 - 0.1 * left,
        child: ClipRRect(
          borderRadius: BorderRadius.circular(Radii.xl * left),
          clipBehavior: left == 0 ? Clip.none : Clip.antiAlias,
          child: page,
        ),
      ),
    );
  }
}

/// A page that is a task to finish or leave, with a close button: it comes up from below and goes back down.
class RisePage<T> extends Page<T> {
  const RisePage({super.key, required this.child});

  final Widget child;

  @override
  Route<T> createRoute(BuildContext context) => _RiseRoute(page: this);
}

class _RiseRoute<T> extends PageRoute<T> {
  _RiseRoute({required RisePage<T> page}) : super(settings: page);

  @override
  Color? get barrierColor => null;

  @override
  String? get barrierLabel => null;

  @override
  bool get maintainState => true;

  @override
  Duration get transitionDuration => Motion.slow;

  @override
  Duration get reverseTransitionDuration => Motion.normal;

  @override
  Widget buildPage(BuildContext context, Animation<double> animation, Animation<double> secondaryAnimation) =>
      (settings as RisePage<T>).child;

  @override
  Widget buildTransitions(
    BuildContext context,
    Animation<double> animation,
    Animation<double> secondaryAnimation,
    Widget child,
  ) => _Moving(
    route: this,
    animation: animation,
    move: (shown, page) => FractionalTranslation(translation: Offset(0, 1 - shown), child: page),
    child: child,
  );
}

/// Follows the route's animation, and Android's back gesture, which Flutter hands only to its own transitions.
class _Moving extends StatefulWidget {
  const _Moving({required this.route, required this.animation, required this.move, required this.child});

  final PageRoute<dynamic> route;
  final Animation<double> animation;

  /// Places the page when it is shown so far, from 0 to 1.
  final Widget Function(double shown, Widget page) move;
  final Widget child;

  @override
  State<_Moving> createState() => _MovingState();
}

class _MovingState extends State<_Moving> with WidgetsBindingObserver {
  /// How far a whole swipe takes the route's animation back: a preview, which letting go finishes.
  static const _preview = 0.4;

  /// How much of the page a whole swipe takes away.
  static final double held = 1 - Motion.enter.transform(1 - _preview);

  /// How much of the page showed when the gesture let go: the route's own animation starts over from full there.
  double _released = 1;

  double get _shown {
    final curve = widget.animation.status == AnimationStatus.reverse ? Motion.exit : Motion.enter;
    return _released * curve.transform(widget.animation.value);
  }

  static double _progress(PredictiveBackEvent event) => 1 - event.progress * _preview;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  bool handleStartBackGesture(PredictiveBackEvent backEvent) {
    final route = widget.route;
    if (backEvent.isButtonEvent || !route.isCurrent || !route.popGestureEnabled) return false;
    route.handleStartBackGesture(progress: _progress(backEvent));
    return true;
  }

  @override
  void handleUpdateBackGestureProgress(PredictiveBackEvent backEvent) =>
      widget.route.handleUpdateBackGestureProgress(progress: _progress(backEvent));

  @override
  void handleCancelBackGesture() => widget.route.handleCancelBackGesture();

  @override
  void handleCommitBackGesture() {
    _released = _shown;
    widget.route.handleCommitBackGesture();
  }

  @override
  Widget build(BuildContext context) => AnimatedBuilder(
    animation: widget.animation,
    child: widget.child,
    builder: (context, child) => widget.move(_shown, child!),
  );
}

/// What comes in on a page that is there at once: it fades in and rises a little, once. On a tab, or a page that comes
/// up as a whole, it is there already.
class PageContent extends StatefulWidget {
  const PageContent({super.key, required this.child});

  final Widget child;

  @override
  State<PageContent> createState() => _PageContentState();
}

class _PageContentState extends State<PageContent> with SingleTickerProviderStateMixin {
  static const double _rise = 16;

  late final _opening = AnimationController(vsync: this, duration: Motion.normal);
  late final _shown = CurvedAnimation(parent: _opening, curve: Motion.enter);

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (_opening.status != AnimationStatus.dismissed) return;
    final route = ModalRoute.of(context);
    if (route == null || route.isFirst || route.animation!.isAnimating) {
      _opening.value = 1;
    } else {
      unawaited(_opening.forward());
    }
  }

  @override
  void dispose() {
    _shown.dispose();
    _opening.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => AnimatedBuilder(
    animation: _shown,
    child: widget.child,
    builder: (context, child) => Opacity(
      opacity: _shown.value,
      child: Transform.translate(offset: Offset(0, _rise * (1 - _shown.value)), child: child),
    ),
  );
}

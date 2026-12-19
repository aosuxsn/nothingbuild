import 'dart:async';
import 'dart:math' as math;
import 'dart:ui' as ui show ImageFilter;
import 'package:flutter/material.dart' hide Text;
import 'package:flutter/services.dart';
import 'package:flutter/physics.dart' show SpringSimulation;
import 'package:flutter/rendering.dart' show ScrollDirection;
import 'package:flutter/foundation.dart' show ValueListenable;
import 'package:flutter/cupertino.dart' show CupertinoPageRoute;
import 'api.dart';
import 'signing_key.dart';
import 'config.dart';
import 'integrity.dart';
import 'quick/quick_builder.dart';
import 'quick/jar_setup.dart';
import 'notices.dart';
import 'notify.dart';
import 'push.dart';
import 'store.dart';
import 'theme.dart';
import 'screens/build_page.dart';
import 'screens/share_page.dart';
import 'screens/store_page.dart';
import 'widgets.dart';
import 'anim.dart';
import 'intro.dart';
import 'screens/home.dart';
import 'screens/host_page.dart';
import 'screens/code_home.dart';
import 'screens/create_sheet.dart';
import 'screens/menu_drawer.dart';
import 'screens/message_page.dart';
import 'screens/updates_page.dart';
import 'screens/tour.dart';
import 'tr.dart';
import 'appearance.dart';
import 'accent.dart';

void main() {
  // Draw something immediately so the app can never sit on the native splash forever.
  runZonedGuarded(() {
    WidgetsFlutterBinding.ensureInitialized();
    FlutterError.onError = (d) => FlutterError.presentError(d);
    SystemChrome.setSystemUIOverlayStyle(const SystemUiOverlayStyle(
      statusBarColor: Colors.transparent,
      statusBarIconBrightness: Brightness.light,
      systemNavigationBarColor: Color(0xFF111111),
      systemNavigationBarIconBrightness: Brightness.light,
    ));
    runApp(const WzhApp());
  }, (e, st) => debugPrint('Uncaught: $e\n$st'));
}

/// Runs Api.init() AFTER the first frame, with a timeout, and shows any error on screen.
class Boot extends StatefulWidget {
  const Boot({super.key});
  @override
  State<Boot> createState() => _BootState();
}

class _BootState extends State<Boot> with WidgetsBindingObserver {
  bool ready = false, held = false, introDone = false, tampered = false;
  String? error;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _start();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _verify();
      ChatNotifier.i.poke();
    }
  }

  /// Blocks the app only when the signature was read and is not one of the trusted ones.
  Future<void> _verify() async {
    final v = await AppIntegrity.verdict();
    if (mounted && tampered != (v == IntegrityVerdict.tampered)) setState(() => tampered = v == IntegrityVerdict.tampered);
  }

  Future<void> _start() async {
    setState(() => error = null);
    try {
      // Don't wait for the server check: open on the first server now and pick the best one in the
      // background. If another server is chosen, the session token is renewed from it.
      final firstBase = kApiBase;
      pickApiBase().then((_) {
        if (kApiBase != firstBase) Api.i.token(refresh: true).then((_) {}, onError: (_) {});
      }, onError: (_) {});
      await Api.i.init().timeout(const Duration(seconds: 10));
      Appearance.i.load();
      Accent.i.load();
      Lang.i.load();
      ChatNotifier.i.start();
      ChatPush.i.start();
      if (mounted) setState(() => ready = true);
      _verify();
    } catch (e, st) {
      if (mounted) setState(() => error = 'Couldn\u2019t start the app. Check your connection and try again.');
    }
  }

  @override
  Widget build(BuildContext context) {
    if (tampered) return TamperedScreen(onRetry: _verify);
    if (error != null) return _errorView();
    // The home screen is only built once the intro's animation is over and the app has loaded,
    // so building it never competes with the animation. The intro then fades away to reveal it.
    final shellUp = ready && held;
    return Stack(fit: StackFit.expand, children: [
      if (shellUp) const Shell(key: ValueKey('shell')),
      if (!introDone)
        IntroSplash(
          key: const ValueKey('intro'),
          reveal: shellUp,
          onHold: () { if (mounted) setState(() => held = true); },
          onDone: () {
            if (!mounted) return;
            setState(() => introDone = true);
            // Quiet background work waits until the intro is over so it can't cause a hitch.
            Future.delayed(const Duration(seconds: 2), () => QuickBuild.prefetch());
          },
        ),
    ]);
  }

  Widget _errorView() => Scaffold(
        backgroundColor: C.bg,
        body: Center(
          child: Padding(
            padding: const EdgeInsets.all(24),
            child: Column(mainAxisSize: MainAxisSize.min, children: [
              Text('Startup problem', style: inter(20, w: FontWeight.w700)),
              const SizedBox(height: 12),
              Flexible(child: SingleChildScrollView(child: Text(error!, style: inter(12, c: C.muted)))),
              const SizedBox(height: 16),
              Pressable(
                onTap: _start,
                child: Container(
                  height: 48, width: 160, alignment: Alignment.center,
                  decoration: BoxDecoration(color: C.tealBtn, borderRadius: BorderRadius.circular(999)),
                  child: Text('Try again', style: inter(17, w: FontWeight.w700, c: C.onTeal)),
                ),
              ),
            ]),
          ),
        ),
      );
}

class WzhApp extends StatelessWidget {
  const WzhApp({super.key});
  @override
  Widget build(BuildContext context) => LangScope(
        notifier: Lang.i.tick,
        child: MaterialApp(
        debugShowCheckedModeBanner: false,
        title: 'WZH 2 APK',
        theme: buildTheme(),
        scrollBehavior: const _NoGlow(),
        builder: (c, w) => LightLayer(
          child: Listener(
            behavior: HitTestBehavior.translucent,
            onPointerDown: (e) => LastTap.set(e.position),
            child: MediaQuery(
              data: MediaQuery.of(c).copyWith(textScaler: TextScaler.noScaling),
              child: _KeyboardGuard(child: w!),
            ),
          ),
        ),
        home: const Boot(),
      ),
      );
}

/// Fixes text fields that stay highlighted (teal ring, cursor, selection handles) after the
/// keyboard is closed: when the keyboard goes away the field is unfocused, and tapping empty
/// space unfocuses it too.
class _KeyboardGuard extends StatefulWidget {
  final Widget child;
  const _KeyboardGuard({required this.child});
  @override
  State<_KeyboardGuard> createState() => _KeyboardGuardState();
}

class _KeyboardGuardState extends State<_KeyboardGuard> with WidgetsBindingObserver {
  double _last = 0;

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
  void didChangeMetrics() {
    final views = WidgetsBinding.instance.platformDispatcher.views;
    if (views.isEmpty) return;
    final v = views.first.viewInsets.bottom;
    if (_last > 0 && v == 0) FocusManager.instance.primaryFocus?.unfocus();
    _last = v;
  }

  @override
  Widget build(BuildContext context) => GestureDetector(
        behavior: HitTestBehavior.translucent,
        onTap: () => FocusManager.instance.primaryFocus?.unfocus(),
        child: widget.child,
      );
}

class _NoGlow extends MaterialScrollBehavior {
  const _NoGlow();
  @override
  Widget buildOverscrollIndicator(BuildContext context, Widget child, ScrollableDetails details) => child;
  @override
  ScrollPhysics getScrollPhysics(BuildContext context) => const IosScrollPhysics(parent: AlwaysScrollableScrollPhysics());
}

class Shell extends StatefulWidget {
  const Shell({super.key});
  @override
  State<Shell> createState() => _ShellState();
}

class _ShellState extends State<Shell> with WidgetsBindingObserver {
  bool _admin = false; // the floating Admin message card
  bool _fabUp = true;
  bool _holdResize = false; // keeps the screen behind the Admin chat from resizing with the keyboard
  int tab = ShellNav.tab.value; // (Message is now a floating card) 0 Message, 1 Home, 2 Host, 4 Code (3 Updates opens from the menu)

  void _sync() {
    if (mounted && tab != ShellNav.tab.value) {
      setState(() {
        tab = ShellNav.tab.value;
        _fabUp = true;
      });
    }
  }

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    ShellNav.tab.addListener(_sync);
    Store.i.refreshLimit();
    Store.i.refreshHistory();
    SigningKeys.i.syncWithAccount(); // restore this account's signing key after a reinstall
    // A build that was still running when the app was closed: go straight back to it.
    WidgetsBinding.instance.addPostFrameCallback((_) {
      final id = Store.i.activeJobId;
      Future<void>? tour;
      if (id != null && mounted) {
        Navigator.of(context).push(CupertinoPageRoute(builder: (_) => BuildPage(jobId: id, appName: 'Your app')));
      } else if (!tourSeen() && mounted) {
        tour = showTour(context);
      }
      // The same announcement popups the HTML app shows (What's new + new APK version).
      Future.delayed(const Duration(milliseconds: 720), () async {
        if (!mounted) return;
        await Notices.check(context, force: true);
        // First launch: after the tour and the announcements, download android.jar (build resources)
        // with a progress popup. Skipped when it is already on the phone or a build is running.
        if (tour != null) await tour;
        if (mounted && id == null) JarSetup.maybeShow(context);
      });
      Future.delayed(const Duration(milliseconds: 1600), () async {
        if (!mounted) return;
        await Store.i.refreshLimit();
        if (mounted) Notices.checkRefund(context);
      });
    });
  }

  @override
  void dispose() {
    ShellNav.tab.removeListener(_sync);
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      Store.i.refreshHistory();
      Store.i.refreshLimit().then((_) {
        if (mounted) Notices.checkRefund(context);
      });
      if (mounted) Notices.check(context);
    }
  }

  @override
  Widget build(BuildContext context) {
    final kb = MediaQuery.of(context).viewInsets.bottom;
    // While the Admin chat is open the screen behind it stays still (it must not resize with the
    // keyboard); the chat itself rides on top of the keyboard. Resizing resumes once the keyboard is gone.
    if (_admin) {
      _holdResize = true;
    } else if (kb == 0) {
      _holdResize = false;
    }
    return PopScope(
      canPop: !_admin,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop && _admin) setState(() => _admin = false);
      },
      child: Stack(fit: StackFit.expand, children: [
      Scaffold(
      extendBody: true,
      resizeToAvoidBottomInset: !_holdResize,
      body: MediaQuery(
        data: MediaQuery.of(context).copyWith(
          padding: MediaQuery.of(context).padding.copyWith(
            bottom: (kb > 0 && !_holdResize) ? 0 : _Nav.height + MediaQuery.of(context).padding.bottom,
          ),
        ),
        child: SafeArea(
        bottom: false,
        child: Stack(children: [
          Stack(children: [
            // All tabs stay alive (state is kept); the shown one fades and eases in. The Store page
            // reaches up under the top bar (so it floats see-through); the others sit below it.
            Positioned.fill(
              child: Stack(fit: StackFit.expand, children: [
                Padding(padding: const EdgeInsets.only(top: 48), child: _TabPane(visible: tab == 1, child: const HomeScreen())),
                Padding(padding: const EdgeInsets.only(top: 48), child: _TabPane(visible: tab == 2, child: HostPage(embedded: true, visible: tab == 2))),
                Padding(padding: const EdgeInsets.only(top: 48), child: _TabPane(visible: tab == ShellNav.share, child: SharePage(embedded: true, visible: tab == ShellNav.share))),
                NotificationListener<UserScrollNotification>(
                  onNotification: (n) {
                    if (n.metrics.axis == Axis.vertical) {
                      if (n.direction == ScrollDirection.reverse && _fabUp) {
                        setState(() => _fabUp = false);
                      } else if (n.direction == ScrollDirection.forward && !_fabUp) {
                        setState(() => _fabUp = true);
                      }
                    }
                    return false;
                  },
                  child: _TabPane(visible: tab == ShellNav.store, child: StorePage(embedded: true, visible: tab == ShellNav.store, topInset: 48)),
                ),
                Padding(padding: const EdgeInsets.only(top: 48), child: _TabPane(visible: tab == ShellNav.code, child: const CodeHome())),
              ]),
            ),
            Positioned(
              top: 0, left: 0, right: 0,
              child: TopBar(transparent: tab == ShellNav.store, onMenu: () => showIosDrawer(context, (_) => const MenuDrawer())),
            ),
          ]),
          Positioned(
            right: 17,
            // Same rule as the Publish button: the body runs behind the floating bar (extendBody), so lift the
            // Help button above the bar. With the keyboard up the bar stays where it is, under the keyboard, so it drops back down.
            bottom: (kb > 0 && !_holdResize) ? 12 : _Nav.height + MediaQuery.of(context).padding.bottom + 8,
            child: ValueListenableBuilder<bool>(
              valueListenable: Store.i.botHidden,
              builder: (_, hidden, __) {
                final show = !hidden && tab == 1 && !_admin;
                return IgnorePointer(
                  ignoring: !show,
                  child: AnimatedScale(
                    scale: show ? 1 : 0,
                    duration: const Duration(milliseconds: 300),
                    curve: iosCurve,
                    child: AnimatedOpacity(
                      opacity: show ? 1 : 0,
                      duration: const Duration(milliseconds: 180),
                      child: Stack(clipBehavior: Clip.none, children: [
                        ChatFab(
                          pulse: Api.i.prefs.getString('chatFabSeen') != '1',
                          onTap: () {
                            Api.i.prefs.setString('chatFabSeen', '1');
                            setState(() => _admin = true);
                          },
                        ),
                        Positioned(
                          right: -2,
                          top: -2,
                          child: ValueListenableBuilder<int>(
                            valueListenable: ChatNotifier.unread,
                            builder: (_, n, __) => n > 0
                                ? IgnorePointer(
                                    child: Container(
                                      constraints: const BoxConstraints(minWidth: 20, minHeight: 20),
                                      padding: const EdgeInsets.symmetric(horizontal: 5),
                                      alignment: Alignment.center,
                                      decoration: BoxDecoration(
                                        color: const Color(0xFFE8202E),
                                        borderRadius: BorderRadius.circular(10),
                                        border: Border.all(color: const Color(0xFF0A0A0A), width: 2),
                                      ),
                                      child: Text(n > 9 ? '9+' : '$n', style: inter(11, w: FontWeight.w800, c: Colors.white)),
                                    ),
                                  )
                                : const SizedBox.shrink(),
                          ),
                        ),
                      ]),
                    ),
                  ),
                );
              },
            ),
          ),
          Positioned(
            right: 12,
            bottom: (kb > 0 && !_holdResize) ? 12 : _Nav.height + MediaQuery.of(context).padding.bottom + 8,
            child: ValueListenableBuilder<bool>(
              valueListenable: StoreMenu.closed,
              builder: (context, storeClosed, _) => IgnorePointer(
              ignoring: !(tab == ShellNav.store && !_admin && _fabUp && !storeClosed),
              child: AnimatedScale(
                scale: (tab == ShellNav.store && !_admin && _fabUp && !storeClosed) ? 1 : 0,
                duration: const Duration(milliseconds: 300),
                curve: iosCurve,
                child: AnimatedOpacity(
                  opacity: (tab == ShellNav.store && !_admin && _fabUp && !storeClosed) ? 1 : 0,
                  duration: const Duration(milliseconds: 180),
                  child: Semantics(
                    button: true,
                    label: 'Publish',
                    child: Pressable(
                      scale: .94,
                      onTap: () {
                        HapticFeedback.selectionClick();
                        StoreMenu.openPublish?.call();
                      },
                      child: Container(
                        height: 52,
                        color: Colors.transparent,
                        alignment: Alignment.center,
                        child: Container(
                          height: 44,
                          padding: const EdgeInsets.symmetric(horizontal: 20),
                          alignment: Alignment.center,
                          decoration: BoxDecoration(
                            color: const Color(0xFFA8C7FA),
                            borderRadius: BorderRadius.circular(22),
                            boxShadow: const [BoxShadow(color: Color(0x59000000), blurRadius: 8, offset: Offset(0, 3))],
                          ),
                          child: Text('Publish', style: inter(15, w: FontWeight.w600, c: const Color(0xFF062E6F))),
                        ),
                      ),
                    ),
                  ),
                ),
              ),
              ),
            ),
          ),
        ]),
        ),
      ),
    ),
      // The bar is pinned to the screen bottom (not the Scaffold's bottom slot, which would lift it above the
      // keyboard). With the keyboard open it simply stays put underneath it.
      Positioned(
        left: 0, right: 0, bottom: 0,
        child: Material(type: MaterialType.transparency, child: _Nav(index: tab, onTap: ShellNav.go)),
      ),
      Positioned.fill(child: _adminOverlay(context)),
    ]));
  }

  /// The Admin chat: a tall sheet that rides on top of the keyboard, like a messaging app.
  Widget _adminOverlay(BuildContext context) {
    final mq = MediaQuery.of(context);
    final kb = mq.viewInsets.bottom;
    final safeBottom = kb > 0 ? 0.0 : mq.padding.bottom;
    final avail = (mq.size.height - kb - mq.padding.top - 12).clamp(140.0, double.infinity).toDouble();
    return IgnorePointer(
      ignoring: !_admin,
      child: AnimatedOpacity(
        opacity: _admin ? 1 : 0,
        duration: Duration(milliseconds: _admin ? 220 : 160),
        curve: Curves.easeOut,
        child: Material(
          type: MaterialType.transparency,
          child: Stack(children: [
            Positioned.fill(
              child: GestureDetector(
                behavior: HitTestBehavior.opaque,
                onTap: () {
                  FocusManager.instance.primaryFocus?.unfocus();
                  setState(() => _admin = false);
                },
                child: const ColoredBox(color: Color(0x80000000)),
              ),
            ),
            Positioned(
              left: 0,
              right: 0,
              bottom: kb,
              height: avail,
              child: AnimatedSlide(
                offset: _admin ? Offset.zero : const Offset(0, .05),
                duration: const Duration(milliseconds: 300),
                curve: iosCurve,
                child: Container(
                  padding: EdgeInsets.only(bottom: safeBottom),
                  decoration: BoxDecoration(
                    color: const Color(0xFF151516),
                    borderRadius: const BorderRadius.vertical(top: Radius.circular(28)),
                    border: Border.all(color: C.line),
                    boxShadow: const [BoxShadow(color: Color(0x99000000), blurRadius: 30, offset: Offset(0, -6))],
                  ),
                  clipBehavior: Clip.antiAlias,
                  child: TickerMode(
                    enabled: _admin,
                    child: MessagePage(open: _admin, onClose: () {
                      FocusManager.instance.primaryFocus?.unfocus();
                      setState(() => _admin = false);
                    }),
                  ),
                ),
              ),
            ),
          ]),
        ),
      ),
    );
  }
}

/// Bottom bar: a floating pill with four tabs (Build, Code, Host, Share) and a separate round Store button
/// next to it. One lighter pill slides between the tabs on a spring (it keeps the speed of the last tap, so it
/// can overshoot a little and settle). The selected tab shows its icon and name; the others are icons only.
class _Nav extends StatefulWidget {
  final int index;
  final ValueChanged<int> onTap;
  const _Nav({required this.index, required this.onTap});

  static const _idle = Color(0xFFD9D9DE);
  // Follows the theme accent (Settings > Appearance), so the selected tab changes colour with it.
  static Color get _act => Accent.i.base;
  static const double _bar = 64, _gap = 12, _top = 8, _bottom = 12, _fab = 64;
  /// Height of the bar without the system inset (the Publish button above it uses this).
  static const double height = _top + _bar + _bottom;

  @override
  State<_Nav> createState() => _NavState();
}

class _NavState extends State<_Nav> with TickerProviderStateMixin {
  // Slot of each tab in the pill. The Store button is outside the pill, so it has no slot (-1).
  static int _slot(int tab) => tab == ShellNav.home ? 0 : tab == ShellNav.code ? 1 : tab == ShellNav.host ? 2 : tab == ShellNav.share ? 3 : -1;

  late final AnimationController _p = AnimationController.unbounded(vsync: this, value: math.max(0, _slot(widget.index)).toDouble());
  late final AnimationController _show = AnimationController.unbounded(vsync: this, value: _slot(widget.index) >= 0 ? 1 : 0);
  static final _move = IosSpring.snappy(.34);
  static final _fade = IosSpring.smooth(.28);

  @override
  void didUpdateWidget(_Nav old) {
    super.didUpdateWidget(old);
    if (old.index == widget.index) return;
    final s = _slot(widget.index);
    if (s >= 0) {
      // Coming back from the Store tab: the pill is hidden, so it appears in place instead of sliding in.
      if (_show.value < .05) _p.value = s.toDouble();
      _p.animateWith(SpringSimulation(_move, _p.value, s.toDouble(), _p.velocity));
      _show.animateWith(SpringSimulation(_fade, _show.value, 1, _show.velocity));
    } else {
      _show.animateWith(SpringSimulation(_fade, _show.value, 0, _show.velocity));
    }
  }

  @override
  void dispose() {
    _p.dispose();
    _show.dispose();
    super.dispose();
  }

  Widget _item(int slot, int tab, IconData icon, IconData selIcon, String label, double w, double t, {ValueListenable<bool>? badge}) {
    final sel = tab == widget.index;
    return Semantics(
      button: true,
      selected: sel,
      label: label,
      child: Pressable(
        scale: .94,
        onTap: () => widget.onTap(tab),
        child: SizedBox(
          width: w,
          height: _Nav._bar - 12,
          child: ClipRect(
            child: OverflowBox(
              maxWidth: double.infinity,
              child: Row(mainAxisSize: MainAxisSize.min, mainAxisAlignment: MainAxisAlignment.center, children: [
                SizedBox(
                  width: 26,
                  height: 26,
                  child: Stack(clipBehavior: Clip.none, alignment: Alignment.center, children: [
                    Icon(sel ? selIcon : icon, size: 25, color: Color.lerp(_Nav._idle, _Nav._act, t)),
                    if (badge != null)
                      Positioned(
                        top: -6,
                        left: 16,
                        child: ValueListenableBuilder<bool>(
                          valueListenable: badge,
                          builder: (_, show, __) => show
                              ? Container(
                                  padding: const EdgeInsets.symmetric(horizontal: 4.5, vertical: 1.5),
                                  decoration: BoxDecoration(color: const Color(0xFFE8202E), borderRadius: BorderRadius.circular(6)),
                                  child: Text('NEW', style: inter(9, w: FontWeight.w800, c: Colors.white).copyWith(height: 1.2, letterSpacing: .2)),
                                )
                              : const SizedBox.shrink(),
                        ),
                      ),
                  ]),
                ),
                ClipRect(
                  child: Align(
                    alignment: Alignment.centerLeft,
                    widthFactor: t,
                    child: Opacity(
                      opacity: Curves.easeIn.transform(t),
                      child: Padding(
                        padding: const EdgeInsets.only(left: 8, right: 2),
                        child: Text(label, maxLines: 1, softWrap: false, textScaler: TextScaler.noScaling, style: inter(14, w: FontWeight.w600, c: _Nav._act)),
                      ),
                    ),
                  ),
                ),
              ]),
            ),
          ),
        ),
      ),
    );
  }

  /// The round Store button beside the bar. When the Store tab is open it gets a light ring.
  Widget _center() {
    final on = widget.index == ShellNav.store;
    return Semantics(
      button: true,
      selected: on,
      label: 'Store',
      child: Pressable(
        scale: .92,
        onTap: () => widget.onTap(ShellNav.store),
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 220),
          curve: Curves.easeOut,
          width: _Nav._fab,
          height: _Nav._fab,
          alignment: Alignment.center,
          decoration: BoxDecoration(
            shape: BoxShape.circle,
            color: C.teal,
            border: Border.all(color: on ? const Color(0x66FFFFFF) : Colors.transparent, width: 3),
          ),
          child: Icon(Icons.shop_outlined, size: 29, color: C.onTeal),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final safe = MediaQuery.of(context).padding.bottom;
    final tabs = <(int, IconData, IconData, String, ValueListenable<bool>?)>[
      (ShellNav.home, Icons.home_outlined, Icons.home_rounded, 'Build', null),
      (ShellNav.code, Icons.code_rounded, Icons.code_rounded, 'Code', ShellNav.codeNew),
      (ShellNav.host, Icons.cloud_upload_outlined, Icons.cloud_upload_rounded, 'Host', null),
      (ShellNav.share, Icons.share_outlined, Icons.share_rounded, 'Share', null),
    ];
    return Padding(
      padding: EdgeInsets.fromLTRB(16, _Nav._top, 16, _Nav._bottom + safe),
      child: SizedBox(
        height: _Nav._bar,
        child: Row(children: [
          Expanded(
            // Frosted glass: the page scrolls behind the bar (extendBody), so blur what is behind it and
            // lay a see-through tint on top. The clip keeps the blur inside the capsule.
            child: ClipRRect(
              borderRadius: BorderRadius.circular(_Nav._bar / 2),
              child: BackdropFilter(
                filter: ui.ImageFilter.blur(sigmaX: 22, sigmaY: 22),
                child: Container(
              padding: const EdgeInsets.all(6),
              decoration: BoxDecoration(
                color: const Color(0xFF232325).withOpacity(.58),
                borderRadius: BorderRadius.circular(_Nav._bar / 2),
                border: Border.all(color: const Color(0x2EFFFFFF), width: 1),
              ),
              child: LayoutBuilder(builder: (context, box) {
                final w = box.maxWidth;
                final selW = (w * .40).clamp(92.0, 118.0).toDouble();
                return AnimatedBuilder(
                  animation: Listenable.merge([_p, _show]),
                  builder: (context, _) {
                    final p = _p.value.clamp(-.3, 3.3).toDouble();
                    final show = _show.value.clamp(0.0, 1.0).toDouble();
                    // How "selected" each tab is right now: 1 when the pill is on it, 0 when it is a tab or more away.
                    final ts = [for (var i = 0; i < 4; i++) ((1 - (p - i).abs()).clamp(0.0, 1.0) * show).toDouble()];
                    final sum = ts.fold<double>(0, (a, b) => a + b);
                    // Tabs share the rest of the width equally, so the row always fills the pill exactly.
                    final other = (w - selW * sum) / (4 - sum);
                    final widths = [for (final t in ts) other + (selW - other) * t];
                    double cx(int i) {
                      var l = 0.0;
                      for (var j = 0; j < i; j++) {
                        l += widths[j];
                      }
                      return l + widths[i] / 2;
                    }

                    final k = p.floor().clamp(0, 2).toInt();
                    final f = (p - k).clamp(-.3, 1.3).toDouble();
                    final center = cx(k) + (cx(k + 1) - cx(k)) * f;
                    // The pill may overshoot a little on the spring, but never past the capsule's inner edge
                    // (the 6 px padding), so it is never cut off.
                    final left = (center - selW / 2).clamp(-4.0, w - selW + 4.0).toDouble();
                    // Stack clips to its own bounds by default, which sliced the pill's rounded ends flat
                    // whenever it touched or passed the edge. Never clip it.
                    return Stack(clipBehavior: Clip.none, children: [
                      Positioned(
                        left: left,
                        width: selW,
                        top: 0,
                        bottom: 0,
                        child: Opacity(
                          opacity: show,
                          child: DecoratedBox(decoration: BoxDecoration(color: const Color(0x2EFFFFFF), borderRadius: BorderRadius.circular(26))),
                        ),
                      ),
                      Row(children: [
                        for (var i = 0; i < 4; i++) _item(i, tabs[i].$1, tabs[i].$2, tabs[i].$3, tabs[i].$4, widths[i], ts[i], badge: tabs[i].$5),
                      ]),
                    ]);
                  },
                );
              }),
                ),
              ),
            ),
          ),
          const SizedBox(width: _Nav._gap),
          _center(),
        ]),
      ),
    );
  }
}

/// One tab of the shell: cross-fades and slides a hair with the iOS curve when it becomes
/// the visible tab. Hidden tabs ignore touches and have their tickers paused.
class _TabPane extends StatelessWidget {
  final bool visible;
  final Widget child;
  const _TabPane({required this.visible, required this.child});
  @override
  Widget build(BuildContext context) => IgnorePointer(
        ignoring: !visible,
        child: AnimatedOpacity(
          opacity: visible ? 1 : 0,
          duration: Duration(milliseconds: visible ? 300 : 90),
          curve: visible ? const Interval(.25, 1, curve: Curves.easeOut) : Curves.easeIn,
          child: AnimatedSlide(
            offset: visible ? Offset.zero : const Offset(0, .02),
            duration: Duration(milliseconds: visible ? 290 : 90),
            curve: visible ? iosCurve : Curves.easeIn,
            child: TickerMode(enabled: visible, child: RepaintBoundary(child: child)),
          ),
        ),
      );
}

import 'package:flutter/material.dart' hide Text;
import 'package:flutter/cupertino.dart' show CupertinoPageRoute;
import '../theme.dart';
import '../anim.dart';
import '../tr.dart';
import '../quick/aapt_build.dart';
import '../termux/gradle_setup.dart';
import 'termux_setup_page.dart';

enum _Phase { idle, checking, build, gradle, ready, error }

/// Downloads the build resources (android.jar) and then the Gradle resources on its own, as soon as the
/// Resources row is first shown in the menu. Runs once per app start; the card shows progress and a
/// "Retry" tap when something fails. Gradle is skipped quietly when Termux is not set up on the phone.
class ResourcesDownloader extends ChangeNotifier {
  ResourcesDownloader._();
  static final i = ResourcesDownloader._();

  _Phase phase = _Phase.idle;
  double? progress; // 0..1, null = unknown size
  String step = '';
  String? error;
  bool gradleSkipped = false;
  bool buildDone = false; // android.jar is on the phone
  bool gradleDone = false; // Gradle is installed (or was skipped)
  bool _running = false;

  void _set(_Phase p, {double? pr, String? st, String? err}) {
    phase = p;
    progress = pr;
    if (st != null) step = st;
    error = err;
    notifyListeners();
  }

  /// Safe to call every time the card appears: does nothing while running or once everything is ready.
  Future<void> start() async {
    if (_running || phase == _Phase.ready) return;
    _running = true;
    gradleSkipped = false;
    buildDone = false;
    gradleDone = false;
    try {
      _set(_Phase.checking, st: 'Checking');
      if (!await androidJarReady()) {
        _set(_Phase.build, st: 'Build resources');
        var last = 0;
        await androidJarPath(onProgress: (got, total) {
          final now = DateTime.now().millisecondsSinceEpoch;
          if (now - last < 150 && got != total) return;
          last = now;
          phase = _Phase.build;
          progress = (total != null && total > 0) ? (got / total).clamp(0.0, 1.0) : null;
          notifyListeners();
        });
      }
      buildDone = true;
      _set(_Phase.gradle, st: 'Gradle resources');
      final g = await GradleSetup.install(onStep: (s) {
        step = s;
        notifyListeners();
      });
      if (g == 'skip') {
        gradleSkipped = true;
      } else if (g != null) {
        _set(_Phase.error, err: g);
        return;
      }
      gradleDone = true;
      _set(_Phase.ready);
    } catch (e) {
      _set(_Phase.error, err: '$e'.replaceFirst('Exception: ', ''));
    } finally {
      _running = false;
    }
  }

  void retry() {
    if (_running) return;
    phase = _Phase.idle;
    start();
  }
}

extension ResourcesLabels on ResourcesDownloader {
  /// The status line shown under the menu row's title.
  String get rowValue {
    switch (phase) {
      case _Phase.idle:
      case _Phase.checking:
        return 'Checking\u2026';
      case _Phase.build:
        final p = progress;
        return p == null ? 'Downloading\u2026' : 'Downloading ${(p * 100).round()}%';
      case _Phase.gradle:
        return 'Installing Gradle\u2026';
      case _Phase.ready:
        return 'Ready';
      case _Phase.error:
        return 'Failed \u00B7 tap to retry';
    }
  }

  bool get isWorking => phase == _Phase.idle || phase == _Phase.checking || phase == _Phase.build || phase == _Phase.gradle;
  bool get isFailed => phase == _Phase.error;
  bool get isReady => phase == _Phase.ready;
}

/// Put anywhere in the menu: starts the downloads as soon as it is first shown. Draws nothing.
class ResourcesStarter extends StatefulWidget {
  const ResourcesStarter({super.key});
  @override
  State<ResourcesStarter> createState() => _ResourcesStarterState();
}

class _ResourcesStarterState extends State<ResourcesStarter> {
  @override
  void initState() {
    super.initState();
    ResourcesDownloader.i.start();
  }

  @override
  Widget build(BuildContext context) => const SizedBox.shrink();
}

/// The thin progress line drawn inside the Resources row's box, along its bottom edge, only while something
/// downloads (indeterminate when the size is unknown). Put it in a Stack on top of the row.
class ResourcesHairline extends StatelessWidget {
  const ResourcesHairline({super.key});
  @override
  Widget build(BuildContext context) => AnimatedBuilder(
        animation: ResourcesDownloader.i,
        builder: (context, _) {
          final d = ResourcesDownloader.i;
          return Positioned(
            left: 16,
            right: 16,
            bottom: 12,
            child: IgnorePointer(
              child: AnimatedOpacity(
                opacity: d.isWorking ? 1 : 0,
                duration: const Duration(milliseconds: 250),
                child: ClipRRect(
                  borderRadius: BorderRadius.circular(1),
                  child: LinearProgressIndicator(
                    value: d.phase == _Phase.build ? d.progress : null,
                    minHeight: 2,
                    color: C.teal,
                    backgroundColor: const Color(0x1FFFFFFF),
                  ),
                ),
              ),
            ),
          );
        },
      );
}

enum _ItemState { waiting, working, ready, failed, skipped }

/// The Resources section of the menu: one card with a row per resource (a tile that shows its state, the name,
/// a status line, a percentage or Retry on the right, and a slim progress bar while it downloads), then one
/// short line underneath about what is going on. Starts the downloads itself the first time it is shown.
class ResourcesCard extends StatelessWidget {
  const ResourcesCard({super.key});

  @override
  Widget build(BuildContext context) => Column(children: [
        const ResourcesStarter(),
        AnimatedBuilder(
          animation: ResourcesDownloader.i,
          builder: (context, _) {
            final d = ResourcesDownloader.i;
            final failedAtBuild = d.isFailed && !d.buildDone;
            final failedAtGradle = d.isFailed && d.buildDone;
            final build = d.buildDone
                ? _ItemState.ready
                : failedAtBuild
                    ? _ItemState.failed
                    : _ItemState.working;
            final gradle = d.gradleDone
                ? (d.gradleSkipped ? _ItemState.skipped : _ItemState.ready)
                : failedAtGradle
                    ? _ItemState.failed
                    : (d.buildDone ? _ItemState.working : _ItemState.waiting);
            final buildPct = d.phase == _Phase.build ? d.progress : null;
            return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Container(
                decoration: BoxDecoration(color: C.card, borderRadius: BorderRadius.circular(12)),
                child: Column(children: [
                  _ResRow(
                    icon: Icons.android_rounded,
                    title: 'Build resources',
                    state: build,
                    sub: build == _ItemState.ready
                        ? 'Ready'
                        : build == _ItemState.failed
                            ? 'Download failed'
                            : (d.phase == _Phase.build ? (buildPct == null ? 'Downloading\u2026' : 'Downloading') : 'Checking\u2026'),
                    progress: buildPct,
                    showPercent: d.phase == _Phase.build && buildPct != null,
                    onRetry: d.retry,
                  ),
                  Padding(padding: const EdgeInsets.only(left: 70, right: 16), child: Container(height: 1, color: const Color(0x14FFFFFF))),
                  _ResRow(
                    icon: Icons.construction_rounded,
                    title: 'Gradle resources',
                    state: gradle,
                    sub: gradle == _ItemState.ready
                        ? 'Ready'
                        : gradle == _ItemState.skipped
                            ? 'Not needed \u00B7 Termux isn\u2019t set up'
                            : gradle == _ItemState.failed
                                ? 'Install failed'
                                : gradle == _ItemState.waiting
                                    ? 'Waiting'
                                    : (d.step.isEmpty || d.step == 'Gradle resources' ? 'Installing\u2026' : d.step),
                    progress: null,
                    showPercent: false,
                    onRetry: d.retry,
                  ),
                ]),
              ),
              Padding(
                padding: const EdgeInsets.fromLTRB(18, 12, 18, 0),
                child: Text(
                  failedAtBuild || failedAtGradle
                      ? (d.error == null || d.error!.isEmpty ? 'Something went wrong. Tap Retry.' : d.error!)
                      : d.isReady
                          ? 'Everything needed to build is on this phone.'
                          : 'Downloaded once, then it works offline.',
                  style: inter(13.5, c: d.isFailed ? const Color(0xFFF27D85) : C.muted, h: 1.35),
                ),
              ),
            ]);
          },
        ),
      ]);
}

class _ResRow extends StatelessWidget {
  final IconData icon;
  final String title, sub;
  final _ItemState state;
  final double? progress;
  final bool showPercent;
  final VoidCallback onRetry;
  const _ResRow({required this.icon, required this.title, required this.sub, required this.state, required this.progress, required this.showPercent, required this.onRetry});

  @override
  Widget build(BuildContext context) {
    final working = state == _ItemState.working;
    final failed = state == _ItemState.failed;
    final ready = state == _ItemState.ready;
    final tileBg = ready ? C.teal.withOpacity(.16) : (failed ? C.red : const Color(0xFF2A2A2C));
    final Widget tileChild = working
        ? const IosSpinner(size: 20)
        : Icon(
            failed ? Icons.refresh_rounded : (state == _ItemState.skipped ? Icons.remove_rounded : icon),
            size: 21,
            color: ready ? C.teal : (failed ? Colors.white : C.muted),
          );
    return Pressable(
      onTap: failed ? onRetry : () {},
      scale: .985,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(16, 13, 16, 13),
        child: Row(children: [
          AnimatedContainer(
            duration: const Duration(milliseconds: 260),
            curve: iosCurve,
            width: 40,
            height: 40,
            alignment: Alignment.center,
            decoration: BoxDecoration(color: tileBg, shape: BoxShape.circle),
            child: AnimatedSwitcher(duration: const Duration(milliseconds: 220), child: KeyedSubtree(key: ValueKey(state), child: tileChild)),
          ),
          const SizedBox(width: 14),
          Expanded(
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, mainAxisSize: MainAxisSize.min, children: [
              Text(title, maxLines: 1, overflow: TextOverflow.ellipsis, style: inter(16.5, w: FontWeight.w500, c: state == _ItemState.waiting ? C.muted : C.text)),
              const SizedBox(height: 2),
              Text(sub, maxLines: 1, overflow: TextOverflow.ellipsis, style: inter(13.5, w: ready ? FontWeight.w500 : FontWeight.w400, c: failed ? const Color(0xFFF27D85) : (ready ? C.teal : C.muted))),
              AnimatedSize(
                duration: const Duration(milliseconds: 250),
                curve: iosCurve,
                alignment: Alignment.topCenter,
                child: working && (state == _ItemState.working)
                    ? Padding(
                        padding: const EdgeInsets.only(top: 9),
                        child: ClipRRect(
                          borderRadius: BorderRadius.circular(3),
                          child: LinearProgressIndicator(value: progress, minHeight: 4, color: C.teal, backgroundColor: const Color(0x1FFFFFFF)),
                        ),
                      )
                    : const SizedBox(width: double.infinity),
              ),
            ]),
          ),
          if (showPercent && progress != null) ...[
            const SizedBox(width: 12),
            Text('${(progress! * 100).round()}%', style: inter(15, w: FontWeight.w600)),
          ] else if (ready) ...[
            const SizedBox(width: 12),
            Icon(Icons.check_circle_rounded, size: 22, color: C.teal),
          ] else if (failed) ...[
            const SizedBox(width: 12),
            Container(
              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 7),
              decoration: BoxDecoration(color: const Color(0x1FFFFFFF), borderRadius: BorderRadius.circular(16)),
              child: Text('Retry', style: inter(14.5, w: FontWeight.w600)),
            ),
          ],
        ]),
      ),
    );
  }
}

/// The single Resources tab in Settings: shows the overall state on the right, and tapping it goes to the
/// Resources screen. Also starts the downloads the first time the menu is shown.
class ResourcesLink extends StatelessWidget {
  const ResourcesLink({super.key});

  @override
  Widget build(BuildContext context) => Column(children: [
        const ResourcesStarter(),
        AnimatedBuilder(
          animation: ResourcesDownloader.i,
          builder: (context, _) {
            final d = ResourcesDownloader.i;
            final failed = d.isFailed;
            final ready = d.isReady;
            final pct = d.phase == _Phase.build && d.progress != null ? ' ${(d.progress! * 100).round()}%' : '';
            final label = failed ? 'Download failed' : ready ? 'Ready' : (d.isWorking ? 'Downloading$pct' : 'Checking\u2026');
            final col = failed ? const Color(0xFFF27D85) : (ready ? C.teal : C.muted);
            return Container(
              decoration: BoxDecoration(color: C.card, borderRadius: BorderRadius.circular(12)),
              child: Pressable(
                onTap: () => Navigator.of(context).push(ResourcesPage.route()),
                scale: .985,
                child: SizedBox(
                  height: 55,
                  child: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 16),
                    child: Row(children: [
                      Expanded(child: Text('Resources', maxLines: 1, overflow: TextOverflow.ellipsis, style: inter(18, c: C.text))),
                      if (d.isWorking) ...[const IosSpinner(size: 16), const SizedBox(width: 8)],
                      if (ready) ...[Icon(Icons.check_circle_rounded, size: 18, color: C.teal), const SizedBox(width: 6)],
                      Text(label, style: inter(17, w: ready ? FontWeight.w500 : FontWeight.w400, c: col)),
                      const SizedBox(width: 6),
                      const Icon(Icons.chevron_right_rounded, size: 22, color: Color(0xFF6A6A6E)),
                    ]),
                  ),
                ),
              ),
            );
          },
        ),
      ]);
}

/// The next screen: the full Resources card (each resource, its progress, Retry).
class ResourcesPage extends StatelessWidget {
  const ResourcesPage({super.key});

  static Route<void> route() => CupertinoPageRoute<void>(builder: (_) => const ResourcesPage());

  @override
  Widget build(BuildContext context) => Scaffold(
        backgroundColor: C.bg,
        body: SafeArea(
          child: Column(children: [
            SizedBox(
              height: 56,
              child: Row(children: [
                const SizedBox(width: 4),
                Semantics(
                  button: true,
                  label: 'Back',
                  child: Pressable(
                    onTap: () => Navigator.of(context).maybePop(),
                    scale: .88,
                    child: const SizedBox(width: 48, height: 48, child: Icon(Icons.arrow_back_ios_new_rounded, size: 20, color: C.text)),
                  ),
                ),
                const SizedBox(width: 4),
                Text('Resources', style: inter(20, w: FontWeight.w600)),
              ]),
            ),
            Expanded(
              child: SingleChildScrollView(
                physics: const IosScrollPhysics(),
                padding: const EdgeInsets.fromLTRB(16, 12, 16, 28),
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  const ResourcesCard(),
                  const SizedBox(height: 22),
                  Padding(
                    padding: const EdgeInsets.fromLTRB(16, 0, 16, 10),
                    child: Text('SET UP', style: inter(14, w: FontWeight.w500, c: C.muted).copyWith(letterSpacing: .6)),
                  ),
                  Container(
                    decoration: BoxDecoration(color: C.card, borderRadius: BorderRadius.circular(12)),
                    child: Pressable(
                      onTap: () => Navigator.of(context).push(TermuxSetupPage.route()),
                      scale: .985,
                      child: Padding(
                        padding: const EdgeInsets.fromLTRB(16, 13, 16, 13),
                        child: Row(children: [
                          Container(
                            width: 40,
                            height: 40,
                            alignment: Alignment.center,
                            decoration: BoxDecoration(color: C.teal.withOpacity(.16), shape: BoxShape.circle),
                            child: Icon(Icons.download_for_offline_outlined, size: 21, color: C.teal),
                          ),
                          const SizedBox(width: 14),
                          Expanded(
                            child: Column(crossAxisAlignment: CrossAxisAlignment.start, mainAxisSize: MainAxisSize.min, children: [
                              Text('Set up', style: inter(16.5, w: FontWeight.w500, c: C.text)),
                              const SizedBox(height: 2),
                              Text('Tools for building on this phone', maxLines: 1, overflow: TextOverflow.ellipsis, style: inter(13.5, c: C.muted)),
                            ]),
                          ),
                          const Icon(Icons.chevron_right_rounded, size: 22, color: Color(0xFF6A6A6E)),
                        ]),
                      ),
                    ),
                  ),
                ]),
              ),
            ),
          ]),
        ),
      );
}

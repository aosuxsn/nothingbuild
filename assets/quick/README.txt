template.apk is no longer bundled here. The app downloads it once on first Quick build, from the
latest HtmlToApk.apk release of kQuickTemplateRepo (lib/config.dart), and caches it under the
app's documents folder (see lib/quick/quick_builder.dart: _cached/_download). Rebuild and publish
that GitHub release whenever the server's wrapper gets new features; existing installs pick up
the new template the next time their cache is empty or cleared.

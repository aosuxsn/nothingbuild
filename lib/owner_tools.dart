import 'api.dart';
import 'config.dart' show kOwnerEmails;
import 'store_auth.dart';

/// Owner-only build settings. They live on the Account page (shown only when signed in with a
/// Google account listed in kOwnerEmails) and are read by the Options page when it builds.
/// Saved on the phone so the owner doesn't retype the key; signing out erases them.
/// The server still checks the key on every owner action, so the email check only decides
/// who sees the controls.
class OwnerTools {
  static const _kKey = 'ownerKey';
  static const _kQuick = 'ownerQuickTemplate';

  static bool get isOwner => StoreAuth.signedIn && kOwnerEmails.contains(StoreAuth.email.trim().toLowerCase());

  /// The saved owner key, or '' for anyone who isn't the signed-in owner.
  static String get key => isOwner ? (Api.i.prefs.getString(_kKey) ?? '') : '';

  static set key(String v) {
    if (isOwner) Api.i.prefs.setString(_kKey, v);
  }

  /// "Build the Quick template" switch. Always false for non-owners.
  static bool get quickTemplate => isOwner && Api.i.prefs.getString(_kQuick) == '1';

  static set quickTemplate(bool v) {
    if (isOwner) Api.i.prefs.setString(_kQuick, v ? '1' : '0');
  }

  /// Erases the saved key and switch (called on sign out).
  static void clear() {
    Api.i.prefs.remove(_kKey);
    Api.i.prefs.remove(_kQuick);
  }
}

/// Username rules (PROTOCOL §15; CLIENT_DESIGN.md §4.2.2): 3–32 chars,
/// lowercase letters, digits, underscore; must start with a letter.
library;

final _shape = RegExp(r'^[a-z][a-z0-9_]{2,31}$');

/// Syntactic check only (no network). Fast-fail before anonymous lookups.
bool isUsernameSyntacticallyValid(String username) => _shape.hasMatch(username);

/// Validation error codes used by UI strings (§4.2.1–4.2.2).
enum UsernameError { tooShort, tooLong, badStart, badCharacter }

UsernameError? usernameValidationError(String username) {
  if (username.length < 3) return UsernameError.tooShort;
  if (username.length > 32) return UsernameError.tooLong;
  final first = username[0];
  if (!(first.codeUnitAt(0) >= 0x61 && first.codeUnitAt(0) <= 0x7A)) {
    // 'a'..'z'
    return UsernameError.badStart;
  }
  for (var i = 0; i < username.length; i++) {
    final c = username.codeUnitAt(i);
    final digit = c >= 0x30 && c <= 0x39;
    final lower = c >= 0x61 && c <= 0x7A;
    final underscore = c == 0x5F;
    if (!digit && !lower && !underscore) return UsernameError.badCharacter;
  }
  return null;
}

/// Neutralize user input before lookups/registration: PROTOCOL §15 lowercases
/// for uniqueness; composer/search input is normalized here.
String normalizeUsername(String input) => input.trim().toLowerCase();

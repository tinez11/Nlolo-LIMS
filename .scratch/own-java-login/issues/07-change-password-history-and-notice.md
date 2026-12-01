# 07: Change password, password history, and the "password changed" text

Status: ready-for-agent

**What to build:** the Change password page from the approved draft (current password, new twice), reached from the console's `changePasswordUrl()`; afterwards other devices are signed out and the person returns to the page path they came from. `login.password_history`: a new password can't be any of the last 3. `PasswordChangedNotices` called in-process after any password the person sets themselves (never an administrator's); remove `/internal/password-changed` and its secret.

Spec: "Behaviour".

**Blocked by:** 03

- [ ] Change password from the console, return to the same page, other browser signed out
- [ ] Reusing any of the last 3 is refused with the draft's wording
- [ ] The person gets one "password changed" SMS in their language; an administrator's temporary password sends none

## Comments

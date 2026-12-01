# 06: Staff SMS sign-in code

Status: ready-for-agent

**What to build:** after the password, staff (only) enter a six-digit code texted to the staff record's phone, using `StaffSignInCodes`' caps (5 an hour, 1 a minute) called in-process. The code page from the approved draft: send again, "Too many codes. Wait a minute and try again.", "No phone number is on file for you. Ask an administrator." Remove the `/internal/staff-sign-in-code/*` endpoints, their secret and the `/internal/` bearer-resolver exception. `STAFF_SIGN_IN_CODE` off still refused in production.

Spec: "Behaviour" (staff SMS code).

**Blocked by:** 02

- [ ] A staff member gets a code at the mock gateway, types it, reaches the Dashboard
- [ ] Wrong codes and the caps behave as today
- [ ] Agents and customers are never asked
- [ ] The production guard still refuses the switch off

## Comments

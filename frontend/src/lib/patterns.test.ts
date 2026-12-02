import { describe, expect, it } from 'vitest';
import { normalisePhone, usernameForPeople } from './patterns';

describe('normalisePhone', () => {
  it('stores every everyday form of a Tanzanian number one way', () => {
    for (const written of ['0625573377', '0625 573 377', '255625573377', '+255 625-573-377', '00255625573377']) {
      expect(normalisePhone(written)).toBe('+255625573377');
    }
    expect(normalisePhone('12345')).toBeNull();
  });
});

describe('usernameForPeople', () => {
  it('shows a phone login the way people know the number (2026-12-02)', () => {
    expect(usernameForPeople('+255625573377')).toBe('0625573377');
  });

  it('leaves any other username as it is', () => {
    expect(usernameForPeople('staff.admin')).toBe('staff.admin');
    expect(usernameForPeople('amina@example.tz')).toBe('amina@example.tz');
  });
});

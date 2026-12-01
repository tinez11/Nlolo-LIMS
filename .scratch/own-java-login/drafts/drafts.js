// Draft-only wiring: picks the screen and state, and swaps the language. The real pages are Thymeleaf with message
// bundles; this dictionary IS the proposed wording for both bundles.

const T = {
  welcome: ['Welcome back.', 'Karibu tena.'],
  username: ['Username', 'Jina la mtumiaji'],
  'username-hint': ['Agents and customers: use your phone number.', 'Mawakala na wateja: tumia namba yako ya simu.'],
  'username-empty': ['Enter your username to continue.', 'Andika jina lako la mtumiaji ili uendelee.'],
  continue: ['Continue', 'Endelea'],
  forgot: ['Forgot username or password?', 'Umesahau jina la mtumiaji au nenosiri?'],
  'password-title': ['Enter your password', 'Andika nenosiri lako'],
  'not-you': ['Not you?', 'Si wewe?'],
  password: ['Password', 'Nenosiri'],
  show: ['Show', 'Onyesha'],
  hide: ['Hide', 'Ficha'],
  'log-in': ['Log in', 'Ingia'],
  'wrong-password': ['That password isn’t right.', 'Nenosiri hilo si sahihi.'],
  'wrong-password-more': [
    'Check it and try again. After many wrong tries, signing in pauses for 15 minutes.',
    'Likague kisha ujaribu tena. Ukikosea mara nyingi, kuingia kunasimamishwa kwa dakika 15.',
  ],
  'forgot-password': ['Forgot your password?', 'Umesahau nenosiri?'],
  'code-title': {
    default: ['Enter the code we texted you', 'Andika namba tuliyokutumia kwa SMS'],
    'no-phone': ['We can’t send your code', 'Hatuwezi kukutumia namba'],
    ended: ['Sign-in stopped', 'Kuingia kumesitishwa'],
  },
  'code-lede': [
    'We sent a 6-digit code to the phone ending <strong>23</strong>. It works for 5 minutes.',
    'Tumetuma namba ya tarakimu 6 kwenye simu inayoishia <strong>23</strong>. Inafanya kazi kwa dakika 5.',
  ],
  code: ['Sign-in code', 'Namba ya kuingia'],
  'code-wrong': ['That code isn’t right. Check the text message and try again.', 'Namba hiyo si sahihi. Angalia ujumbe kisha ujaribu tena.'],
  'code-too-many': ['Too many codes. Wait a minute and try again.', 'Namba zimezidi. Subiri dakika moja kisha ujaribu tena.'],
  'code-no-phone': ['No phone number is on file for you. Ask an administrator.', 'Hakuna namba ya simu iliyosajiliwa kwa ajili yako. Muulize msimamizi.'],
  'code-ended': [
    'The code was wrong three times, so this sign-in has ended. Start again for a new code.',
    'Namba imekosewa mara tatu, kwa hiyo kuingia huku kumekwisha. Anza upya upate namba mpya.',
  ],
  'start-again': ['Start again', 'Anza upya'],
  'send-new': ['Send a new code', 'Tuma namba mpya'],
  'new-title': {
    default: ['Choose your own password', 'Chagua nenosiri lako mwenyewe'],
    reset: ['Choose a new password', 'Chagua nenosiri jipya'],
    'link-expired': ['This link has expired', 'Kiungo hiki kimekwisha muda'],
  },
  'new-lede': {
    default: ['The password you were given works only once. Choose one only you know.', 'Nenosiri ulilopewa linatumika mara moja tu. Chagua ambalo unalijua wewe peke yako.'],
    reset: ['Your phone is confirmed. Choose a password to log in with.', 'Simu yako imethibitishwa. Chagua nenosiri la kuingilia.'],
    'link-expired': ['Links to set a password work once, for 15 minutes.', 'Viungo vya kuweka nenosiri vinafanya kazi mara moja tu, kwa dakika 15.'],
  },
  'new-password': ['New password', 'Nenosiri jipya'],
  'confirm-password': ['Type it again', 'Liandike tena'],
  'rule-length': ['At least 8 characters', 'Angalau herufi 8'],
  'rule-username': ['Not your username', 'Lisiwe jina lako la mtumiaji'],
  'rule-history': ['Not one of your last 3 passwords', 'Lisiwe mojawapo ya manenosiri yako 3 ya mwisho'],
  mismatch: ['The two passwords don’t match.', 'Manenosiri haya mawili hayalingani.'],
  reused: ['You’ve used this password recently. Choose a different one.', 'Umelitumia nenosiri hili hivi karibuni. Chagua jingine.'],
  'save-password': ['Save password', 'Hifadhi nenosiri'],
  'link-expired': ['Ask for a new code on the reset page. It takes a minute.', 'Omba namba mpya kwenye ukurasa wa kuweka upya nenosiri. Inachukua dakika moja.'],
  'get-new-code': ['Get a new code', 'Pata namba mpya'],
  'saved-title': ['Password saved', 'Nenosiri limehifadhiwa'],
  'saved-lede': ['We’ve sent you a text to confirm. Log in with your new password.', 'Tumekutumia SMS kuthibitisha. Ingia kwa nenosiri lako jipya.'],
  'change-title': ['Change your password', 'Badilisha nenosiri lako'],
  'change-lede': ['When you save, your other devices are signed out.', 'Ukihifadhi, utatolewa kwenye vifaa vyako vingine.'],
  'wrong-current': ['Your current password isn’t right.', 'Nenosiri lako la sasa si sahihi.'],
  'current-password': ['Current password', 'Nenosiri la sasa'],
  'change-button': ['Change password', 'Badilisha nenosiri'],
  cancel: ['Cancel', 'Ghairi'],
  'out-title': ['You’re signed out', 'Umetoka'],
  'out-lede': ['On a shared computer, close this window too.', 'Kama unatumia kompyuta ya pamoja, funga pia dirisha hili.'],
  'log-in-again': ['Log in again', 'Ingia tena'],
  'expired-title': ['Your session has ended', 'Muda wako wa kuingia umekwisha'],
  'expired-lede': ['For your safety, you’re signed out after 10 hours. Log in again to carry on.', 'Kwa usalama wako, unatolewa baada ya saa 10. Ingia tena ili uendelee.'],
  'error-title': ['Something went wrong', 'Kuna hitilafu'],
  'error-lede': [
    'We couldn’t finish signing you in. Start again. If it keeps happening, give your administrator this reference.',
    'Hatukuweza kukamilisha kukuingiza. Anza upya. Tatizo likiendelea, mpe msimamizi wako kumbukumbu hii.',
  ],
  'error-ref': ['Reference', 'Kumbukumbu'],
  help: ['Need help? Call', 'Unahitaji msaada? Piga'],
  'caption-who': ['Staff · Agents · Customers', 'Wafanyakazi · Mawakala · Wateja'],
  'photo-alt': ['Four people looking at a phone, a laptop and a tablet together, smiling', 'Watu wanne wakitazama simu, kompyuta na tableti pamoja, wakitabasamu'],
  'step-1': ['Sign in · Username', 'Kuingia · Jina la mtumiaji'],
  'step-2': ['Sign in · Password', 'Kuingia · Nenosiri'],
  'step-3': ['Sign in · Text code', 'Kuingia · Namba ya SMS'],
  'step-password': ['Your password', 'Nenosiri lako'],
  'step-session': ['Your session', 'Muda wako wa kuingia'],
};

const SCREENS = [
  { id: 'username', step: 'step-1', name: '1. Sign in: username', states: ['default', 'empty'],
    note: 'Page 1 of sign-in. Everyone starts here. "Forgot…" goes to the existing /reset page (unchanged).' },
  { id: 'password', step: 'step-2', name: '2. Sign in: password', states: ['default', 'wrong'],
    note: 'Page 2. A locked login shows exactly the "wrong" state — nothing reveals the lock. "Not you?" goes back to page 1.' },
  { id: 'code', step: 'step-3', name: '3. Staff SMS code', states: ['default', 'wrong', 'too-many', 'no-phone', 'ended'],
    note: 'Staff only, after the password. Caps unchanged: 5 an hour, 1 a minute; 3 wrong codes end the sign-in.' },
  { id: 'new-password', step: 'step-password', name: '4. Set a new password', states: ['temporary', 'reset', 'mismatch', 'reused', 'link-expired'],
    note: '"temporary" = after an administrator’s temporary password; "reset" = arrived from the /reset code. Rules tick as you type.' },
  { id: 'saved', step: 'step-password', name: '4b. Password saved', states: ['default'],
    note: 'After a reset. A successful reset also clears any lockout.' },
  { id: 'change-password', step: 'step-password', name: '5. Change password', states: ['default', 'wrong-current'],
    note: 'Opened from the console. Cancel and success both return to the page you came from.' },
  { id: 'signed-out', step: 'step-session', name: '6a. Signed out', states: ['default'], note: 'After Sign out in the console.' },
  { id: 'expired', step: 'step-session', name: '6b. Session ended', states: ['default'], note: 'After the 10-hour cap.' },
  { id: 'error', step: 'step-session', name: '7. Error', states: ['default'],
    note: 'Anything unexpected. The reference ties to the backend log (the trace id).' },
];

const params = new URLSearchParams(location.search);
let lang = params.get('lang') === 'sw' ? 'sw' : 'en';
let screen = SCREENS.find((s) => s.id === params.get('screen')) ?? SCREENS[0];
let state = screen.states.includes(params.get('state')) ? params.get('state') : screen.states[0];

const main = document.getElementById('main');
const pick = (v) => (lang === 'sw' ? v[1] : v[0]);

function render() {
  main.replaceChildren(document.getElementById('s-' + screen.id).content.cloneNode(true));
  main.querySelectorAll('[data-when]').forEach((el) => {
    el.hidden = !el.dataset.when.split(' ').includes(state);
  });
  translate();
  wire();
  syncReview();
  const url = new URL(location.href);
  url.searchParams.set('screen', screen.id);
  url.searchParams.set('state', state);
  url.searchParams.set('lang', lang);
  history.replaceState(null, '', url);
}

function translate() {
  document.documentElement.lang = lang;
  document.querySelectorAll('[data-t]').forEach((el) => { el.innerHTML = pick(T[el.dataset.t]); });
  document.querySelectorAll('[data-alt]').forEach((el) => { el.alt = pick(T[el.dataset.alt]); });
  document.getElementById('step').innerHTML = pick(T[screen.step]);
  main.querySelectorAll('[data-t-state]').forEach((el) => {
    const v = T[el.dataset.tState];
    el.innerHTML = pick(v[state] ?? v.default);
  });
  document.querySelectorAll('.lang button').forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.lang === lang)));
  const pw = main.querySelector('#password');
  if (pw && state === 'wrong') pw.setAttribute('aria-invalid', 'true');
  const again = main.querySelector('#again');
  if (again) again.setAttribute('aria-invalid', String(state === 'mismatch'));
  const code = main.querySelector('#code');
  if (code && state === 'wrong') { code.setAttribute('aria-invalid', 'true'); code.value = '482190'; }
}

function wire() {
  main.querySelectorAll('.reveal').forEach((btn) => {
    btn.addEventListener('click', () => {
      const input = document.getElementById(btn.getAttribute('aria-controls'));
      const showing = input.type === 'text';
      input.type = showing ? 'password' : 'text';
      btn.setAttribute('aria-pressed', String(!showing));
      btn.querySelector('span').innerHTML = pick(T[showing ? 'show' : 'hide']);
    });
  });
  // Live rule checks on the change-password page.
  const n2 = main.querySelector('#new2');
  if (n2) {
    n2.addEventListener('input', () => {
      const items = main.querySelectorAll('#rules2 li');
      items[0].classList.toggle('met', n2.value.length >= 8);
      items[1].classList.toggle('met', n2.value.length > 0 && n2.value.toLowerCase() !== 'staff.finance');
    });
  }
}

function syncReview() {
  const s = document.getElementById('r-screen');
  const st = document.getElementById('r-state');
  s.value = screen.id;
  st.replaceChildren(...screen.states.map((x) => new Option(x, x)));
  st.value = state;
  st.disabled = screen.states.length < 2;
  document.getElementById('r-note').textContent = screen.note;
}

document.getElementById('r-screen').append(...SCREENS.map((s) => new Option(s.name, s.id)));
document.getElementById('r-screen').addEventListener('change', (e) => {
  screen = SCREENS.find((s) => s.id === e.target.value);
  state = screen.states[0];
  render();
});
document.getElementById('r-state').addEventListener('change', (e) => { state = e.target.value; render(); });
const theme = document.getElementById('r-theme');
theme.value = params.get('theme') ?? '';
const applyTheme = () => {
  if (theme.value) document.documentElement.dataset.theme = theme.value;
  else delete document.documentElement.dataset.theme;
};
theme.addEventListener('change', applyTheme);
applyTheme();
document.querySelectorAll('.lang button').forEach((b) => b.addEventListener('click', () => { lang = b.dataset.lang; render(); }));
if (params.has('bare')) document.querySelector('.review').hidden = true;

render();

// The sign-in pages' only script: the Show / Hide control on a password field. Everything else works without it.
document.querySelectorAll('.reveal').forEach((button) => {
  button.addEventListener('click', () => {
    const input = document.getElementById(button.getAttribute('aria-controls'));
    const showing = input.type === 'text';
    input.type = showing ? 'password' : 'text';
    button.setAttribute('aria-pressed', String(!showing));
    button.querySelector('span').textContent = showing ? button.dataset.show : button.dataset.hide;
    input.focus();
  });
});

// The password rules tick as the person types. Only what the browser can know: the length, and not the username
// (when the page names it). "Not one of your last 3" is the server's to say.
document.querySelectorAll('input[data-rules]').forEach((input) => {
  const list = document.getElementById(input.dataset.rules);
  const username = (input.dataset.username || '').trim().toLowerCase();
  const tick = () => {
    const value = input.value;
    list.querySelector('[data-rule="length"]')?.classList.toggle('met', value.length >= 8 && value.length <= 64);
    const notUsername = list.querySelector('[data-rule="username"]');
    if (notUsername && username) notUsername.classList.toggle('met', value.length > 0 && value.trim().toLowerCase() !== username);
  };
  input.addEventListener('input', tick);
});

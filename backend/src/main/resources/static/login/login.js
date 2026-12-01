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

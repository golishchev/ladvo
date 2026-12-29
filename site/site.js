'use strict';

function setupExample() {
  const demo = document.querySelector('.demo');
  const button = document.getElementById('play');
  const action = document.getElementById('action');
  const stopHint = document.getElementById('stop-hint');
  const typed = document.getElementById('typed');
  const phrase = document.getElementById('phrase');
  const result = typed.textContent;
  const firstResult = typed.firstElementChild.textContent;
  const pauseAt = phrase.firstElementChild.textContent.split(' ').length;
  const words = phrase.textContent.split(' ').map(word => {
    const span = document.createElement('span');
    span.textContent = word;
    return span;
  });
  phrase.replaceChildren(...words.flatMap((word, index) => index ? [' ', word] : [word]));
  button.hidden = false;
  let timer;

  function finish() {
    clearTimeout(timer);
    timer = undefined;
    demo.classList.remove('playing', 'listening');
    stopHint.hidden = true;
    for (const word of words) word.classList.remove('pending');
    typed.textContent = result;
    typed.parentElement.setAttribute('aria-busy', 'false');
    action.textContent = 'Повторить пример';
  }

  function speak(index) {
    if (index === pauseAt || index === words.length) {
      demo.classList.remove('listening');
      action.textContent = 'Пауза…';
      timer = setTimeout(() => {
        if (index === words.length) return finish();
        typed.textContent = firstResult;
        demo.classList.add('listening');
        action.textContent = 'Идёт диктовка…';
        reveal(index);
      }, 1000);
    } else {
      reveal(index);
    }
  }

  function reveal(index) {
    words[index].classList.remove('pending');
    const start = index < pauseAt ? 0 : pauseAt;
    const draft = words.slice(start, index + 1).map(word => word.textContent).join(' ');
    typed.textContent = start ? firstResult + ' ' + draft : draft;
    timer = setTimeout(() => speak(index + 1), 140 + words[index].textContent.length * 20);
  }

  button.addEventListener('click', () => {
    if (timer !== undefined) return finish();
    typed.parentElement.setAttribute('aria-busy', 'true');
    typed.textContent = '';
    stopHint.hidden = false;
    demo.classList.add('playing', 'listening');
    action.textContent = 'Идёт диктовка…';
    if (matchMedia('(prefers-reduced-motion: reduce)').matches) {
      timer = setTimeout(finish, 1000);
    } else {
      for (const word of words) word.classList.add('pending');
      speak(0);
    }
  });
  button.addEventListener('keydown', event => {
    if (event.key === 'Escape' && timer !== undefined) finish();
  });
}

async function showRelease() {
  const response = await fetch('/updates.json', { cache: 'no-cache', redirect: 'error' });
  if (!response.ok) return;
  const release = await response.json();
  const validNumber = value => Number.isInteger(value) && value > 0 && value <= 2147483647;
  if (!release || release.packageName !== 'app.fold.voice' || Object.keys(release).length !== 5
      || !validNumber(release.versionCode) || !validNumber(release.size)
      || typeof release.versionName !== 'string' || !/^\d{1,6}\.\d{1,6}\.\d{1,6}$/.test(release.versionName)
      || typeof release.sha256 !== 'string' || !/^[0-9a-f]{64}$/.test(release.sha256)) return;
  for (const tag of document.querySelectorAll('[data-version]')) tag.textContent = release.versionName;
  document.querySelector('[data-size]').textContent = Math.ceil(release.size / 1048576) + ' МиБ';
  const checksum = document.getElementById('checksum');
  checksum.querySelector('code').textContent = release.sha256;
  checksum.hidden = false;
}

setupExample();
// Keep the static version and download available if the release feed is offline.
showRelease().catch(() => {});

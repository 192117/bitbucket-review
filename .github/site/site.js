const root = document.documentElement;
const dark = matchMedia('(prefers-color-scheme: dark)');
function setTheme() {
  let choice;
  try { choice = localStorage.getItem('bbr-theme'); } catch {}
  root.dataset.theme = choice || (dark.matches ? 'dark' : 'light');
}
setTheme();
dark.addEventListener('change', setTheme);
document.querySelector('.theme').onclick = () => {
  root.dataset.theme = root.dataset.theme === 'dark' ? 'light' : 'dark';
  try { localStorage.setItem('bbr-theme', root.dataset.theme); } catch {}
};

const sidebar = document.querySelector('.sidebar');
if (sidebar) {
  const desktop = matchMedia('(min-width: 861px)');
  function sizeMenu() { sidebar.open = desktop.matches; }
  sizeMenu();
  desktop.addEventListener('change', sizeMenu);
  const links = [...document.querySelectorAll('.toc a')];
  const headings = links.map(a => document.getElementById(decodeURIComponent(a.hash.slice(1))));
  let current;
  function showSection() {
    const index = headings.findLastIndex(h => h.getBoundingClientRect().top <= 114);
    const active = links[index];
    if (active === current) return;
    current?.removeAttribute('aria-current');
    active?.setAttribute('aria-current', 'location');
    current = active;
  }
  showSection();
  addEventListener('scroll', showSection, {passive: true});
  document.querySelectorAll('.small-toc a').forEach(a => a.onclick = () => { a.parentElement.open = false; });
}

const dialog = document.querySelector('dialog');
const input = dialog.querySelector('input');
const results = document.querySelector('#results');
let selected = 0;
function select(index) {
  results.children[selected]?.removeAttribute('aria-current');
  selected = index;
  const item = results.children[index];
  item?.setAttribute('aria-current', 'true');
  item?.scrollIntoView({block:'nearest'});
}
function search() {
  const words = input.value.toLowerCase().trim().split(/\s+/).filter(Boolean);
  const hits = [];
  for (const [path, guide, title, body] of window.docSections) {
    if (!words.length && path.includes('#')) continue;
    const label = (guide + ' ' + title).toLowerCase();
    const text = label + ' ' + body.toLowerCase();
    if (words.every(w => text.includes(w))) {
      hits.push({path, guide, title, body, score: words.filter(w => label.includes(w)).length});
    }
  }
  results.replaceChildren();
  for (const {path,guide,title,body} of hits.sort((a,b) => b.score-a.score).slice(0,20)) {
    const row = document.createElement('a');
    row.href = root.dataset.base + path;
    const section = document.createElement('small');
    section.textContent = guide;
    row.append(section,title);
    const word = words.find(w => body.toLowerCase().includes(w));
    if (word) {
      const start = body.toLowerCase().indexOf(word);
      const end = start + word.length;
      const preview = document.createElement('span');
      const highlight = document.createElement('mark');
      highlight.textContent = body.slice(start,end);
      preview.append((start > 32 ? '…' : '') + body.slice(Math.max(start-32,0),start), highlight,
        body.slice(end,end+72) + (body.length > end+72 ? '…' : ''));
      row.append(preview);
    }
    row.onclick = () => dialog.close();
    results.append(row);
  }
  if (hits.length) select(0);
  else {
    const message = document.createElement('p');
    message.textContent = root.lang === 'ru' ? 'Ничего не найдено' : 'No results found';
    results.append(message);
  }
}
function openSearch() {
  dialog.showModal();
  input.value = '';
  input.focus();
  search();
}
document.querySelector('.search').onclick = openSearch;
dialog.onclick = e => { if (e.target === dialog) dialog.close(); };
input.oninput = search;
input.onkeydown = e => {
  if (e.key === 'Escape') {
    e.preventDefault();
    dialog.close();
    return;
  }
  if (!['Enter','ArrowDown','ArrowUp'].includes(e.key)) return;
  e.preventDefault();
  const count = results.childElementCount;
  if (e.key === 'Enter') results.children[selected]?.click();
  else select((selected + (e.key === 'ArrowDown' ? 1 : -1) + count) % count);
};
document.addEventListener('keydown', e => {
  if (!dialog.open && (e.key === '/' || ((e.ctrlKey || e.metaKey) && e.code === 'KeyK'))) {
    e.preventDefault();
    openSearch();
  }
});

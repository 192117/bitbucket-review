(() => {
  'use strict';

  const statuses = {
    ADD: ['A', 'Добавлен'], DELETE: ['D', 'Удалён'], MODIFY: ['M', 'Изменён'],
    MOVE: ['R', 'Переименован'], COPY: ['C', 'Скопирован'], SUBMODULE: ['S', 'Подмодуль']
  };
  const normalize = s => s.normalize('NFC').toLowerCase();

  // Keep the order of first appearance of each directory in the diff.
  function group(files, flat) {
    const root = { children: new Map() };
    for (const file of files) {
      const parts = file.path.split('/');
      const name = parts.pop();
      let node = root;
      if (!flat) {
        for (const part of parts) {
          if (!node.children.has(part + '/')) {
            const path = node.path ? node.path + '/' + part : part;
            node.children.set(part + '/', { name: part, path, count: 0, children: new Map() });
          }
          node = node.children.get(part + '/');
          node.count++;
        }
      }
      node.children.set(file.path, { name, path: file.path, file });
    }
    return root;
  }

  function create(container, { onSelect, onClose, onReset }) {
    const { icon, el: element, button } = globalThis.BBR;
    const panel = element('section', 'bb-tree');
    const header = element('div', 'bt-header');
    const count = element('span', 'bt-count');
    count.setAttribute('aria-live', 'polite');
    header.append(element('strong', 'bt-title', 'Файлы'), count);

    const modes = element('div', 'bt-modes');
    const tree = button('Дерево', 'tree', () => setFlat(false), 'bt-action');
    const list = button('Список', 'list', () => setFlat(true), 'bt-action');
    modes.append(tree, list);
    const collapse = button('Свернуть папки', 'collapse', () => {
      const visibleDirs = [...rows.values()].filter(item => item.children);
      const groups = folded();
      if (visibleDirs.some(item => !groups.has(item.path))) {
        // Fold all levels, including the children of already folded directories.
        const stack = [root];
        while (stack.length) {
          for (const node of stack.pop().children.values()) {
            if (node.children) {
              groups.add(node.path);
              stack.push(node);
            }
          }
        }
      } else groups.clear();
      render();
      reveal(activeRow());
    }, 'bt-action');
    header.append(modes, collapse, button('Закрыть дерево', 'close', onClose, 'bt-action'));

    const search = element('div', 'bt-search');
    const input = element('input', 'bt-input');
    input.type = 'search';
    input.placeholder = 'Поиск по пути';
    input.autocomplete = 'off';
    input.spellcheck = false;
    input.setAttribute('aria-label', 'Поиск по пути файла');
    search.append(icon('search'), input);
    const body = element('div', 'bt-body');
    body.tabIndex = 0;
    body.setAttribute('role', 'tree');
    body.setAttribute('aria-label', 'Изменённые файлы');
    const empty = element('div', 'bt-empty');
    const message = element('span', 'bt-message');
    const reset = element('button', 'bt-reset');
    reset.type = 'button';
    empty.append(message, reset);
    panel.append(header, search, body, empty);
    container.replaceChildren(panel);

    let files = [], matches = [], total = 0, active, cursor, root;
    let flat = false, query = '', manualUntil = 0;
    const collapsed = new Set(), searchCollapsed = new Set();
    const folded = () => query ? searchCollapsed : collapsed;
    const rows = new Map(), leaves = new Map();
    const activeRow = () => leaves.get(active);

    function fileRow(row, item) {
      const { path, name, file } = item;
      const moved = file.oldPath && file.oldPath !== path;
      const [letter, description] = Object.hasOwn(statuses, file.type) ?
        statuses[file.type] : ['·', file.type || 'Изменён'];
      const label = moved ? file.oldPath + ' → ' + path : path;
      row.dataset.path = path;
      row.title = label + ' · ' + description;
      const caption = element('span', 'bt-caption');
      caption.append(element('bdi', 'bt-name', name));
      if (flat && name !== path) caption.append(element('bdi', 'bt-directory', path.slice(0, -name.length - 1)));
      row.append(icon('file'), caption);
      if (file.updated&&!file.viewed) {
        row.title += ' · ' + file.updated;
        row.append(element('span', 'bt-updated'));
      }
      if (file.count > 0) {
        const badge = element('span', 'bt-discussions');
        badge.append(icon('comment', 13), String(file.count));
        badge.title = 'Открытые обсуждения · ' + file.count;
        row.title += ' · ' + badge.title;
        row.append(badge);
      }
      if (file.viewed) {
        row.classList.add('bt-viewed');
        row.title += ' · Просмотрен';
        const mark = element('span', 'bt-tick');
        mark.append(icon('check', 14));
        row.append(mark);
      }
      const status = element('span', 'bt-status', letter);
      status.dataset.type = letter;
      row.append(status);
      row.setAttribute('aria-label', row.title);
      row.setAttribute('aria-selected', String(active === path));
      leaves.set(path, row);
    }

    function render() {
      const previous = cursor && (cursor.dataset.path || cursor.dataset.folder);
      const oldTop = body.scrollTop;
      rows.clear();
      leaves.clear();
      const fragment = document.createDocumentFragment();
      const stack = [{ parent: root, level: 1, children: root.children.values(), index: 0 }];
      let retained, hasOpen = false, hasFolder = false;
      while (stack.length) {
        const level = stack.at(-1);
        let { value: item, done } = level.children.next();
        if (done) { stack.pop(); continue; }
        let name = item.name;
        while (item.children?.size === 1) {
          const next = item.children.values().next().value;
          if (!next.children) break;
          item = next;
          name += '/' + item.name;
        }
        const row = element('div', 'bt-row');
        row.id = 'bbr-tree-' + rows.size;
        row.style.setProperty('--bt-depth', Math.min(5, level.level - 1));
        row.setAttribute('role', 'treeitem');
        row.setAttribute('aria-level', String(level.level));
        row.setAttribute('aria-posinset', String(++level.index));
        row.setAttribute('aria-setsize', String(level.parent.children.size));
        if (item.file) {
          fileRow(row, item);
        } else {
          const open = !folded().has(item.path);
          hasFolder = true;
          hasOpen ||= open;
          row.dataset.folder = item.path;
          row.title = item.path + ' · Файлов ' + item.count;
          row.setAttribute('aria-label', row.title);
          row.setAttribute('aria-expanded', String(open));
          row.append(icon(open ? 'chevronDown' : 'chevronRight', 13), icon('folder'),
            element('bdi', 'bt-name', name), element('span', 'bt-number', item.count));
          if (open) stack.push({ parent: item, parentRow: row, level: level.level + 1,
                                children: item.children.values(), index: 0 });
        }
        if (item.path === previous) retained = row;
        rows.set(row, { ...item, parentRow: level.parentRow });
        fragment.append(row);
      }
      body.replaceChildren(fragment);
      body.scrollTop = oldTop;
      tree.setAttribute('aria-pressed', String(!flat));
      list.setAttribute('aria-pressed', String(flat));
      collapse.disabled = !hasFolder;
      const foldAll = hasOpen || !hasFolder;
      collapse.title = foldAll ? 'Свернуть папки' : 'Развернуть папки';
      collapse.setAttribute('aria-label', collapse.title);
      collapse.replaceChildren(icon(foldAll ? 'collapse' : 'expand'));
      count.textContent = matches.length === total ? String(total) : matches.length + '/' + total;
      count.title = 'Показано ' + matches.length + ' из ' + total;
      empty.hidden = !!matches.length;
      body.hidden = !matches.length;
      message.textContent = query ? 'Совпадений нет' : total ? 'Файлы скрыты фильтром' : 'Нет изменённых файлов';
      reset.hidden = !query && !total;
      reset.textContent = query ? 'Очистить поиск' : 'Сбросить фильтры';
      point(retained || activeRow() || body.firstElementChild, false);
    }

    function reveal(row) {
      if (!row || !body.clientHeight) return;
      // Scrolling only the tree keeps the page's diff anchor intact.
      const top = row.offsetTop, end = top + row.offsetHeight;
      if (top < body.scrollTop) body.scrollTop = top;
      else if (end > body.scrollTop + body.clientHeight) body.scrollTop = end - body.clientHeight;
    }

    function point(row, scroll = true) {
      cursor?.classList.remove('bt-cursor');
      cursor = row;
      if (!row) { body.removeAttribute('aria-activedescendant'); return; }
      row.classList.add('bt-cursor');
      body.setAttribute('aria-activedescendant', row.id);
      if (scroll) reveal(row);
    }

    function activate(path) {
      if (active === path) return;
      activeRow()?.setAttribute('aria-selected', 'false');
      active = path;
      if (!flat && path && !activeRow() && matches.some(f => f.path === path)) {
        for (const dir of folded()) if (path.startsWith(dir + '/')) folded().delete(dir);
        render();
      }
      const row = activeRow();
      if (!row) return;
      row.setAttribute('aria-selected', 'true');
      if (!input.matches(':focus') && performance.now() >= manualUntil) point(row);
    }

    function choose(row) {
      const item = rows.get(row);
      if (!item) return;
      point(row);
      if (item.file) {
        onSelect(item.path);
      } else {
        const groups = folded();
        if (!groups.delete(item.path)) groups.add(item.path);
        render();
        reveal(cursor);
      }
    }

    function update(next, path, overall = next.length) {
      const first = !files.length;
      files = next;
      total = overall;
      matches = query ? files.filter(f => normalize(f.path).includes(query) ||
        (f.oldPath && normalize(f.oldPath).includes(query))) : files;
      root = group(matches, flat);
      render();
      activate(path);
      if (first) reveal(activeRow());
    }

    function setFlat(value) {
      if (flat === value) return;
      flat = value;
      update(files, active, total);
      reveal(activeRow());
    }

    function filter() {
      query = normalize(input.value.trim());
      searchCollapsed.clear();
      update(files, active, total);
      if (query) { body.scrollTop = 0; point(body.firstElementChild, false); }
      else reveal(activeRow());
    }

    reset.onclick = () => {
      if (query) { input.value = ''; filter(); }
      else onReset();
      input.focus({ preventScroll: true });
    };
    input.oninput = filter;
    input.onkeydown = e => {
      if (e.isComposing || e.ctrlKey || e.metaKey || e.altKey) return;
      if (e.key === 'Enter' && matches.length) onSelect(matches[0].path);
      else if (e.key === 'ArrowDown' && rows.size) {
        body.focus({ preventScroll: true });
        point(body.firstElementChild);
      } else if (e.key === 'Escape' && input.value) {
        input.value = '';
        filter();
      } else return;
      e.preventDefault();
      e.stopPropagation();
    };
    body.addEventListener('wheel', () => { manualUntil = performance.now() + 700; }, { passive: true });
    body.onclick = e => {
      const row = e.target.closest('.bt-row');
      if (!row) return;
      body.focus({ preventScroll: true });
      choose(row);
    };
    // A pointer press must not move the row away before click.
    body.onfocus = () => { if (body.matches(':focus-visible')) reveal(cursor); };
    body.onkeydown = e => {
      if (e.altKey || e.ctrlKey || e.metaKey || !cursor) return;
      const item = rows.get(cursor);
      switch (e.key) {
        case 'ArrowDown': point(cursor.nextElementSibling || cursor); break;
        case 'ArrowUp': point(cursor.previousElementSibling || cursor); break;
        case 'Home': point(body.firstElementChild); break;
        case 'End': point(body.lastElementChild); break;
        case 'ArrowRight':
          if (item.children) {
            if (folded().has(item.path)) choose(cursor);
            else point(cursor.nextElementSibling);
          }
          break;
        case 'ArrowLeft':
          if (item.children && !folded().has(item.path)) choose(cursor);
          else if (item.parentRow) point(item.parentRow);
          break;
        case 'Enter':
        case ' ': choose(cursor); break;
        default: return;
      }
      e.preventDefault();
      e.stopPropagation();
      manualUntil = performance.now() + 700;
    };
    update([], null);
    return {
      update, activate,
      focus() { reveal(activeRow()); input.focus({ preventScroll: true }); input.select(); },
      destroy() { panel.remove(); rows.clear(); leaves.clear(); files = matches = []; root = cursor = null; }
    };
  }

  globalThis.BBRTree = { create };
})();

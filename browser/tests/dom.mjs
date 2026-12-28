// Tiny DOM for component logic in Node. No CSS layout, browser permissions or rendering.
const dataKey = name => name.slice(5).replace(/-([a-z])/g, (_, c) => c.toUpperCase());
const data = () => new Proxy(Object.create(null), {set(o, k, v) { o[k] = String(v); return true; }});

export function fire(target, type, props = {}) {
  const event = {
    target, type, bubbles: true, defaultPrevented: false,
    preventDefault() { this.defaultPrevented = true; },
    stopPropagation() { this.cancelBubble = true; },
    composedPath() { return path; }, ...props
  };
  const path = [];
  for (let node = target; node; node = node.parentNode || node.host) path.push(node);
  for (const node of path) {
    event.currentTarget = node;
    node['on' + type]?.(event);
    for (const fn of [...(node.events?.[type] || [])]) fn.call(node, event);
    if (!event.bubbles || event.cancelBubble) break;
  }
  return event;
}

class Element {
  constructor(name, type = 1) {
    this.nodeType = type;
    this.tagName = this.nodeName = name.toUpperCase();
    this.parentNode = null;
    this.childNodes = [];
    this.events = Object.create(null);
    this.dataset = data();
    this.attributes = Object.create(null);
    this.style = { setProperty(k, v) { this[k] = String(v); }, removeProperty(k) { delete this[k]; } };
    this.className = this.id = this.value = '';
    this.hidden = this.disabled = false;
    this.clientHeight = this.offsetHeight = 30;
    this.clientWidth = this.offsetWidth = 280;
    this.scrollTop = this.scrollLeft = this.offsetTop = 0;
  }
  get classList() {
    const all = new Set(this.className.split(/\s+/).filter(Boolean));
    const toggle = (item, enabled = !all.has(item)) => {
      if (enabled) all.add(item); else all.delete(item);
      this.className = [...all].join(' ');
      return enabled;
    };
    return { toggle, contains: k => all.has(k), add: (...keys) => keys.forEach(k => toggle(k, true)),
      remove: (...keys) => keys.forEach(k => toggle(k, false)) };
  }
  get children() { return this.childNodes.filter(e => e.nodeType === 1); }
  get firstElementChild() { return this.children[0] || null; }
  get lastElementChild() { return this.children.at(-1) || null; }
  get firstChild() { return this.childNodes[0] || null; }
  get parentElement() { return this.parentNode?.nodeType === 1 ? this.parentNode : null; }
  get nextElementSibling() { const a = this.parentNode?.children || []; return a[a.indexOf(this) + 1] || null; }
  get previousElementSibling() { const a = this.parentNode?.children || []; return a[a.indexOf(this) - 1] || null; }
  get textContent() { return this.nodeType === 3 ? this.data : this.childNodes.map(n => n.textContent).join(''); }
  set textContent(s) {
    if (this.nodeType === 3) this.data = String(s);
    else this.replaceChildren(...(s === '' || s == null ? [] : [String(s)]));
  }
  getRootNode() { return this.parentNode?.getRootNode() || this; }
  get isConnected() { const root = this.getRootNode(); return root === document || !!root.host?.isConnected; }
  attachShadow() { this.shadowRoot = document.createDocumentFragment(); this.shadowRoot.host = this; return this.shadowRoot; }
  contains(child) { return child === this || !!child?.parentNode && this.contains(child.parentNode); }
  insertBefore(node, ref) {
    if (!(node instanceof Element)) node = document.createTextNode(node);
    if (node.nodeType === 11) { for (const n of [...node.childNodes]) this.insertBefore(n, ref); return; }
    node.remove();
    node.parentNode = this;
    if (ref) this.childNodes.splice(this.childNodes.indexOf(ref), 0, node);
    else this.childNodes.push(node);
    return node;
  }
  append(...nodes) { for (const n of nodes) this.insertBefore(n); }
  appendChild(node) { return this.insertBefore(node); }
  prepend(...nodes) { const ref = this.firstChild; for (const n of nodes) this.insertBefore(n, ref); }
  replaceChildren(...nodes) {
    for (const n of this.childNodes) n.parentNode = null;
    this.childNodes = [];
    this.append(...nodes);
  }
  remove() {
    if (!this.parentNode) return;
    const a = this.parentNode.childNodes;
    a.splice(a.indexOf(this), 1);
    this.parentNode = null;
  }
  setAttribute(k,v) {
    if (k.startsWith('data-')) this.dataset[dataKey(k)] = v;
    else if (k === 'class') this.className = String(v);
    else if (['id', 'type', 'title', 'href'].includes(k)) this[k] = String(v);
    else if (k === 'hidden' || k === 'disabled') this[k] = true;
    else this.attributes[k] = String(v);
  }
  getAttribute(k) {
    if (k.startsWith('data-')) return this.dataset[dataKey(k)] ?? null;
    if (k === 'class') return this.className || null;
    if (k === 'hidden' || k === 'disabled') return this[k] ? '' : null;
    return this.attributes[k] ?? this[k] ?? null;
  }
  hasAttribute(k) { return this.getAttribute(k) != null; }
  removeAttribute(k) {
    if (k.startsWith('data-')) delete this.dataset[dataKey(k)];
    else if (k === 'disabled' || k === 'hidden') this[k] = false;
    else delete this.attributes[k];
  }
  toggleAttribute(k, set = !this.hasAttribute(k)) {
    if (set) this.setAttribute(k, ''); else this.removeAttribute(k);
    return set;
  }
  matches(selector) {
    if (selector === ':focus-within') return this.contains(this.getRootNode().activeElement);
    if (selector === ':focus') return this.getRootNode().activeElement === this;
    return selector.split(',').some(s => {
      const rest = s.trim().replace(/\[([-\w]+)(?:=["']?([^"'\]]*)["']?)?\]/g, (_, k,v) =>
        (v === undefined ? this.hasAttribute(k) : this.getAttribute(k) === v) ? '' : '!')
        .replace(/\.([-\w]+)/g, (_, cls) => this.classList.contains(cls) ? '' : '!')
        .replace(/#([-\w]+)/g, (_, id) => this.id === id ? '' : '!');
      return !rest || rest === '*' || this.tagName === rest.toUpperCase();
    });
  }
  closest(s) { return this.matches(s) ? this : this.parentElement?.closest(s) ?? null; }
  querySelectorAll(s) {
    const result = [];
    function visit(node) {
      for (const el of node.children) { if (el.matches(s)) result.push(el); visit(el); }
    }
    visit(this);
    return result;
  }
  querySelector(s) { return this.querySelectorAll(s)[0] || null; }
  addEventListener(type, fn, options) {
    (this.events[type] ??= new Set()).add(fn);
    options?.signal?.addEventListener('abort', () => this.removeEventListener(type, fn), { once: true });
  }
  removeEventListener(type, fn) { this.events[type]?.delete(fn); }
  dispatchEvent(event) { return !fire(this, event.type, event).defaultPrevented; }
  click() { if (!this.disabled) fire(this, 'click'); }
  focus() { this.getRootNode().activeElement = this; fire(this, 'focus', {bubbles:false}); }
  select() { this.focus(); }
  getBoundingClientRect() {
    const top = this.offsetTop, width = this.offsetWidth, height = this.offsetHeight;
    return { x: 0, y: top, left: 0, right: width, top, bottom: top + height, width, height };
  }
}

export function installDOM() {
  const doc = new Element('#document', 9);
  Object.assign(globalThis, { document: doc, window: globalThis, Element, HTMLElement: Element, Node: Element });
  doc.createElement = tag => new Element(tag);
  doc.createElementNS = (_,tag) => new Element(tag);
  doc.createDocumentFragment = () => new Element('#fragment', 11);
  doc.createTextNode = text => Object.assign(new Element('#text', 3), { data:String(text) });
  doc.documentElement = new Element('html');
  doc.body = new Element('body');
  doc.append(doc.documentElement);
  doc.documentElement.append(doc.body);
  return doc;
}

(() => {
  'use strict';
  const paths = {
    branch:'M3 12h5m8 0h5M8 12a4 4 0 1 1 8 0 4 4 0 1 1-8 0',
    chevronDown:'m6 9 6 6 6-6', chevronRight:'m9 6 6 6-6 6', up:'m6 15 6-6 6 6',
    folder:'M2.5 6a2 2 0 0 1 2-2H10l2 3h7.5a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2h-15a2 2 0 0 1-2-2z',
    file:'M14 2H5v20h14V7l-5-5v5h5', comment:'M6 17H4a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h16a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2h-8l-6 4z',
    check:'m4 12 5 5L20 6',search:'M18 10a7.5 7.5 0 1 1-15 0 7.5 7.5 0 1 1 15 0ZM16 16l5 5',
    close:'M6 6l12 12M6 18 18 6',tree:'M3 3h5v5H3zM15 10h6v5h-6zM15 18h6v4h-6zM5 8v12h10M5 13h10',
    list:'M8 5h13M8 12h13M8 19h13M3 5h.2M3 12h.2M3 19h.2',
    collapse:'m6 3 6 6 6-6M6 21l6-6 6 6',expand:'m6 9 6-6 6 6M6 15l6 6 6-6',
    external:'M14 3h7v7M21 3 10 14M10 5H4v15h15v-6',
    copy:'M9 9h12v12H9zM15 6V3H3v12h3',
    filter:'M3 5h18l-7 8v6l-4 2v-8z', panel:'M3 4h18v16H3zM9 4v16',
    inline:'M3 4h18v16H3zM3 12h18', split:'M3 4h18v16H3zM12 4v16',
    more:'M5 12h.2M12 12h.2M19 12h.2',
    refresh:'M20 6v5h-5M4 18v-5h5M20 11a8 8 0 0 0-14-4M4 13a8 8 0 0 0 14 4',
    settings:'M3 5h3m4 0h11M3 12h11m4 0h3M3 19h5m4 0h9M6 3h4v4H6zM14 10h4v4h-4zM8 17h4v4H8z',
    warning:'M12 3 2 21h20L12 3Zm0 6v5m0 3v.2',
    history:'m3 4 .5 6L9 8M4 9a9 9 0 1 1 0 7M12 7v5l3 2',
    changes:'M7 3v13M3 12l4 4 4-4M17 21V8m-4 4 4-4 4 4',
    next:'M5 12h14m-6-6 6 6-6 6'
  };
  function icon(name, size=16) {
    const ns='http://www.w3.org/2000/svg', svg=document.createElementNS(ns,'svg'), path=document.createElementNS(ns,'path');
    for (const [k,v] of Object.entries({width:size,height:size,viewBox:'0 0 24 24',fill:'none',stroke:'currentColor',
      'stroke-linecap':'round','stroke-linejoin':'round','stroke-width':name==='more'?4:1.75,'aria-hidden':'true'})) svg.setAttribute(k,v);
    path.setAttribute('d',paths[name]||paths.file);
    svg.append(path);
    return svg;
  }
  function el(tag, cls, ...children) {
    const element=document.createElement(tag);
    if(cls) element.className=cls;
    element.append(...children);
    return element;
  }
  function button(label, symbol, click, cls='tool') {
    const b=el('button',cls);
    b.type='button';
    if(symbol) b.append(icon(symbol));
    b.setAttribute('aria-label',label);
    b.title=label;
    b.addEventListener('click',click);
    return b;
  }
  function link(label,url) {
    const a=el('a','web',label,icon('external',14));
    a.href=url;
    a.rel='noopener noreferrer';
    a.target='_blank';
    return a;
  }
  function theme(root, preference) {
    let name=preference;
    if (!name || name==='auto') {
      const mode=document.documentElement.dataset.colorMode||document.body?.dataset.colorMode;
      const bg=getComputedStyle(document.body).backgroundColor.match(/[\d.]+/g)?.map(Number);
      name=['dark','light'].includes(mode)?mode:
        bg && (bg.length===3||bg[3]>0) ? (bg[0]*.3+bg[1]*.6+bg[2]*.1<130?'dark':'light'):
        matchMedia('(prefers-color-scheme:dark)').matches?'dark':'light';
    }
    root.host.dataset.theme=name;
    root.host.style.colorScheme=name;
  }
  Object.assign(globalThis.BBR,{icon,el,button,link,theme});
})();

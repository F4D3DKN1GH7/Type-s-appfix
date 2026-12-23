// Fills a <template> from an object and keeps it up to date.
// {{a.b}} inserts a value, <sc-if value> shows its content or not, <sc-for list as> repeats it.
'use strict';
const View = (() => {
  const get = (scope, path) => path.split('.').reduce((o, k) => (o == null ? undefined : o[k]), scope);
  const EVENTS = { onclick: 'click', onpointerdown: 'pointerdown', onpointermove: 'pointermove', onkeydown: 'keydown', oncommit: 'change' };

  // Text with {{}} in it, as a function of the scope. A lone {{x}} keeps its type.
  function expr(text) {
    const one = /^\s*\{\{([^}]+)\}\}\s*$/.exec(text);
    if (one) return (s) => get(s, one[1].trim());
    const parts = text.split(/\{\{([^}]+)\}\}/);
    return (s) => parts.map((p, i) => { if (i % 2 === 0) return p; const v = get(s, p.trim()); return v == null ? '' : v; }).join('');
  }

  // Each of these returns { nodes, update(scope) }.
  function build(tpl) {
    if (tpl.nodeType === 3) return text(tpl);
    if (tpl.nodeType !== 1) return null;
    const tag = tpl.localName;
    return tag === 'sc-if' ? when(tpl) : tag === 'sc-for' ? each(tpl) : element(tpl);
  }
  function group(tpl, into) {
    const kids = Array.from(tpl.childNodes).map(build).filter(Boolean);
    kids.forEach((k) => k.nodes.forEach((n) => into.appendChild(n)));
    return (s) => kids.forEach((k) => k.update(s));
  }
  function text(tpl) {
    const node = document.createTextNode(tpl.data);
    if (!tpl.data.includes('{{')) return { nodes: [node], update() {} };
    const f = expr(tpl.data);
    return { nodes: [node], update(s) { const v = f(s), t = v == null ? '' : String(v); if (node.data !== t) node.data = t; } };
  }
  // Content between two markers, so it can come and go without moving its neighbours.
  function block(tpl, before) {
    const frag = document.createDocumentFragment(), update = group(tpl, frag);
    const start = document.createComment('');
    frag.insertBefore(start, frag.firstChild);
    const end = frag.appendChild(document.createComment(''));
    return {
      show(s) { update(s); before.parentNode.insertBefore(frag, before); },
      update,
      remove() { const r = document.createRange(); r.setStartBefore(start); r.setEndAfter(end); r.deleteContents(); },
    };
  }
  function when(tpl) {
    const mark = document.createComment(''), f = expr(tpl.getAttribute('value'));
    let b = null;
    return { nodes: [mark], update(s) {
      if (f(s)) { if (b) b.update(s); else { b = block(tpl, mark); b.show(s); } } else if (b) { b.remove(); b = null; }
    } };
  }
  function each(tpl) {
    const mark = document.createComment(''), f = expr(tpl.getAttribute('list')), as = tpl.getAttribute('as'), blocks = [];
    return { nodes: [mark], update(s) {
      const list = f(s) || [];
      while (blocks.length > list.length) blocks.pop().remove();
      list.forEach((item, i) => {
        const scope = Object.create(s); scope[as] = item;
        if (blocks[i]) blocks[i].update(scope); else { blocks[i] = block(tpl, mark); blocks[i].show(scope); }
      });
    } };
  }
  function element(tpl) {
    const el = document.createElementNS(tpl.namespaceURI, tpl.localName), live = [];
    let value = null;
    for (const a of Array.from(tpl.attributes)) {
      if (!a.value.includes('{{')) { el.setAttribute(a.name, a.value); continue; }
      const f = expr(a.value), name = a.name;
      const event = name === 'onchange' ? (tpl.getAttribute('type') === 'file' ? 'change' : 'input') : EVENTS[name];
      if (event) {
        let fn = null;
        el.addEventListener(event, (e) => { if (fn) fn(e); });
        live.push((s) => { fn = f(s); });
      } else if (name === 'value') value = f;
      else if (name === 'disabled') live.push((s) => { el.disabled = !!f(s); });
      else {
        let old;
        live.push((s) => { const v = f(s), t = v == null ? '' : String(v); if (t !== old) el.setAttribute(name, old = t); });
      }
    }
    const kids = group(tpl, el);
    return { nodes: [el], update(s) {
      live.forEach((f) => f(s));
      if (value) { const v = String(value(s)); if (el.value !== v && !(el.type === 'password' && el === document.activeElement)) el.value = v; }
      kids(s);
    } };
  }
  return { mount(template, into) { return group(template.content, into); } };
})();

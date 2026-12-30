// Runs in headless Chrome for RunPageBrowserTest. Loads the pages the test wrote, their policy in
// place, in frames of a given size, uses them as a reader would, and writes what it saw as JSON
// into #run-page-result. Nothing here decides pass or fail: the test does.
(async function () {
  var out = {};
  var frame;
  var win;
  var doc;

  function wait() {
    return new Promise(function (done) { setTimeout(done, 20); });
  }

  async function open(page, fragment, width, height) {
    if (frame) frame.remove();
    frame = document.createElement('iframe');
    frame.width = width || 1200;
    frame.height = height || 700;
    frame.style.border = '0';
    var loaded = new Promise(function (done) { frame.onload = done; });
    frame.src = page + (fragment || '');
    document.body.appendChild(frame);
    await loaded;
    await wait();
    win = frame.contentWindow;
    doc = win.document;
    win.failures = [];
    win.addEventListener('error', function (e) { win.failures.push(e.message); });
  }

  function all(selector, within) {
    return Array.from((within || doc).querySelectorAll(selector));
  }

  function one(selector, within) {
    var el = (within || doc).querySelector(selector);
    if (!el) throw new Error('nothing matches ' + selector);
    return el;
  }

  function shown() {
    return all('article.run').filter(function (a) { return a.getClientRects().length > 0; });
  }

  function run(n) {
    return one('#run-' + n);
  }

  function inView(el) {
    var r = el.getBoundingClientRect();
    return r.height > 0 && r.top >= -1 && r.top < win.innerHeight;
  }

  function name(el) {
    if (!el || el === doc.body) return 'none';
    if (el.matches('.headline')) return 'headline ' + el.closest('article').id;
    var ids = el.getAttribute('data-scope-id');
    if (ids) ids = ' ' + ids + ':' + el.getAttribute('data-task-id');
    return (el.id || el.getAttribute('class') || el.localName) + (ids || '');
  }

  function look(target) {
    var closed = 0;
    for (var el = target && target.parentElement; el; el = el.parentElement) {
      if (el.localName === 'details' && !el.open) closed++;
    }
    return {
      shown: shown().map(function (a) { return a.id; }).join(),
      unhidden: all('article.run:not([hidden])').length,
      current: all('nav [aria-current="true"]').map(function (a) {
        return a.getAttribute('href');
      }).join(),
      otherCurrent: all('nav [aria-current]').length,
      top: Math.round(win.scrollY),
      headlineInView: shown().length === 1 && inView(one('.headline', shown()[0])),
      targetInView: !!target && inView(target),
      closedAround: closed,
      openExact: all('details.exact[open]').length,
      focus: name(doc.activeElement),
      failures: win.failures.join(),
    };
  }

  function target(fragment) {
    return fragment.length > 1 ? doc.getElementById(fragment.slice(1)) : null;
  }

  async function go(change) {
    var moved = new Promise(function (done) {
      win.addEventListener('hashchange', done, { once: true });
    });
    change();
    await moved;
    await wait();
  }

  function click(el, init) {
    el.dispatchEvent(new win.MouseEvent('click', Object.assign(
      { bubbles: true, cancelable: true, view: win, button: 0, detail: 1 }, init)));
  }

  // Whether the page kept the key from doing what it does by itself
  function press(el, key, init) {
    return !el.dispatchEvent(new win.KeyboardEvent('keydown', Object.assign(
      { bubbles: true, cancelable: true, key: key }, init)));
  }

  function button(n, text) {
    return all('.player button', run(n)).find(function (b) { return b.textContent === text; });
  }

  function rowOf(el) {
    return one('tr[data-scope-id="' + el.getAttribute('data-scope-id') + '"][data-task-id="'
      + el.getAttribute('data-task-id') + '"]', el.closest('article'));
  }

  // What the player of run n shows
  function player(n) {
    var r = run(n);
    var controls = r.querySelector('.player');
    function steps(selector) {
      return all(selector, r).map(function (el) { return +el.getAttribute('data-step'); });
    }
    return {
      status: controls ? one('[aria-live]', controls).textContent : 'none',
      disabled: controls ? all('button', controls).filter(function (b) {
        return b.getAttribute('aria-disabled') === 'true';
      }).map(function (b) { return b.textContent; }).join() : 'none',
      later: steps('.cause [data-step].later'),
      gone: all('.cause [data-step]', r).filter(function (el) {
        return win.getComputedStyle(el).display === 'none';
      }).map(function (el) { return +el.getAttribute('data-step'); }),
      pending: all('.cause .pending', r).map(name),
      saysNotEnded: all('.cause .not-ended', r).filter(function (el) {
        return win.getComputedStyle(el).display !== 'none';
      }).map(function (el) { return name(el.parentNode); }),
      diagramPins: steps('.cause .pin.current'),
      clockPins: steps('.clock .pin.current'),
      marks: all('.current', r).length,
      items: all('.steps li', r).map(function (li, i) {
        return li.getAttribute('aria-current') === 'step' ? i + 1 : 0;
      }).filter(Boolean),
      anyItem: all('.steps [aria-current]', r).length,
      clockHides: all('.clock .later, .clock .pending', r).length,
    };
  }

  function styles(root, properties) {
    return all('*', root).filter(function (el) {
      return !el.closest('.player'); // not printed
    }).map(function (el) {
      var s = win.getComputedStyle(el);
      return properties.map(function (p) { return s.getPropertyValue(p); }).join('|');
    });
  }

  // Whether the diagram stays in the window while a long list of steps is scrolled past it
  function staysInView() {
    var steps = one('.steps');
    steps.style.minHeight = '2000px';
    win.scrollTo(0, 0);
    win.scrollTo(0, steps.getBoundingClientRect().top + 1000);
    var stays = one('.player').getBoundingClientRect().top >= 0;
    steps.style.minHeight = '';
    win.scrollTo(0, 0);
    return stays;
  }

  function layout() {
    var d = doc.documentElement;
    var stays = staysInView();
    var cause = one('.cause');
    var picture = cause.getBoundingClientRect();
    var steps = one('.steps').getBoundingClientRect();
    return {
      width: win.innerWidth,
      fits: d.scrollWidth <= d.clientWidth,
      stepsRight: steps.left >= picture.right && steps.top < picture.bottom,
      stepsBelow: steps.top >= picture.bottom,
      stepsFullWidth: Math.abs(steps.width - doc.body.getBoundingClientRect().width) < 1,
      wholeDiagram: cause.scrollWidth <= cause.clientWidth,
      staysInView: stays,
      scrollingTables: all('.exact section').filter(function (s) {
        return s.scrollWidth > s.clientWidth && win.getComputedStyle(s).overflowX === 'auto';
      }).length,
      wideTable: all('.exact table').some(function (t) {
        return t.getBoundingClientRect().width > d.clientWidth;
      }),
    };
  }

  try {
    // ── which run is shown, for each fragment, at load and later
    out.load = {};
    out.change = {};
    for (var fragment of FRAGMENTS) {
      await open('runs.html', fragment);
      out.load[fragment] = look(target(fragment));
      await open('runs.html', '#run-1');
      if (fragment === '#run-1') await go(function () { win.location.hash = '#run-3'; });
      await go(function () { win.location.hash = fragment; });
      out.change[fragment] = look(target(fragment));
    }

    // Too low for the first headline, which is no reason to scroll to it
    await open('runs.html', '', 400, 100);
    out.lowWindow = look();

    // The browser opens and scrolls to a fragment by itself, so that is undone first
    await open('runs.html', '#scope-3');
    all('details').forEach(function (d) { d.open = false; });
    win.scrollTo(0, 0);
    win.dispatchEvent(new win.HashChangeEvent('hashchange'));
    out.byTheScript = look(target('#scope-3'));

    // ── the script's own scroll to a headline. Chrome scrolls to a fragment by itself too, when
    // a script changes it, so that is undone and the page is told of the change once more
    async function scrolledByTheScript(page, n, width, height, from) {
      await open(page, '', width, height);
      await go(function () { win.location.hash = '#run-' + n; });
      win.scrollTo(0, from || 0);
      win.dispatchEvent(new win.HashChangeEvent('hashchange'));
      var r = one('.headline', run(n)).getBoundingClientRect();
      return { top: r.top, bottom: r.bottom, height: win.innerHeight, scrolled: win.scrollY };
    }
    out.tooLow = await scrolledByTheScript('runs.html', 4, 400, 100);
    out.smallWindow = await scrolledByTheScript('twelve.html', 12, 400, 500);
    out.tallFromBelow = await scrolledByTheScript('twelve.html', 12, 400, 40, 1e6);
    out.wellSeen = await scrolledByTheScript('runs.html', 4, 1200, 700);

    // ── the whole of a task row of the clock takes the click, and the numbers still do
    await open('runs.html');
    var points = 0;
    var missed = 0;
    var notPointers = 0;
    var blank;
    all('.clock .row.task', run(2)).forEach(function (r) {
      one('.bar', r).scrollIntoView({ block: 'center' });
      var svg = r.closest('svg').getBoundingClientRect();
      var box = r.closest('.clock-scroll').getBoundingClientRect();
      var bar = one('.bar', r).getBoundingClientRect();
      var label = one('.label', r).getBoundingClientRect();
      [label.top + label.height / 2, bar.bottom + 3].forEach(function (y) {
        var to = Math.min(svg.right, box.right) - 8;
        for (var x = Math.max(svg.left, box.left) + 8; x < to; x += 7) {
          var hit = doc.elementFromPoint(x, y);
          points++;
          if (!hit || hit.closest('.row') !== r) missed++;
          else if (win.getComputedStyle(hit).cursor !== 'pointer') notPointers++;
        }
      });
      blank = doc.elementFromPoint(Math.min(svg.right, box.right) - 8, bar.bottom + 3);
    });
    click(blank);
    var hiddenNumbers = all('.clock .pin', run(2)).filter(function (pin) {
      pin.scrollIntoView({ block: 'center', inline: 'center' });
      var at = one('rect', pin).getBoundingClientRect();
      var hit = doc.elementFromPoint(at.left + at.width / 2, at.top + 2);
      return !hit || hit.closest('.pin') !== pin;
    }).length;
    out.wholeRow = { points: points, missed: missed, notPointers: notPointers,
      marked: all('.marked').map(name).join(), hiddenNumbers: hiddenNumbers };

    // ── the strip, Back and Forward
    await open('runs.html');
    var walk = [look()];
    await go(function () { one('nav a[href="#run-4"]').click(); });
    walk.push(look());
    await go(function () { one('nav a[href="#run-1"]').click(); });
    walk.push(look());
    await go(function () { win.history.back(); });
    walk.push(look());
    await go(function () { win.history.back(); });
    walk.push(look());
    await go(function () { win.history.forward(); });
    walk.push(look());
    out.walk = walk;

    // ── the step player of run 2, which is shown first
    await open('runs.html');
    var address = win.location.href;
    var entries = win.history.length;
    out.playerHidden = all('.player').some(function (p) { return p.hidden; });
    out.steps = { start: player(2) };
    button(2, 'Next').focus();
    for (var k = 1; k <= 10; k++) {
      button(2, 'Next').click();
      out.steps['next ' + k] = player(2);
    }
    out.steps.focus = name(doc.activeElement) + ' ' + doc.activeElement.textContent;
    button(2, 'Back').click();
    out.steps['back from the end'] = player(2);
    button(2, 'Show all').click();
    out.steps['show all'] = player(2);
    button(2, 'Back').click();
    out.steps['back from all'] = player(2);
    all('.steps button', run(2))[0].click();
    button(2, 'Back').click();
    out.steps['back from 1'] = player(2);
    click(all('.steps li span', run(2))[2]);
    out.steps['item 3'] = player(2);
    click(one('.cause .pin[data-step="5"] circle', run(2)));
    out.steps['diagram pin 5'] = player(2);
    click(one('.clock .pin[data-step="6"] rect', run(2)));
    out.steps['clock pin 6'] = player(2);
    var plain = one('.cause .pin[data-step="5"] circle', run(2));
    var now = one('.cause .pin[data-step="6"] circle', run(2));
    var plainRect = one('.clock .pin[data-step="5"] rect', run(2));
    var nowRect = one('.clock .pin[data-step="6"] rect', run(2));
    out.pinStrokes = [plain, now, plainRect, nowRect].map(function (el) {
      return win.getComputedStyle(el).stroke === 'none'
        ? 0 : parseFloat(win.getComputedStyle(el).strokeWidth);
    });
    out.steps['another run'] = player(1);
    await go(function () { win.location.hash = '#run-1'; });
    await go(function () { win.location.hash = '#run-2'; });
    out.steps['after going away'] = player(2);
    out.steps['no end'] = {};
    await go(function () { win.location.hash = '#run-3'; });
    all('.steps button', run(3))[0].click();
    out.steps['no end'] = player(3);

    // ── a run with no diagram, and a step in the closed part of its list
    await go(function () { win.location.hash = '#run-5'; });
    var more = one('details.more-steps', run(5));
    var openBefore = more.open;
    click(one('.clock .pin[data-step="7"]', run(5)));
    out.noDiagram = { player: player(5), openBefore: openBefore, openAt7: more.open };
    click(one('.clock .pin[data-step="105"]', run(5)));
    out.noDiagram.at105 = player(5);
    out.noDiagram.openAt105 = more.open;

    // ── from a box or a row to its numbers
    await open('runs.html');
    var heard = [];
    doc.addEventListener('click', function (e) {
      heard.push([name(e.target.closest('[data-scope-id][data-task-id]')), e.button, e.detail,
        e.defaultPrevented].join());
    });
    function after(what, back) {
      var marked = all('.marked');
      var seen = {
        marked: marked.map(name).join(), focus: name(doc.activeElement),
        inView: marked.length === 1 && inView(marked[0]),
        open: all('details.exact[open]').map(function (d) { return d.closest('article').id; }).join(),
        heard: heard.splice(0).join(' '), prevented: what,
      };
      if (back) {
        press(doc.activeElement, 'Escape');
        seen.back = name(doc.activeElement);
        seen.backTo = doc.activeElement === back;
      }
      one('details.exact', run(2)).open = false;
      return seen;
    }
    var box = one('.cause .box[data-scope-id="3"][data-task-id="2"]');
    var row = one('.clock .row[data-scope-id="2"][data-task-id="3"]');
    out.tasks = {};
    click(box.querySelector('rect'));
    out.tasks.box = after(null, box);
    click(row.querySelector('text'));
    out.tasks.row = after(null, row);
    box.focus();
    out.tasks.enter = after(press(box, 'Enter'), box);
    row.focus();
    out.tasks.space = after(press(row, ' '), row);
    box.focus();
    out.tasks.spaceOnBox = after(press(box, ' '), box);
    // the clock is closed before the way back
    row.focus();
    press(row, 'Enter');
    one('.clock', run(2)).open = false;
    out.tasks.closedClock = after(null, row);

    button(2, 'Next').focus();
    press(doc.activeElement, 'Escape');
    out.escapeElsewhere = doc.activeElement.textContent;
    one('.marked').classList.remove('marked');
    var keys = {};
    box.focus();
    ['ArrowDown', 'ArrowRight', 'PageDown', 'End', 'Tab', 'a', 'Escape'].forEach(function (key) {
      keys[key] = press(box, key);
    });
    keys.ctrlEnter = press(box, 'Enter', { ctrlKey: true });
    keys.spaceOnPage = press(doc.body, ' ');
    keys.enterOnButton = press(button(2, 'Next'), 'Enter');
    out.keys = keys;
    out.tasks.otherKeys = after();

    click(one('.cause .scope > rect', run(2)));
    click(one('.clock .row.scope rect', run(2)));
    click(one('.cause .scope > text', run(2)));
    click(box, { button: 1 });
    out.tasks.nothing = after();
    var range = doc.createRange();
    range.selectNodeContents(box.querySelector('.label'));
    win.getSelection().addRange(range);
    var selected = !win.getSelection().isCollapsed;
    click(box);
    click(one('.steps li span', run(2)));
    out.selection = { selected: selected, after: after(), player: player(2) };
    // the selection is somewhere else for a key or a button
    press(box, 'Enter');
    out.selection.enter = after();
    button(2, 'Next').click();
    out.selection.next = player(2);
    all('.steps button', run(2))[3].click();
    out.selection.step = player(2);
    win.getSelection().removeAllRanges();
    out.addressKept = win.location.href === address;
    out.wrapped = all('a .box, button .box, a .row, button .row').length;

    // ── a folded box
    await open('folded.html');
    click(one('.cause .folded rect'));
    out.folded = { marked: all('.marked').length, open: all('details.exact[open]').length };

    // ── the export
    await open('runs.html');
    out.exportHidden = one('#export-json').hidden;
    var blob;
    var file;
    win.URL.createObjectURL = function (b) { blob = b; return 'blob:nothing'; };
    doc.addEventListener('click', function (e) {
      if (e.target.localName === 'a') { file = e.target.download; e.preventDefault(); }
    });
    one('#export-json').click();
    out.exported = { file: file, type: blob.type,
      same: (await blob.text()) === one('#trace-data').textContent };

    // ── layout
    await open('wide.html', '', 1200);
    one('details.exact').open = true;
    out.at1200 = layout();
    await open('wide.html', '', 1440);
    out.at1440 = layout();
    out.turn = { beside: 0, cutBeside: 0, backAndForth: 0 };
    for (var w = 1200; w <= 1440; w++) {
      frame.width = w;
      var at = layout();
      if (at.stepsRight && !out.turn.beside) out.turn.beside = w;
      if (at.stepsRight && !at.wholeDiagram) out.turn.cutBeside++;
      if (!at.stepsRight && out.turn.beside) out.turn.backAndForth++;
    }
    await open('narrow.html', '', 1200);
    out.narrow1200 = layout();
    await open('narrow.html', '', 900);
    out.narrow900 = layout();
    await open('narrow.html', '', 899);
    out.narrow899 = layout();
    await open('never.html', '', 1200);
    out.never1200 = layout();
    await open('never.html', '', 2400);
    out.never2400 = layout();
    await open('wide.html', '', 400);
    one('details.exact').open = true;
    all('details').forEach(function (d) { d.open = true; });
    out.at400 = layout();
    await open('runs.html', '', 400);
    all('details').forEach(function (d) { d.open = true; });
    out.strip400 = layout();

    // ── a number outside its box is brought into it, and the page stays where it is
    await open('runs.html', '', 400);
    function hiddenPins() {
      return all('.pin.current', run(2)).filter(function (pin) {
        var box = pin.closest('.cause, .clock-scroll').getBoundingClientRect();
        var at = pin.getBoundingClientRect();
        return at.left < box.left || at.right > box.right;
      }).length;
    }
    out.sideways = { before: one('.cause', run(2)).scrollLeft };
    button(2, 'Back').click();
    out.sideways.last = hiddenPins();
    out.sideways.moved = one('.cause', run(2)).scrollLeft > 0;
    button(2, 'Show all').click();
    button(2, 'Next').click();
    out.sideways.first = hiddenPins();
    out.sideways.top = win.scrollY;

    // ── what can be focused has a style that shows it
    await open('runs.html');
    all('details').forEach(function (d) { d.open = true; });
    click(one('.cause .box', run(2)));
    out.unseenFocus = all('a[href], button, summary, [tabindex]').filter(function (el) {
      if (!el.getClientRects().length) return false;
      el.focus({ focusVisible: true });
      var s = win.getComputedStyle(el);
      return doc.activeElement !== el || s.outlineStyle !== 'solid'
        || parseFloat(s.outlineWidth) < 3;
    }).map(name);

    // ── printing: the rules for print made to apply, and those for the screen not
    var look1 = ['display', 'stroke', 'stroke-width', 'stroke-dasharray', 'fill',
      'background-color', 'box-shadow', 'font-weight'];
    function print() {
      var changed = 0;
      Array.from(doc.styleSheets[0].cssRules).forEach(function (rule) {
        if (!(rule instanceof win.CSSMediaRule)) return;
        var media = rule.media.mediaText;
        if (media === 'print') { rule.media.mediaText = 'all'; changed++; }
        else if (/^not print|^screen/.test(media)) { rule.media.mediaText = 'not all'; changed++; }
      });
      return changed;
    }
    await open('runs.html');
    print();
    function printable() { return styles(run(1), look1).concat(styles(run(2), look1)); }
    var before = printable();
    await open('runs.html');
    all('.steps button', run(1))[0].click();
    all('.steps button', run(2))[2].click();
    var onScreen = printable();
    out.print = { rules: print() };
    var printed = printable();
    out.print.stepShowsOnScreen = onScreen.join() !== before.join();
    out.print.different = printed.map(function (s, i) {
      return s === before[i] ? '' : before[i] + ' > ' + s;
    }).filter(Boolean);
    out.print.shown = shown().length;
    out.print.unwanted = all('nav, .player, .player button, #export-json').filter(function (el) {
      return el.getClientRects().length > 0;
    }).length;
    out.print.exactOpen = all('details.exact[open]').length;

    // ── the sizes, anchors and corners the drawings get from the stylesheet, by kind of element;
    // two different ones of a kind are both named
    await open('drawings.html');
    out.drawings = {};
    function drawn(media) {
      all('.cause text, .cause rect, .clock text, .clock rect').forEach(function (el) {
        var s = win.getComputedStyle(el);
        var cls = el.getAttribute('class');
        var inClock = !!el.closest('.clock');
        var kind;
        var shape;
        if (el.localName === 'text') {
          kind = cls === 'word end' ? cls : cls.split(' ')[0];
          shape = s.fontSize + ' ' + s.textAnchor;
        } else {
          var pin = el.closest('.pin');
          kind = (inClock ? (pin ? 'pin' : cls) : el.parentNode.classList[0]) + ' rect';
          shape = s.rx;
        }
        kind = media + (inClock ? ' clock ' : ' cause ') + kind;
        var seen = out.drawings[kind];
        if (!seen) out.drawings[kind] = shape;
        else if (seen.split(', ').indexOf(shape) < 0) out.drawings[kind] += ', ' + shape;
      });
    }
    drawn('screen');
    print();
    drawn('print');
    var bars = all('.clock .bar').map(function (el) { return el.style; });
    out.drawn = {
      folded: all('.cause .folded').length,
      barColours: new Set(bars.map(function (s) { return s.fill; })).size,
      outlinedBars: bars.filter(function (s) { return s.stroke; }).length,
    };
  } catch (e) {
    out.error = String(e && e.stack ? e.stack : e);
  }

  if (frame) frame.remove();
  var pre = document.createElement('pre');
  pre.id = 'run-page-result';
  // the test's JSON reader reads whole numbers only
  pre.textContent = JSON.stringify(out, function (key, value) {
    return typeof value === 'number' ? Math.round(value) : value;
  });
  document.body.appendChild(pre);
  // The page has now loaded, which is what Chrome waits for before it writes the DOM
  document.getElementById('hold').removeAttribute('src');
})();
